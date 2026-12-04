#!/usr/bin/env python3
"""Pull a successful GitHub Actions artifact, sign it locally and publish it."""
import argparse
import fcntl
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import urllib.error
import urllib.parse
import urllib.request
import zipfile

ROOT = Path(os.environ.get("UPDATE_ROOT", "/var/lib/ai-igor"))
REPO = os.environ.get("GITHUB_REPOSITORY", "pavellv-github/Welcome-voice-your-carplay")
API = "https://api.github.com"

class SafeRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        if urllib.parse.urlsplit(newurl).scheme != "https":
            raise ValueError("Refusing non-HTTPS redirect")
        redirect = super().redirect_request(req, fp, code, msg, headers, newurl)
        if urllib.parse.urlsplit(req.full_url).hostname != urllib.parse.urlsplit(newurl).hostname:
            redirect.remove_header("Authorization")
        return redirect

OPENER = urllib.request.build_opener(SafeRedirect())

def get(url, token=None, limit=220 * 1024 * 1024):
    if urllib.parse.urlsplit(url).scheme != "https" or urllib.parse.urlsplit(url).hostname != "api.github.com":
        raise ValueError("Unexpected GitHub API URL")
    headers = {"Accept": "application/vnd.github+json", "User-Agent": "ai-igor-updater"}
    if token:
        headers["Authorization"] = "Bearer " + token
    with OPENER.open(urllib.request.Request(url, headers=headers), timeout=60) as response:
        data = response.read(limit + 1)
    if len(data) > limit:
        raise ValueError("Response too large")
    return data

def sha256_file(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()

def atomic_link(target, link):
    tmp = link.with_name(link.name + ".new")
    tmp.unlink(missing_ok=True)
    tmp.symlink_to(target)
    os.replace(tmp, link)

def switch(root, target, health):
    latest = root / "latest.json"
    old = os.readlink(latest) if latest.is_symlink() else None
    if old == target:
        return
    atomic_link(target, latest)
    try:
        health()
        if old:
            atomic_link(old, root / "previous.json")
    except Exception:
        if old is None:
            latest.unlink(missing_ok=True)
        else:
            atomic_link(old, latest)
        raise

def healthcheck(root):
    with urllib.request.urlopen("http://127.0.0.1:8765/latest.json", timeout=5) as response:
        served = response.read(65537)
    if served != (root / "latest.json").read_bytes() or len(served) > 65536:
        raise RuntimeError("Health check failed")
    data = json.loads(served)
    code = int(data["versionCode"])
    apk = root / "releases" / str(code) / "app.apk"
    if sha256_file(apk) != data["sha256"]:
        raise RuntimeError("Published APK checksum mismatch")
    digest = hashlib.sha256()
    with urllib.request.urlopen(f"http://127.0.0.1:8765/releases/{code}/app.apk", timeout=10) as response:
        for chunk in iter(lambda: response.read(1024 * 1024), b""):
            digest.update(chunk)
    if digest.hexdigest() != data["sha256"]:
        raise RuntimeError("HTTP APK checksum mismatch")

def update(root):
    token_path = os.environ.get("GITHUB_TOKEN_FILE", "")
    token = Path(token_path).read_text().strip() if token_path else None
    base_url = os.environ["PUBLIC_BASE_URL"].rstrip("/")
    parsed = urllib.parse.urlsplit(base_url)
    if parsed.scheme != "https" or not parsed.hostname or parsed.hostname.startswith("replace-with-") or parsed.query or parsed.fragment or parsed.username:
        raise ValueError("PUBLIC_BASE_URL must be an HTTPS URL")
    runs = json.loads(get(f"{API}/repos/{REPO}/actions/workflows/android.yml/runs?branch=main&event=push&status=success&per_page=10", token))
    for run in runs["workflow_runs"]:
        artifacts = json.loads(get(f"{API}/repos/{REPO}/actions/runs/{run['id']}/artifacts", token))
        artifact = next ( (x for x in artifacts["artifacts"] if x["name"] == "unsigned-release-candidate" and not x["expired"]), None)
        if artifact:
            break
    else:
        raise RuntimeError("No successful release candidate found")
    with tempfile.TemporaryDirectory(dir=root) as temp:
        work = Path(temp)
        archive = work / "artifact.zip"
        archive.write_bytes(get(artifact["archive_download_url"], token))
        with zipfile.ZipFile(archive) as z:
            if set(z.namelist()) != {"app-unsigned.apk", "version-code"}:
                raise ValueError("Unexpected artifact contents")
            if z.getinfo("app-unsigned.apk").file_size > 200 * 1024 * 1024 or z.getinfo("version-code").file_size > 16:
                raise ValueError("Artifact too large")
            code = int(z.read("version-code"))
            if code <= 0 or code > 2100000000:
                raise ValueError("Invalid version code")
            unsigned = work / "unsigned.apk"
            unsigned.write_bytes(z.read("app-unsigned.apk"))
        latest = root / "latest.json"
        if latest.is_symlink() and code <= json.loads(latest.read_text())["versionCode"]:
            print("No newer version")
            return
        signed = work / "app.apk"
        subprocess.run([os.environ["APKSIGNER"], "sign", "--ks", os.environ["KEYSTORE_PATH"],
                        "--ks-key-alias", os.environ["KEY_ALIAS"], "--ks-pass", "file:" + os.environ["KEYSTORE_PASSWORD_FILE"],
                        "--key-pass", "file:" + os.environ["KEY_PASSWORD_FILE"], "--out", str(signed), str(unsigned)], check=True)
        verify = subprocess.run([os.environ["APKSIGNER"], "verify", "--print-certs", str(signed)], check=True, capture_output=True, text=True).stdout
        expected = os.environ["SIGNING_CERT_SHA256"].lower().replace(":", "")
        if f"Signer #1 certificate SHA-256 digest: {expected}" not in verify:
            raise ValueError("Signing certificate does not match configured fingerprint")
        digest = sha256_file(signed)
        dest = root / "releases" / str(code)
        if dest.exists():
            raise RuntimeError("Version directory already exists; inspect it before retrying")
        staged = work / "release"
        staged.mkdir()
        shutil.move(signed, staged / "app.apk")
        data = {"versionCode": code, "versionName": f"0.1.{code}", "description": "", "apkUrl": f"{base_url}/releases/{code}/app.apk", "sha256": digest}
        (staged / "latest.json").write_text(json.dumps(data, ensure_ascii=False))
        os.rename(staged, dest)
        try:
            switch(root, f"releases/{code}/latest.json", lambda: healthcheck(root))
        except Exception:
            if not latest.is_symlink() or os.readlink(latest) != f"releases/{code}/latest.json":
                shutil.rmtree(dest)
            raise
        print(f"Published version {code}, run {run['id']}")

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=["update", "rollback", "resume"])
    action = parser.parse_args().action
    root = ROOT
    root.mkdir(parents=True, exist_ok=True)
    (root / "releases").mkdir(exist_ok=True)
    with (root / ".update.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if action == "update":
            if (root / "paused").exists():
                print("Updates paused after rollback")
                return
            update(root)
        elif action == "resume":
            (root / "paused").unlink(missing_ok=True)
            print("Updates resumed")
        else:
            previous = root / "previous.json"
            if not previous.is_symlink():
                raise RuntimeError("No previous version")
            switch(root, os.readlink(previous), lambda: healthcheck(root))
            (root / "paused").touch()
            print("Rolled back publication; updates paused")

if __name__ == "__main__":
    main()
