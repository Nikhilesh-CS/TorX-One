#!/usr/bin/env bash
set -euo pipefail
umask 077
if [[ $EUID -ne 0 || $# -ne 3 ]]; then
  echo 'Usage: sudo bash install-relay.sh LINUX_AMD64_BINARY PUBLIC_KEYS_FILE TLS_DNS_NAME_OR_IPV4' >&2
  echo 'PUBLIC_KEYS_FILE contains one existing TorX Ed25519 PUBLIC raw32 Base64 key per line.' >&2
  exit 2
fi
binary=$1; enrolled_keys=$2; tls_name=$3
id torx-relay >/dev/null
[[ -f $binary && -f $enrolled_keys ]] || exit 2
[[ ! -e /etc/torx-relay/config.json && ! -e /etc/torx-relay/server.key && ! -e /etc/torx-relay/server.crt ]] || { echo 'Refusing to overwrite deployed identity, config, or TLS keys. Follow upgrade procedure.' >&2; exit 2; }
[[ $tls_name =~ ^[a-zA-Z0-9.-]+$ && ${#tls_name} -le 253 ]] || { echo 'Use an IPv4 or DNS SAN without spaces.' >&2; exit 2; }
script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
[[ -f $script_dir/torx-relay.service ]] || { echo 'Keep systemd unit beside installer.' >&2; exit 2; }
python3 - "$enrolled_keys" <<'PY'
import base64,sys
keys=[x.strip() for x in open(sys.argv[1]) if x.strip()]
if not 1<=len(keys)<=256 or len(set(keys))!=len(keys): raise SystemExit('Require 1..256 distinct public keys')
for k in keys:
    if len(base64.b64decode(k,validate=True))!=32: raise SystemExit('Identity key must be raw Ed25519 public32 Base64')
PY
install -d -o root -g torx-relay -m 0750 /etc/torx-relay
install -d -o torx-relay -g torx-relay -m 0700 /var/lib/torx-relay
san=$(python3 - "$tls_name" <<'PY'
import ipaddress,sys
try: print('IP:'+str(ipaddress.IPv4Address(sys.argv[1])))
except ValueError: print('DNS:'+sys.argv[1])
PY
)
openssl req -x509 -newkey rsa:3072 -sha256 -nodes -days 90 \
  -keyout /etc/torx-relay/server.key -out /etc/torx-relay/server.crt \
  -subj /CN=TorX-Private-Relay -addext "subjectAltName=$san"
python3 - "$enrolled_keys" <<'PY'
import json,secrets,sys
config={'serverId':secrets.token_hex(32),'listen':'127.0.0.1:8443',
 'tlsCert':'/etc/torx-relay/server.crt','tlsKey':'/etc/torx-relay/server.key',
 'publicKeys':[x.strip() for x in open(sys.argv[1]) if x.strip()],
 'storePath':'/var/lib/torx-relay/mailbox.sqlite3','retentionSeconds':86400,
 'globalBytes':67108864,'mailboxBytes':8388608,'senderBytes':8388608,
 'globalMessages':4096,'mailboxMessages':256,'senderMessages':1024}
with open('/etc/torx-relay/config.json','x') as f: json.dump(config,f,indent=2); f.write('\n')
print('Server ID (verify out of band): '+config['serverId'])
PY
chown root:torx-relay /etc/torx-relay/config.json /etc/torx-relay/server.key /etc/torx-relay/server.crt
chmod 0640 /etc/torx-relay/config.json /etc/torx-relay/server.key /etc/torx-relay/server.crt
install -o root -g root -m 0755 "$binary" /usr/local/bin/torx-private-relay
install -o root -g root -m 0644 "$script_dir/torx-relay.service" /etc/systemd/system/torx-relay.service
systemctl daemon-reload
echo 'TLS certificate DER SHA256 (hex):'
openssl x509 -in /etc/torx-relay/server.crt -outform DER | sha256sum
echo 'TLS certificate SPKI SHA256 (Base64):'
openssl x509 -in /etc/torx-relay/server.crt -pubkey -noout | openssl pkey -pubin -outform DER | openssl dgst -sha256 -binary | openssl base64 -A
echo
echo 'Installed STOPPED. Review config and trusted fingerprint transfer. Start with: systemctl enable --now torx-relay'
