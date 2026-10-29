# Private server integration decision â€” 2026-10-25

> Updated requirement: the build 6 distribution uses automatic signed membership and server-first routing with automatic fallback. See [automatic server routing](AUTOMATIC_SERVER_ROUTING.md) for the current behavior and safe update command. The original setup steps below describe the earlier manual-enrollment milestone.

Baseline: `96b620e`, branch `codex/release-hardening`. Existing untracked audit reports are preserved. The companion `PRIVATE_SERVER_ARCHITECTURE_AUDIT.md` records the repository inspection; historical device claims are not new evidence.

## Decisions before Android changes

- Preserve `Transport.kt` opaque-byte contract, `TransportRouter.kt` Tor-first policy, `TorXAgent.kt` durable envelope IDs and authenticated recipient receipts. Add one explicitly enabled fallback after existing local candidates. Never mark a message delivered just because a server accepted it.
- Authenticate relay requests with `IdentityRepository.sign` using existing Ed25519 keys. Enroll public keys through the server administrator; no new user passwords, identity private keys or E2EE secrets on the server. Derive mailbox names as SHA-256 of the enrolled public key. This is pseudonymous and linkable, not anonymous.
- Use a single Go service with SQLite and HTTPS. Domain-separated signatures bind server identity, method, path, timestamp, nonce and exact body digest. Persist nonces, messages, quotas and acknowledgment tombstones transactionally. Limit envelopes, batches, storage and request frequency.
- Require an independently checked TLS certificate SHA-256 pin plus server ID. Import configuration into encrypted app preferences, disabled by default. An explicit enable action authorizes fallback for existing authenticated contacts; mailbox routes are derived from their stored signing keys, never transport hints. Initial pairing still uses existing Tor/Nearby.
- Receive via existing `IncomingTransportHub`; remove a mailbox entry only after its authenticated handler succeeds. Allow existing encrypted dedicated media chunks within 64 KiB. Refuse in-memory-only transport fragments on this route, because removing a fragment before durable reassembly would lose it after a crash. Existing media transfer acknowledgments/retry/integrity remain authoritative. The mailbox is not a new media engine.
- Keep Tor onion access separate from direct LAN/WireGuard access. Onion endpoints must use embedded Tor SOCKS with no direct fallback. Direct HTTPS uses the OS network, including an external WireGuard client if configured. Server metadata and direct source-address visibility are disclosed before enablement.
- Reuse existing application startup and core foreground-service lifecycle. No in-app VPN or extra always-on service. Android suspension/process death can delay polling; durable mail remains on the server until acknowledged or expired. Device battery/background proof is required.

## Network boundaries

Internet: LAN-reachable/WireGuard-reachable HTTPS or onion service. WireGuard requires a reachable UDP endpoint, explicit forwarding or external relay; it does not traverse arbitrary CGNAT by itself. NAT VM starts with localhost SSH only. Bridged Wi-Fi must be tested for the actual adapter.

Local outage: existing Nearby operates where local radios, permissions and platform services permit; private LAN HTTPS can operate without internet after local enrollment/configuration. No external login is required during relay operation. Existing Nearby is not proof of a standalone Wi-Fi Direct or Bluetooth implementation.

National outage: unsolved without an independently functioning physical path. Existing transport interfaces retain extension points; no VPN, Tor or VM can create that path.

## Threat model and limits

Compromised server can observe enrolled keys, mailbox relationships, timing, IP addresses, ciphertext lengths and retention; it can drop, delay, replay or reorder ciphertext. Existing authenticated encryption and receive deduplication protect content and acceptance; they do not guarantee availability or conceal metadata. A malicious enrolled sender can consume bounded quotas; per-sender limits, enrollment revocation and fair mailbox retrieval limit damage. A stolen unlocked phone can use its signing identity; revoke its key and re-establish verified contacts following existing identity recovery procedures. TLS pin changes require trusted re-import; do not silently trust rotation. Disablement cancels relay I/O but cannot retract ciphertext already committed remotely. Expiration and disk deletion do not securely erase snapshots/backups; encrypt the host storage and bound backup retention.

Replay prevention depends on bounded clock skew and durable nonce storage. Keep Ubuntu time synchronized; auth failure after clock change is visible. SQLite loss/restore may replay already delivered ciphertext, which the app must continue to deduplicate. Disk exhaustion must fail writes without reporting acceptance. Laptop sleep, power failure, VM shutdown and Windows/Ubuntu updates interrupt availability. No realtime voice-media claim follows from delivering call signaling.

## Release boundary

Existing GitHub automation creates draft releases; current updater checks latest published stable and has no test cohort. Do not publish this candidate to stable before real old-to-new upgrade and two-device delivery/recovery checks. Prepare local artifacts/evidence and a controlled draft only after build/signing checks; selected testers must explicitly install the candidate using the existing signer and a greater versionCode. Never replace the production signing key or uninstall to work around upgrade failure.

## Primary references

- https://www.wireguard.com/quickstart/ â€” keys, peer routes, NAT keepalive.
- https://developer.android.com/develop/connectivity/vpn â€” user consent, one active VPN per profile, lifecycle.
- https://community.torproject.org/onion-services/setup/ â€” onion service mapping and identity key protection.
- https://www.virtualbox.org/manual/ch06.html â€” adapter modes (local installed VBox help also used by provisioning).
