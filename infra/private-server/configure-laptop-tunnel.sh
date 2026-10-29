#!/usr/bin/env bash
set -euo pipefail
umask 077
[[ $EUID -eq 0 && $# -eq 3 && $1 =~ ^[a-z0-9-]+\.[a-z0-9.-]+\.ts\.net$ && $3 =~ ^[a-f0-9]{64}$ ]] || { echo 'Usage: sudo bash configure-laptop-tunnel.sh FUNNEL_HOSTNAME BINARY SHA256' >&2; exit 2; }
host=$1; binary=$(realpath -- "$2"); expected=$3
[[ -f $binary && $(uname -m) == x86_64 ]] || exit 2
actual=$(sha256sum -- "$binary"); [[ ${actual%% *} == "$expected" ]] || { echo 'Binary checksum mismatch' >&2; exit 2; }
admin=${SUDO_USER:-}
[[ $admin =~ ^[a-z_][a-z0-9_-]{0,31}$ && $admin != root ]] || { echo 'Run through the existing non-root sudo administrator' >&2; exit 2; }
[[ -f /etc/torx-relay/config.json && -f /etc/ssh/sshd_config.d/00-torx-private.conf ]] || exit 2
backup=$(mktemp -d /root/torx-direct-backup-XXXXXXXX)
cp -a /etc/torx-relay/config.json "$backup/config.json"
cp -a /usr/local/bin/torx-private-relay "$backup/torx-private-relay"
cp -a /etc/ssh/sshd_config.d/00-torx-private.conf "$backup/ssh.conf"
was_active=false; if systemctl is-active --quiet torx-relay; then was_active=true; fi
rollback() {
 trap - ERR INT TERM
 echo "Setup failed; restoring relay and SSH configuration from $backup" >&2
 cp -a "$backup/config.json" /etc/torx-relay/config.json
 cp -a "$backup/torx-private-relay" /usr/local/bin/torx-private-relay
 cp -a "$backup/ssh.conf" /etc/ssh/sshd_config.d/00-torx-private.conf
 sshd -t && systemctl reload ssh
 if $was_active; then systemctl restart torx-relay; else systemctl stop torx-relay; fi
}
trap rollback ERR
trap 'rollback; exit 1' INT TERM
cert=/etc/torx-relay/direct-server.crt
key=/etc/torx-relay/direct-server.key
if [[ -e $cert || -e $key ]]; then
 [[ -f $cert && -f $key ]]
 openssl x509 -in "$cert" -checkhost "$host" -noout
 openssl x509 -in "$cert" -checkend 2592000 -noout
else
 openssl req -x509 -newkey rsa:3072 -sha256 -nodes -days 90 -keyout "$key" -out "$cert" -subj /CN=TorX-Laptop-Relay -addext "subjectAltName=DNS:$host"
 chown root:torx-relay "$cert" "$key"; chmod 0640 "$cert" "$key"
fi
python3 - <<'PY'
import json,os,pathlib,grp
p=pathlib.Path('/etc/torx-relay/config.json'); c=json.loads(p.read_text())
assert c['listen']=='127.0.0.1:8443', 'Keep the relay loopback-only'
c['directTlsCert']='/etc/torx-relay/direct-server.crt'; c['directTlsKey']='/etc/torx-relay/direct-server.key'
q=p.with_name('config.direct.tmp')
with q.open('x') as f: json.dump(c,f,indent=2); f.write('\n')
os.chmod(q,0o640); os.chown(q,0,grp.getgrnam('torx-relay').gr_gid); os.replace(q,p)
p=pathlib.Path('/etc/ssh/sshd_config.d/00-torx-private.conf'); text=p.read_text()
assert 'AllowTcpForwarding no' in text or 'AllowTcpForwarding local' in text
text=text.replace('AllowTcpForwarding no','AllowTcpForwarding local')
assert 'PermitOpen ' not in text or 'PermitOpen 127.0.0.1:8443' in text
if 'PermitOpen ' not in text: text+='\nPermitOpen 127.0.0.1:8443\nGatewayPorts no\n'
p.write_text(text)
PY
sshd -t
sshd -T -C "user=$admin,host=localhost,addr=10.0.2.2" | grep -x 'allowtcpforwarding local' >/dev/null
sshd -T -C "user=$admin,host=localhost,addr=10.0.2.2" | grep -x 'permitopen 127.0.0.1:8443' >/dev/null
sshd -T -C "user=$admin,host=localhost,addr=10.0.2.2" | grep -x 'gatewayports no' >/dev/null
systemctl stop torx-relay
install -o root -g root -m 0755 "$binary" /usr/local/bin/torx-private-relay
systemctl restart torx-relay
sleep 2
systemctl is-active --quiet torx-relay
python3 - "$host" "$admin" <<'PY'
import hashlib,http.client,json,os,pathlib,pwd,socket,ssl,tempfile,sys
host,admin=sys.argv[1:]; p=pathlib.Path('/etc/torx-relay/config.json'); c=json.loads(p.read_text()); cert=c['directTlsCert']
ctx=ssl.create_default_context(cafile=cert)
with ctx.wrap_socket(socket.create_connection(('127.0.0.1',8443),10),server_hostname=host) as tls:
 tls.sendall(('GET /v1/health HTTP/1.1\r\nHost: '+host+'\r\nConnection: close\r\n\r\n').encode())
 response=http.client.HTTPResponse(tls); response.begin(); assert response.status==401, response.status
pin=hashlib.sha256(ssl.PEM_cert_to_DER_cert(pathlib.Path(cert).read_text())).hexdigest()
client={'endpoint':'https://'+host,'serverId':c['serverId'],'certificateSha256':pin,'enabled':True}
user=pwd.getpwnam(admin); target=pathlib.Path(user.pw_dir)/'torx-laptop-server.json'
with tempfile.NamedTemporaryFile(mode='w',dir=user.pw_dir,delete=False,prefix='.torx-client-') as f:
 json.dump(client,f,indent=2); f.write('\n'); name=f.name
os.chmod(name,0o600); os.chown(name,user.pw_uid,user.pw_gid); os.replace(name,target)
print(json.dumps({'clientConfiguration':str(target),'directTlsVerified':True,'unauthenticatedHealth':401,'serverIdentityPreserved':True,'mailboxPreserved':True}))
PY
systemctl reload ssh
trap - ERR INT TERM
printf 'Direct TLS configured. Original TLS certificate and mailbox preserved. Backup: %s\n' "$backup"
echo 'SSH forwarding permits only 127.0.0.1:8443. No new VM or router ports were opened.'
