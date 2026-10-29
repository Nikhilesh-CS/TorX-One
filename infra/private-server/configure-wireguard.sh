#!/usr/bin/env bash
set -euo pipefail
umask 077
if [[ $EUID -ne 0 || $# -ne 2 ]]; then
  echo 'Usage: sudo bash configure-wireguard.sh PEERS_TSV UDP_SOURCE_CIDR' >&2
  echo 'TSV rows: client VPN IPv4 (10.77.0.2..254), TAB, client WireGuard public key. No private keys.' >&2
  exit 2
fi
peers=$1; source_cidr=$2
[[ ! -e /etc/wireguard/wg0.conf ]] || { echo 'wg0.conf already exists; refusing overwrite or key rotation.' >&2; exit 2; }
command -v wg >/dev/null
[[ -f $peers ]] || exit 2
python3 - "$peers" "$source_cidr" <<'PY'
import base64,ipaddress,sys
ipaddress.ip_network(sys.argv[2],strict=False)
ips=set(); keys=set()
for line in open(sys.argv[1]):
    if not line.strip() or line.startswith('#'): continue
    ip,key=line.rstrip('\n').split('\t')
    addr=ipaddress.ip_address(ip)
    if addr not in ipaddress.ip_network('10.77.0.0/24') or not 2 <= int(str(addr).split('.')[-1]) <= 254: raise SystemExit('Peer IP outside usable pool')
    if len(base64.b64decode(key,validate=True)) != 32 or ip in ips or key in keys: raise SystemExit('Invalid or duplicate peer')
    ips.add(ip); keys.add(key)
if not ips: raise SystemExit('At least one peer required')
PY
install -d -m 0700 /etc/wireguard
key=$(wg genkey)
temporary=$(mktemp /etc/wireguard/wg0.XXXXXX)
trap 'rm -f "$temporary"' EXIT
printf '[Interface]\nAddress = 10.77.0.1/24\nListenPort = 51820\nPrivateKey = %s\n' "$key" >"$temporary"
unset key
while IFS=$'\t' read -r address public_key || [[ -n $address ]]; do
  [[ -n $address && $address != \#* ]] || continue
  printf '\n[Peer]\nPublicKey = %s\nAllowedIPs = %s/32\n' "$public_key" "$address" >>"$temporary"
done <"$peers"
install -m 0600 "$temporary" /etc/wireguard/wg0.conf
ufw allow from "$source_cidr" to any port 51820 proto udp comment 'TorX WireGuard endpoint'
ufw allow in on wg0 from 10.77.0.0/24 to 10.77.0.1 port 8443 proto tcp comment 'TorX relay over VPN'
systemctl enable --now wg-quick@wg0
echo 'Server WireGuard PUBLIC key (safe to transfer):'
wg show wg0 public-key
echo 'Clients: Address assigned /32; AllowedIPs=10.77.0.1/32; endpoint reachable-host:51820; optional PersistentKeepalive=25. No forwarding or default route needed.'
