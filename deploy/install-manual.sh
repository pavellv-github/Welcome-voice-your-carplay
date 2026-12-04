#!/bin/sh
# First installation only; does not install packages or enable any service.
set -eu
[ "$(id -u)" -eq 0 ] || { echo 'Run with sudo.' >&2; exit 1; }
[ "$(ps -p 1 -o comm= | tr -d ' ')" = systemd ] || { echo 'WSL systemd is not running; stop and inspect WSL configuration.' >&2; exit 1; }
for command in python3 systemctl curl useradd install; do
    command -v "$command" >/dev/null || { echo "Missing command: $command" >&2; exit 1; }
done
id ai-igor >/dev/null 2>&1 && { echo 'User ai-igor already exists; inspect the installation first.' >&2; exit 1; }
for path in /var/lib/ai-igor /etc/ai-igor /opt/ai-igor /etc/systemd/system/ai-igor-http.service /etc/systemd/system/ai-igor-update.service; do
    [ ! -e "$path" ] && [ ! -L "$path" ] || { echo "Already exists: $path; refusing to overwrite." >&2; exit 1; }
done
script_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
for file in update.py updates.env.example ai-igor-http.service ai-igor-update.service; do
    [ -f "$script_dir/$file" ] || { echo "Missing file: $file" >&2; exit 1; }
done
useradd --system --home-dir /nonexistent --shell /usr/sbin/nologin ai-igor
install -d -o ai-igor -g ai-igor -m 0750 /var/lib/ai-igor
install -d -o root -g ai-igor -m 0750 /etc/ai-igor
install -d -o root -g root -m 0755 /opt/ai-igor
install -o root -g root -m 0755 "$script_dir/update.py" /opt/ai-igor/update.py
install -o root -g root -m 0644 "$script_dir/ai-igor-http.service" "$script_dir/ai-igor-update.service" /etc/systemd/system/
install -o root -g ai-igor -m 0640 "$script_dir/updates.env.example" /etc/ai-igor/updates.env
systemctl daemon-reload
echo 'Files installed. Configure /etc/ai-igor/updates.env and secrets before starting services.'
echo 'No services or timers have been enabled or started.'
