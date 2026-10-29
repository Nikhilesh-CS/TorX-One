#!/usr/bin/env bash
set -euo pipefail
umask 077
# Fresh Ubuntu 24.04 guest only. Run from VirtualBox console or keep console open.
if [[ $EUID -ne 0 || $# -ne 4 || $4 != '--key-login-verified' ]]; then
  echo 'Usage: sudo bash provision-guest.sh ADMIN PUBLIC_KEY_FILE SSH_SOURCE_CIDR --key-login-verified' >&2
  echo 'First prove a second SSH session succeeds with PasswordAuthentication=no.' >&2
  exit 2
fi
admin=$1; public_key=$2; ssh_source=$3
[[ $admin =~ ^[a-z_][a-z0-9_-]{0,31}$ && $admin != root ]] || { echo 'Invalid admin name' >&2; exit 2; }
id "$admin" >/dev/null
id -nG "$admin" | tr ' ' '\n' | grep -x sudo >/dev/null || { echo 'Admin must already belong to sudo and have a console password for sudo.' >&2; exit 2; }
[[ -f $public_key ]] || { echo 'Public key file missing' >&2; exit 2; }
[[ $(grep -cve '^$' "$public_key") -eq 1 ]] || { echo 'Supply exactly one public key' >&2; exit 2; }
ssh-keygen -lf "$public_key" >/dev/null
source /etc/os-release
[[ $ID == ubuntu && $VERSION_ID == 24.04 ]] || { echo 'Only Ubuntu 24.04 supported by this script.' >&2; exit 2; }
python3 - "$ssh_source" <<'PY'
import ipaddress,sys
n=ipaddress.ip_network(sys.argv[1], strict=False)
if n.prefixlen == 0: raise SystemExit('Refusing unrestricted administrative SSH source')
PY
home_dir=$(getent passwd "$admin" | cut -d: -f6)
[[ $home_dir == /home/* && -d $home_dir ]] || { echo 'Unexpected admin home directory' >&2; exit 2; }
# Verify the provided key is already authorized, avoiding a false key-login gate.
key_material=$(awk '{print $1 " " $2}' "$public_key")
[[ -f $home_dir/.ssh/authorized_keys ]] && grep -Fq "$key_material" "$home_dir/.ssh/authorized_keys" || { echo 'Key must already be installed and tested for this administrator.' >&2; exit 2; }
backup=/root/torx-provision-backup-$(date -u +%Y%m%dT%H%M%SZ)
mkdir "$backup"
cp -a /etc/ssh "$backup/"
[[ ! -d /etc/ufw ]] || cp -a /etc/ufw "$backup/"
export DEBIAN_FRONTEND=noninteractive
apt-get update
apt-get install -y openssh-server sudo ufw unattended-upgrades systemd-timesyncd wireguard-tools openssl ca-certificates python3
install -d -m 0755 /etc/ssh/sshd_config.d
# OpenSSH takes its first obtained value; 00 prefix takes precedence over cloud-init defaults.
cat >/etc/ssh/sshd_config.d/00-torx-private.conf <<EOF
PermitRootLogin no
PubkeyAuthentication yes
PasswordAuthentication no
KbdInteractiveAuthentication no
AuthenticationMethods publickey
AllowUsers $admin
X11Forwarding no
AllowAgentForwarding no
AllowTcpForwarding no
MaxAuthTries 3
EOF
sshd -t
sshd -T | grep -x 'passwordauthentication no' >/dev/null
sshd -T | grep -x 'permitrootlogin no' >/dev/null
ufw default deny incoming
ufw default deny routed
ufw default allow outgoing
ufw allow from "$ssh_source" to any port 22 proto tcp comment 'TorX scoped admin'
# Existing rules are never flushed; fresh guest required and inspect ufw status before exposure.
ufw --force enable
systemctl reload ssh
cat >/etc/apt/apt.conf.d/20auto-upgrades <<'EOF'
APT::Periodic::Update-Package-Lists "1";
APT::Periodic::Unattended-Upgrade "1";
EOF
cat >/etc/apt/apt.conf.d/52torx-upgrades <<'EOF'
Unattended-Upgrade::Automatic-Reboot "false";
EOF
timedatectl set-ntp true
systemctl enable --now systemd-timesyncd
if ! id torx-relay >/dev/null 2>&1; then useradd --system --home-dir /var/lib/torx-relay --shell /usr/sbin/nologin torx-relay; fi
install -d -o root -g torx-relay -m 0750 /etc/torx-relay
install -d -o torx-relay -g torx-relay -m 0700 /var/lib/torx-relay
install -d -m 0755 /etc/systemd/journald.conf.d
cat >/etc/systemd/journald.conf.d/torx-retention.conf <<'EOF'
[Journal]
Storage=persistent
SystemMaxUse=100M
MaxRetentionSec=7day
EOF
systemctl restart systemd-journald
ufw status verbose
echo "Guest hardened. Backups at $backup. Test a NEW key-only SSH session before closing console. Relay and WireGuard are not started."
