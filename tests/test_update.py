import importlib.util
import hashlib
import io
import json
import os
import subprocess
import zipfile
from unittest.mock import patch
import tempfile
import unittest
from pathlib import Path

spec = importlib.util.spec_from_file_location("updater", Path(__file__).parents[1] / "deploy" / "update.py")
updater = importlib.util.module_from_spec(spec)
spec.loader.exec_module(updater)

class PublishTest(unittest.TestCase):
    def test_failed_health_check_restores_previous_version(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "latest.json").symlink_to("releases/1/latest.json")
            def fail():
                raise RuntimeError("failed")
            with self.assertRaises(RuntimeError):
                updater.switch(root, "releases/2/latest.json", fail)
            self.assertEqual((root / "latest.json").readlink().as_posix(), "releases/1/latest.json")
            self.assertFalse((root / "previous.json").exists())

    def test_success_and_rollback_preserve_previous_target(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "latest.json").symlink_to("releases/1/latest.json")
            updater.switch(root, "releases/2/latest.json", lambda: None)
            self.assertEqual((root / "previous.json").readlink().as_posix(), "releases/1/latest.json")
            updater.switch(root, "releases/1/latest.json", lambda: None)
            self.assertEqual((root / "latest.json").readlink().as_posix(), "releases/1/latest.json")
            self.assertEqual((root / "previous.json").readlink().as_posix(), "releases/2/latest.json")

    def test_health_checks_served_apk_checksum(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            release = root / "releases" / "2"
            release.mkdir(parents=True)
            (release / "app.apk").write_bytes(b"valid")
            metadata = json.dumps({"versionCode": 2, "sha256": hashlib.sha256(b"valid").hexdigest()}).encode()
            (root / "latest.json").write_bytes(metadata)
            with patch.object(updater.urllib.request, "urlopen", side_effect=[io.BytesIO(metadata), io.BytesIO(b"corrupt")]):
                with self.assertRaises(RuntimeError):
                    updater.healthcheck(root)

    def test_pull_sign_publish_update_and_failed_health(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "releases").mkdir()
            state = {"code": 10, "fail": False}
            fingerprint = "a" * 64

            def github(url, token=None, limit=None):
                if "workflows/android.yml/runs?" in url:
                    return json.dumps({"workflow_runs": [{"id": state["code"]}]}).encode()
                if "/artifacts" in url:
                    return json.dumps({"artifacts": [{"name": "unsigned-release-candidate", "expired": False,
                                                       "archive_download_url": "https://api.github.com/archive"}]}).encode()
                output = io.BytesIO()
                with zipfile.ZipFile(output, "w") as archive:
                    archive.writestr("app-unsigned.apk", f"apk-{state['code']}")
                    archive.writestr("version-code", str(state["code"]))
                return output.getvalue()

            def signer(args, **kwargs):
                if args[1] == "sign":
                    Path(args[args.index("--out") + 1]).write_bytes(Path(args[-1]).read_bytes())
                    return subprocess.CompletedProcess(args, 0)
                return subprocess.CompletedProcess(args, 0, stdout=f"Signer #1 certificate SHA-256 digest: {fingerprint}")

            def health(path):
                if state["fail"]:
                    raise RuntimeError("health failure")
                info = json.loads((path / "latest.json").read_text())
                apk = path / "releases" / str(info["versionCode"]) / "app.apk"
                self.assertEqual(hashlib.sha256(apk.read_bytes()).hexdigest(), info["sha256"])

            config = {"PUBLIC_BASE_URL": "https://updates.example.test", "APKSIGNER": "/mock/apksigner",
                      "KEYSTORE_PATH": "/mock/key", "KEY_ALIAS": "release", "KEYSTORE_PASSWORD_FILE": "/mock/pass",
                      "KEY_PASSWORD_FILE": "/mock/pass", "SIGNING_CERT_SHA256": fingerprint}
            with patch.dict(os.environ, config, clear=True), patch.object(updater, "get", side_effect=github), \
                    patch.object(updater.subprocess, "run", side_effect=signer), patch.object(updater, "healthcheck", side_effect=health):
                updater.update(root)
                state["code"] = 11
                updater.update(root)
                self.assertEqual(json.loads((root / "latest.json").read_text())["versionCode"], 11)
                self.assertEqual(json.loads((root / "previous.json").read_text())["versionCode"], 10)
                state.update(code=12, fail=True)
                with self.assertRaises(RuntimeError):
                    updater.update(root)
                self.assertEqual(json.loads((root / "latest.json").read_text())["versionCode"], 11)
                self.assertFalse((root / "releases" / "12").exists())

    def test_failed_first_deployment_leaves_no_latest(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            with self.assertRaises(RuntimeError):
                updater.switch(root, "releases/1/latest.json", lambda: (_ for _ in ()).throw(RuntimeError()))
            self.assertFalse((root / "latest.json").is_symlink())

if __name__ == "__main__":
    unittest.main()
