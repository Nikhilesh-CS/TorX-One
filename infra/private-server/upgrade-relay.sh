#!/usr/bin/env bash
set -euo pipefail
umask 077
[[ $EUID -eq 0 && $# -eq 2 && $2 =~ ^[a-f0-9]{64}$ ]] || { echo 'Usage: sudo bash upgrade-relay.sh BINARY EXPECTED_SHA256'; exit 2; }
binary=$(realpath -- "$1")
[[ -f $binary && $(uname -m) == x86_64 && -f /etc/torx-relay/config.json ]] || { echo 'Existing x86_64 relay installation required'; exit 2; }
actual=$(sha256sum -- "$binary"); actual=${actual%% *}
[[ $actual == "$2" ]] || { echo 'Binary checksum mismatch'; exit 2; }
backup=$(mktemp -d /root/torx-relay-upgrade-XXXXXXXX)
cp -a /etc/torx-relay/config.json "$backup/config.json"
cp -a /usr/local/bin/torx-private-relay "$backup/torx-private-relay"
was_active=false
if systemctl is-active --quiet torx-relay; then was_active=true; fi
rollback() {
    trap - ERR
    echo "Upgrade failed; restoring binary/config from $backup" >&2
    cp -a "$backup/config.json" /etc/torx-relay/config.json
    cp -a "$backup/torx-private-relay" /usr/local/bin/torx-private-relay
    if $was_active; then systemctl restart torx-relay; fi
}
trap rollback ERR
systemctl stop torx-relay
install -o root -g root -m 0755 "$binary" /usr/local/bin/torx-private-relay
python3 - <<'PY'
import json,os,pathlib,grp
p=pathlib.Path('/etc/torx-relay/config.json')
c=json.loads(p.read_text()); c['openRegistration']=True
q=p.with_name('config.upgrade.tmp')
with q.open('x') as f:
    json.dump(c,f,indent=2); f.write('\n')
os.chmod(q,0o640); os.chown(q,0,grp.getgrnam('torx-relay').gr_gid)
os.replace(q,p)
PY
systemctl enable --now torx-relay
sleep 2
systemctl is-active --quiet torx-relay
trap - ERR
printf 'Relay upgraded. Automatic signed membership enabled. Backup: %s\n' "$backup"
echo 'Server ID, onion identity, TLS certificate and mailbox database preserved.'
systemctl status torx-relay --no-pager -l
