> Current laptop deployment: [direct HTTPS through Funnel](../../docs/LAPTOP_HTTPS_SERVER.md). This keeps the Ubuntu relay on the laptop and uses the app's separate Tor transport as fallback. The earlier onion/VM installation notes below are historical.

# TorX-One private server deployment

> Updated requirement: the build 6 distribution uses automatic signed membership and server-first routing with automatic fallback. See [automatic server routing](../../docs/AUTOMATIC_SERVER_ROUTING.md) for the current behavior and safe update command. The original setup steps below describe the earlier manual-enrollment milestone.

This directory prepares one Ubuntu 24.04 LTS VM, one Go mailbox service, and an optional WireGuard or Tor path. It does not replace Android identities, conversations, or the existing Tor transport. The relay holds encrypted transport packets; application end-to-end encryption remains the Android application's responsibility.

## Evidence and limits

The preparation environment has VirtualBox 7.2.8 on Windows. At initial inspection no VM was registered and no Ubuntu ISO was supplied. PowerShell and Bash syntax checks are preparation evidence only. Guest installation, firewall behavior, kernel WireGuard, Tor bootstrap, physical-phone routing, restart recovery, and two-device messaging must pass the checks below before deployment is considered verified. Check the task's final status for any subsequent download or VM-creation result.

The first milestone uses an external WireGuard Android client. No embedded VPN is required. Android allows only one active VPN per user/profile; check conflicts with other VPNs. Embedded Tor uses its own sockets, and its interaction with the selected VPN routes still requires device testing.

| Path | Prerequisite | Scope |
| --- | --- | --- |
| Internet / WireGuard | Reachable UDP endpoint, routing and allowed firewall rules | Private access to the relay only |
| Internet / onion service | Working Tor reachability on both ends | Outbound Tor avoids an inbound router mapping; censorship can still block it |
| Local LAN / WireGuard | Phones and VM reachable on the same local network | Encrypted messaging can continue without external authentication |
| Local Wi-Fi Direct / Bluetooth | Existing Android transports and a physical radio path | Separate from this VM; their availability is not inferred from this deployment |
| National shutdown | Independent functioning physical path between locations | **Not solved** by a VM, VPN, or onion address |

## 1. Acquire and create a stopped VM

Run from repository root in PowerShell. `state/` is ignored. Leave several gigabytes for the ISO and at least 32 GiB available for eventual disk growth. A dynamic disk consumes space as used; snapshots and downloads consume additional host space.

```powershell
$iso = & .\infra\private-server\Get-UbuntuIso.ps1
& .\infra\private-server\New-PrivateServerVm.ps1 -IsoPath $iso.IsoPath -ExpectedSha256 $iso.Sha256
```

The downloader selects the newest **24.04 LTS amd64 server** entry in the official [Ubuntu checksums](https://releases.ubuntu.com/24.04/SHA256SUMS), verifies the entire ISO with SHA-256, and preserves a mismatched download as `.partial`. Windows HTTPS failures use Python's normal TLS certificate validation; specify `-PythonPath` if Python is not on PATH. Certificate verification is never disabled.

HTTPS checksum verification is not an independently verified release signature. For release deployment, obtain a trusted Ubuntu archive/image signing keyring, verify its fingerprint through Ubuntu's published [image verification procedure](https://ubuntu.com/tutorials/how-to-verify-ubuntu), then run `Get-UbuntuIso.ps1 -VerifySignature -TrustedKeyring <trusted-keyring>`. The script calls `gpgv` and fails if signature verification fails; it never imports an arbitrary downloaded key as trusted automatically. Retain the manifest, detached signature, hash, and verification result with deployment evidence.

VM creation verifies the provided SHA-256 again and refuses existing VM names or directories. Defaults: 2 CPUs, 3072 MiB RAM, dynamic 32 GiB VDI, NAT, shared clipboard and drag/drop disabled, no shared folders, and only `127.0.0.1:2222 -> guest:22`. It leaves the VM stopped. A partial creation failure preserves files for inspection rather than deleting a potentially valuable VM. `-WhatIf` performs validation without creating the VM. The script does not open Windows Firewall or configure a router.

## 2. Install Ubuntu through the VirtualBox console

Start the stopped VM from VirtualBox. Install the minimal Ubuntu Server image on the VM's new virtual disk only. Create a dedicated administrator, for example `torxadmin`, with a strong **unique console/sudo password**. Enable OpenSSH; import your SSH public key when available. Do not put password hashes or private SSH keys into an unattended-install seed or repository. Manual installation is intentional until a protected per-machine secret-delivery mechanism exists.

Use the installer defaults for DHCP/NAT. Disk encryption is useful against theft of an offline VM file but requires manual unlock at boot and cannot protect a running compromised host. A saved VM snapshot also contains secrets. After installation, eject the ISO and boot the virtual disk. Keep the VirtualBox console open during initial SSH/firewall hardening.

Create an administration key with `ssh-keygen -t ed25519` on the host if needed; use a passphrase. Place only the `.pub` contents in the guest administrator's `~/.ssh/authorized_keys` with directory mode 0700 and file mode 0600. In a **second** host terminal prove key-only login:

```powershell
ssh -o PasswordAuthentication=no -o KbdInteractiveAuthentication=no -p 2222 torxadmin@127.0.0.1
```

Verify the guest SSH host-key fingerprint in the VM console before accepting it. Record the actual guest-visible source from `$SSH_CONNECTION`; VirtualBox NAT commonly presents host forwarding as `10.0.2.2`, but use observed evidence. Transfer the scripts using `scp -P 2222`; copy your public key as `admin.pub`.

```bash
sudo bash provision-guest.sh torxadmin admin.pub 10.0.2.2/32 --key-login-verified
```

Use the observed source CIDR in place of the example. The script requires the administrator already exist, belong to `sudo`, and have the supplied public key installed. It installs security updates/time sync, disables root/password SSH, denies unsolicited incoming and routed traffic, permits only the specified SSH source, creates a non-login relay account, and limits persistent journal retention to seven days/100 MiB. Sudo remains password-protected. It does not disable arbitrary services or flush existing firewall rules: run it on a fresh dedicated guest, inspect `ss -lntup` and `ufw status numbered`, and disable only services whose purpose has been established.

Before closing the console, prove another new key-only SSH login succeeds, `sudo -v` works, and `sudo sshd -T` shows the intended authentication policy. Existing SSH `Match` directives need separate inspection. Provisioning backs up SSH/UFW configuration under `/root/torx-provision-backup-*`; from the console restore those files and run `sshd -t` before restarting SSH if necessary. Restore UFW configuration and reload only after validating the management route. Never relax SSH to a public source to recover access.

## 3. Build and install the relay

Build the `server/private-relay` Go module for Linux/amd64 with the version declared in its `go.mod`; run its tests first. Cross-build from Windows with `GOOS=linux`, `GOARCH=amd64`, and `CGO_ENABLED=0`, restoring the previous environment afterward. Build output must be transferred explicitly, not a Windows `.exe`. Record its SHA-256 on both host and guest.

Transfer the Linux binary, `install-relay.sh`, and `torx-relay.service`. Prepare a protected file containing **existing Android Ed25519 public keys**, one standard Base64-encoded raw 32-byte key per line. Verify identity fingerprints through an authenticated out-of-band exchange. Do not supply X25519 keys, a new signing identity, or any Android private key. Enrollment is an administrator action; the service does not allow anonymous registration.

```bash
sudo bash install-relay.sh ./torx-private-relay ./enrolled-public-keys.txt 10.77.0.1
```

This installs a **stopped** service, generates a fresh random server ID and TLS certificate locally, and sets a 24-hour mailbox retention, 64 MiB global storage limit, 8 MiB sender/mailbox limits, 4096 total messages, 256 per mailbox, and 1024 retained envelopes per sender. It refuses to overwrite deployed credentials. Read `server/private-relay/README.md` for exact protocol and quota behavior. The example uses a 90-day self-signed certificate. Transfer its expected fingerprint and server ID through an authenticated channel, never by trusting the first network response. The installer prints both certificate-DER SHA-256 hex and SPKI SHA-256 Base64; use the exact format the Android configuration requires. Renewal or key rotation requires coordinated client configuration updates before the old certificate expires.

Android expects the lowercase hex SHA-256 of the DER leaf certificate. Its configured hostname/SAN and validity period must also match; do not substitute the printed SPKI digest. The server supports TLS 1.2 with restricted modern AEAD suites for Android 26+ compatibility and TLS 1.3.

Review `/etc/torx-relay/config.json` and start locally:

```bash
sudo systemctl enable --now torx-relay
sudo systemctl status torx-relay --no-pager
sudo journalctl -u torx-relay --since '-5 min' --no-pager
sudo ss -lntup
```

Default bind is `127.0.0.1:8443`, inaccessible to remote phones. This intentionally requires choosing the next network path explicitly. The service sandbox permits writes only under `/var/lib/torx-relay`, runs without capabilities, bounds memory/tasks/files, and restarts on failure. Persist the mailbox store on the VM disk, not a temporary directory. Monitor crash loops and storage pressure; a green systemd state is not proof of authenticated message delivery.

## Android enrollment and opt-in

In TorX-One open Settings > Connections > Private server. Copy the public enrollment key from each designated test phone into `enrolled-public-keys.txt` before installing the relay, or update `publicKeys` and restart the service for later enrollment/revocation. These are existing application Ed25519 public keys; keep all private keys on their devices. Existing contact pairing and fingerprint verification still apply.

Fill `android-config.example.json` with the server ID and certificate-DER SHA-256 obtained through your verified administrative session. Use the reachable LAN/VPN HTTPS endpoint or the exact v3 onion hostname. The certificate SAN must match that hostname/address. Transfer this public configuration through a trusted channel; import it on each phone. Imports always start disabled. Compare the displayed endpoint, server ID and certificate fingerprint independently, then explicitly enable fallback. The operator sees routing metadata; direct HTTPS exposes the source network address. Wrong pin or server identity must fail closed.

When configured and authenticated, the private mailbox is preferred; Tor and other available registered transports provide fallback. Initial contact pairing still uses the existing Tor/Nearby flow. Server storage means transport acceptance; normal authenticated chat delivery receipts remain the final delivery signal. From build 9, UI app lock does not deliberately pause the private transport; UI and notification action authorization remain enforced. Android background suspension can delay polling and needs real-device validation. Only full encrypted media frames within 64 KiB are admitted; transient transport fragments are refused to avoid deleting data before durable reassembly.

## 4. Choose and verify one reachable path

### WireGuard, external Android client first

Generate each client's WireGuard private key **on that phone** using the external WireGuard client; send only its public key to the administrator. WireGuard transport keys are separate from the application's existing identity and never replace it. Allocate 10.77.0.2/32, 10.77.0.3/32, etc. Create a tab-separated file of `address<TAB>public-key` on the guest and run:

```bash
sudo bash configure-wireguard.sh peers.tsv 192.168.1.0/24
```

The CIDR is the explicit permitted outer UDP source; replace it with the real LAN or approved external source range. `0.0.0.0/0` is appropriate only for an intentionally reachable internet WireGuard endpoint, and is never used for SSH. The script validates peers, creates a server private key with restrictive permissions, refuses overwriting `wg0.conf`, allows UDP 51820 from the chosen source and TCP 8443 only on `wg0`, then starts WireGuard. It does not configure forwarding, NAT masquerading, or a full-tunnel VPN. Clients use `AllowedIPs=10.77.0.1/32`, their assigned address `/32`, the server public key, and a **reachable** endpoint. Add `PersistentKeepalive=25` if needed for NAT idle mappings. See the [official WireGuard quick start](https://www.wireguard.com/quickstart/).

Set relay `listen` to `10.77.0.1:8443`, add `After=wg-quick@wg0.service` and `Requires=wg-quick@wg0.service` in a `systemctl edit torx-relay` unit override, then restart the relay. Do not bind to all interfaces without a reviewed firewall reason. Confirm `wg show wg0` reports recent handshakes and transfer counters while probing from a phone; a configured interface alone proves no connectivity.

### VirtualBox reachability choices

| Mode | Practical use | Required validation |
| --- | --- | --- |
| NAT, default | Host SSH and initial isolated service testing | Phone cannot reach guest without a deliberately added UDP mapping |
| NAT + UDP forwarding | LAN or router-reachable WireGuard | Map host LAN IP UDP 51820 to guest UDP 51820; explicit Windows Firewall inbound rule limited to intended network; router mapping if internet access is intended |
| NAT + second host-only adapter | Host/guest isolated service test | Host-only is not a phone-accessible network by itself; no automatic LAN sharing |
| Bridged adapter | Guest has independent LAN address | Select real host adapter; verify DHCP, phone-to-guest UDP and Wi-Fi isolation; driver/AP limitations can prevent operation |

For NAT forwarding, after identifying the actual host LAN IP, stop the VM and use VirtualBox settings or `VBoxManage modifyvm TorX-One-Private-Server --nat-pf1 "wireguard,udp,<HOST_LAN_IP>,51820,,51820"`. Bind that explicit interface; do not expose SSH. Add only the needed Windows UDP firewall rule, tied to the appropriate profile/source. For bridged testing, changing NIC1 can remove the NAT SSH forward route: retain console access and update the guest's SSH source rule to the administrator's observed LAN source. Host-only/bridged network changes are intentionally not automated by the default creation script.

Double NAT/CGNAT can prevent inbound access even with router settings. Verify from a genuinely different external network; a successful same-LAN probe does not prove internet reachability. If the ISP offers no reachable address, use an explicitly provisioned reachable relay/rendezvous host or the onion option; WireGuard does not discover an independent path. Do not expose port 8443 directly to the internet for this milestone.

### Optional onion endpoint

Install Tor in the guest, append the reviewed `tor-onion.conf.example` fragment to its configuration, validate with `tor --verify-config`, and restart its distro service. Read `/var/lib/tor/torx-relay/hostname` locally after bootstrap. The onion maps port 443 to the loopback **TLS** listener. Preserve `/var/lib/tor/torx-relay` as secret identity material; never commit it. Configure Android explicitly with the onion endpoint and pinned TLS identity. Onion reachability, TLS pinning, and application authentication must each pass separately. This does not need inbound router forwarding, but does require functional Tor connectivity.

For combined WireGuard and onion access, this first service has one listener. Use a separately reviewed local TCP proxy/second listener design; do not casually switch to `0.0.0.0` or remove TLS. Validate one path first.

## 5. Threat model and operations

| Threat / failure | Control and remaining risk |
| --- | --- |
| Compromised relay or laptop host | Existing end-to-end ciphertext protects content only to the extent verified in Android. Server sees enrolled public keys, mailbox identifiers, sizes/times and connecting IPs; it can drop, delay, replay, correlate or deny traffic. VM isolation cannot protect against a compromised host. |
| Unauthorized insert/read/ack | Enrolled existing Ed25519 keys authenticate signed requests bound to method/path/body/server ID/time/nonce. Recipient authorization and recipient-bound acknowledgments must pass protocol tests. Keys removed from allowlist require service restart. |
| Replay / crash / offline retries | Persisted queue and stable message identifiers support retry. Check the server protocol's replay window and duplicate retention; do not infer eternal deduplication. End-to-end replay acceptance remains an Android responsibility. |
| Network interception | TLS with authenticated pin distribution plus optional WireGuard/Tor. Pin mismatch must fail closed. VPN provides network access, not end-to-end message authenticity. |
| Resource exhaustion | Server request, queue, sender/mailbox, retention and service memory limits bound exposure. Enrolled users may still deny service within their quotas; internet-facing denial of service needs upstream protection. |
| Lost phone | Revoke its relay identity public key, restart service, revoke its WireGuard peer and persist the updated peer configuration. Existing ciphertext already delivered cannot be recalled. Re-enroll a replacement identity through the app's existing verified procedure. |
| Logs and backups | Do not log authorization headers, raw ciphertext, private keys, or full mailbox identifiers. Review real journal output. Protect disk, swap, VM snapshots and backups with host/guest encryption and access controls. |
| Clock error | Request timestamp checks require accurate clocks. Verify `timedatectl status`; during extended offline LAN use, clock drift can stop authentication. Do not widen replay windows silently. |
| Laptop sleep/power/router change | Server disappears while host sleeps or VM stops. Windows lid behavior, power loss, Wi-Fi changes and mobile handover require test evidence. VM autosave does not provide high availability. |

Backups: stop the service to capture a consistent store and configuration, copy to encrypted offline storage with access restricted to the administrator, then restart. Include TLS/server identity, allowlist, WireGuard and optional onion keys only in encrypted backups. Keep an explicit bounded backup rotation (for example seven daily copies); mailbox expiry does not erase old backups. Restore into an isolated guest first, verify IDs and permissions, and test pending-delivery retry. Never run two writable clones of the same mailbox store or leak a snapshot to a public artifact. Metadata deletion and SSD secure erasure are not guaranteed by file unlinking.

Upgrades: retain a verified previous binary and protected config/store snapshot, stop relay, replace only binary, start and verify health/authenticated exchange, then roll back binary if needed. Any future storage migration needs a documented compatibility/restore plan. Keep Ubuntu security updates automatic; schedule guest reboots and communicate expected outages. Monitor `systemctl is-active`, journal errors, disk space, TLS expiry, `wg show ... latest-handshakes`, and actual authenticated send/receive checks. Do not treat a stale idle peer handshake alone as failure.

## 6. Verification and controlled Android release gates

Record exact commit, server binary hash, APK signer/version, guest network mode, device IDs and test timestamps. Required evidence:

1. Ubuntu image hash/signature; VM boots; dedicated admin key-only login; root/password SSH rejected; firewall and listeners inspected; time synchronized.
2. Relay tests pass: unregistered identity, invalid signature, wrong server ID, stale/replayed nonce, wrong recipient access/ack, duplicates, quota, expiry, restart and atomic persistence. Inspect server tests for actual coverage.
3. On the chosen physical route: TLS handshake succeeds with expected pin; wrong pin fails; authenticated submit/poll/ack succeeds; server cannot decrypt a captured envelope.
4. Two designated phones: same existing chat/identities/history; explicit private-server enablement; delivery while recipient offline; restart VM/phone and retry without duplicate UI messages; acknowledgments are authentic; disablement stops server routing.
5. Disconnect internet while retaining LAN and repeat local delivery; separately sever the LAN and verify honest disconnected/pending status. No national shutdown claim follows from either test.
6. Small encrypted attachment/call-signaling tests only if the Android path actually supports them. Signaling delivery does not establish working voice media.
7. Run the Android project's required unit/build/lint checks, verify signed APK signer matches installed app and versionCode increases, install as an update without clearing data, verify identity/history continuity. Existing update metadata and APK digest must match.
8. Prepare a draft/pre-release for the designated testers. Review updater selection logic before publication: a GitHub pre-release is not inherently a device allowlist. Do not publish global update metadata until the controlled device gates pass. Do not commit private keys/configs/VM images/backup files; inspect the staged paths.

No production-readiness, device-installation, internet-reachability, or voice-call claim is justified by static checks alone.


## Sender capacity and ephemeral events

The VM provisioning profile permits 1024 retained envelopes per sender within the existing 4096-record global cap and unchanged 8 MiB sender/mailbox byte caps. This counts encrypted protocol controls and delivered-message tombstones, not just visible chat messages. The low-level Go default remains conservative if no explicit profile is supplied. Size capacity for protocol overhead and monitor saturation; do not remove quotas.

An existing VM can apply a bounded sender-capacity change with set-relay-capacity.py --sender-messages 1024 as root. The helper retains a root-only configuration backup, preserves identity/certificate/storage settings, restarts only torx-relay and restores the original configuration if service restart fails. No mailbox is reset.

From Android build 11, disposable presence/typing events are excluded from the durable private mailbox and use live transports. Authenticated expired ephemeral events retained by older clients can be consumed without changing presence, typing or ratchet state. Do not delete or re-encrypt ordinary queued messages to recover capacity.
