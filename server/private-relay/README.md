# TorX-One private mailbox relay

One Go process and a local SQLite database. It forwards opaque, already encrypted
TorX-One transport frames; it never decrypts messages and has no Android identity
private keys. Go avoids an additional JVM on the small Ubuntu VM; the pure-Go SQLite
driver supports reproducible Linux builds from Windows without a C toolchain.
This is an opt-in transport. Existing Tor delivery remains a separate route.

## Build and start

From this directory with Go 1.26 or newer:

```sh
go mod verify
go test ./...
go vet ./...
go build -trimpath -o bin/torx-private-relay .
./bin/torx-private-relay -config /etc/torx-relay/config.json
```

Use the repository's private-server provisioning instructions for service/user,
firewall, WireGuard and TLS installation. Start from `config.example.json`; its
placeholders intentionally fail validation. Generate a random server ID once with
`openssl rand -hex 32`. Enroll existing Android signing **public** keys by an
authenticated out-of-band exchange; never copy private identity keys to the VM.
`publicKeys` contains standard padded base64 encoding of the raw 32-byte Ed25519
keys, not DER/SPKI. Maximum 256 keys. Stop/restart the service after allowlist edits;
removing a key revokes HTTP access and message submissions to that mailbox. Pending
data still expires under the retention policy. No public registration API exists.

Default bind is loopback. Bind `10.77.0.1:8443` only after WireGuard is configured,
or a specifically firewalled LAN address for local experiments. Do not bind all
interfaces without reviewing firewall exposure. Only HTTPS is accepted. TLS 1.2
uses ECDHE + AES-GCM/ChaCha20; TLS 1.3 is supported. Android config pins lowercase
hex SHA-256 of the DER leaf certificate and must also verify hostname and expiry.
Keep the private TLS key and database out of Git and readable only by the service.
Certificate rotation requires distributing the new pin before switching endpoints.

The configured byte and message limits may be reduced, not increased beyond the
hard global ceilings in the example. Per-mailbox and per-sender limits must fit
inside global limits. Retention is 1..86400 seconds. Dedicated persistent storage
must be local: do not use SQLite on network shares. Run with `UMask=0077`.

## Signed protocol, version 1

Mailbox ID = lowercase hex SHA-256(raw Ed25519 public key). All endpoints require
an enrolled signing key. Headers, each exactly once:

* `X-TorX-Key`: standard padded base64 public key.
* `X-TorX-Time`: canonical decimal Unix seconds, within +/-60 seconds.
* `X-TorX-Nonce`: fresh random 16 bytes, encoded as 32 lowercase hex characters.
* `X-TorX-Signature`: standard padded base64 Ed25519 signature.

Sign the following UTF-8 bytes exactly, with LF separators and **no final LF**:

```text
TORX-RELAY-V1
{serverId}
{METHOD}
{path}
{timestamp}
{nonce}
{lowercase SHA-256 of exact body bytes}
```

Use `/v1/messages`, `/v1/health` or `/v1/ack` as the path, without query strings,
percent encoding or trailing slash. Empty GET body hashes to the SHA-256 of zero
bytes. Sign the serialized POST bytes, then transmit those same bytes. Re-sign
each HTTP retry with a fresh nonce/time and the same envelope ID. The first
accepted expiry remains authoritative even if a retry recomputes it. Server ID domain separation prevents cross-server request replay.
Persisted nonces last through the signed timestamp plus 61 seconds, including the
full window for a request first received 60 seconds early. Clocks must be kept
accurate; large backwards clock jumps are outside this replay protection model.

| Request | Result |
|---|---|
| `GET /v1/health` | `{"status":"ok"}` after signature verification |
| `POST /v1/messages` | `{"id":"64hex","recipient":"64hex","expiresAt":123,"payload":"base64"}`; 202 first acceptance, 200 identical retry |
| `GET /v1/messages` | `{"messages":[...]}` for the authenticated identity only, maximum 16 messages |
| `POST /v1/ack` | `{"ids":["64hex"]}`; 1..16 IDs; clears payloads only in the authenticated mailbox |

`id` is SHA-256 of decoded payload bytes, not the application's chat-message ID.
The original encrypted frame retains its application message ID unchanged across
transports. Payload is 1..65536 bytes; use existing encrypted media fragmentation
for small attachments. JSON request body maximum is 90KiB. Body fields are exact;
unknown fields and trailing JSON are rejected. Both sender and recipient must be
enrolled. Expiry must be in the future. On first insertion the server caps expiry
at its own receipt time plus configured retention, accommodating allowed clock skew. A duplicate from a different sender returns 409;
the same sender/payload/recipient retry after ACK returns 200 until original expiry.
Retries never extend the first stored expiry. SHA-256 payload IDs provide integrity
and deduplication, not sender authentication of the encrypted inner message.

GET caps aggregate base64 payloads at 64KiB per batch (plus bounded JSON metadata),
with a single first frame allowed to exceed this budget up to the normal 64KiB
decoded frame limit. It still returns at most 16 records. Frames excluded by the
byte budget remain unleased and available to the next request.
GET durably leases selected frames for 30 seconds, preventing a poisoned or
unprocessable oldest batch from permanently starving the rest of a mailbox.
After that interval, unacknowledged frames become retrievable again, including
after a server/client restart. Clients must validate the existing encrypted
protocol and persist the result before ACK. A mailbox ACK only confirms that the
mailbox payload can be removed; it does **not** replace TorX-One's authenticated
end-to-end delivery/read acknowledgement and does not prove a voice call works.
An enrolled malicious peer can still submit unusable frames within its quota.
Quotas, leases and administrative revocation bound this; the server cannot judge
encrypted content. Invitations/negotiation can travel as existing encrypted
signaling frames; real-time audio is outside this relay.

All rejection bodies are generic. Typical status codes: 400 invalid envelope,
401 authentication/replay rejection, 409 conflicting duplicate, 413 body limit,
429 rate/quota limit, 503 temporary storage/concurrency limit. An operation that
fails after authentication may consume its nonce. Retry using a fresh nonce.

## Durability and resource controls

SQLite `synchronous=FULL` commits occur before acceptance/ACK/lease responses.
ACK tombstones retain sender, recipient, ID and expiry until original expiry.
Count quotas include these tombstones; byte quotas count pending decoded payloads.
The three quota scopes are global, destination mailbox and submitting identity.
The SQLite page ceiling is 256MiB with standard 4KiB pages; ciphertext base64 and
indexes consume extra space beyond decoded-byte quotas. A rollback journal also
needs temporary free disk space. FULL sync relies on the guest/host storage honoring
flushes and is not a guarantee against faulty disks or malicious administrators.

Bounds: 64 TCP connections, 16 concurrent handlers, 40 requests/sec global burst
100, 4 requests/sec per enrolled key burst 20, 8KiB headers, 5-second headers,
10-second full reads, 15-second writes, 30-second idle timeout. Unauthorized calls
consume the global budget without allocating per-attacker state. Per-key rate
state is limited by the allowlist and charged only after signature verification,
so forged requests cannot exhaust a victim identity budget. HTTP/2 is disabled to keep connection/stream
accounting straightforward. Nonces are bounded by the global request budget and
expiry window. Rate buckets are in-memory and reset at restart; nonce/dedup state
does not. A one-minute timer removes expired records even without incoming traffic.
SQLite deletion is logical deletion, not guaranteed forensic erasure; encrypt the
VM disk and define encrypted backup retention. No request payload/key/IP logging
is added; lifecycle and retention failures use structured JSON logs.

## Threat model and operational limits

* A compromised relay can drop, delay, replay, enumerate stored routing metadata
  or deny service. Existing Android end-to-end encryption/authentication must
  reject tampering; relay authentication is not a replacement for it.
* The server observes enrolled keys, routing relationships, connection source,
  timing and ciphertext sizes. A private VPN changes reachability, not these facts.
* Stolen Android signing keys permit mailbox impersonation until revoked. Protect
  devices and verify identity fingerprints separately from relay enrollment.
* A compromised Windows host can inspect or modify its VM; a VM is not protection
  against its host administrator. Encrypt and protect the laptop and backups.
* Limits mitigate application resource abuse; network-layer DDoS still requires
  restricted reachability/firewalls. TLS handshakes are bounded by connection/time
  limits, but authenticated abusive clients can consume shared capacity.
* WireGuard needs a real IP route and does not traverse CGNAT automatically.
  Local LAN/VPN/Tor reachability requires actual testing. A national internet
  shutdown across separated sites remains unsolved without a physical transport.

## Verification scope

Automated tests exercise real signed HTTPS requests and file-backed SQLite:
unauthorized reads/writes, forged signatures, wrong server ID, changed bodies,
replay across restart/full skew window, durable delivery/ACK/dedup, ownership,
quota/expiry behavior, poisoned-batch leases, limits, concurrent duplicate writes,
revocation and TLS version negotiation. CI runs tests with the race detector,
vet, module verification and a Linux build. These checks do not prove VM deployment,
network reachability, phone integration, external WireGuard routing or two-device
message delivery. See the engineering validation report for actual run evidence.

## Reproduce the Android-to-Go contract test

The `tools/testfixture` helper generates a **disposable localhost-only test setup** with deterministic test identities, a fresh TLS key/certificate, and a new mailbox path. It refuses an existing output directory. Keep its output under ignored `local/`; never deploy this fixture or enroll real devices in it.

From `server/private-relay`, with a supported Go toolchain:

```powershell
go build -trimpath -o bin/torx-private-relay-test.exe .
$fixtureDirectory = 'local/e2e-' + (Get-Date -Format yyyyMMdd-HHmmss)
$fixture = go run ./tools/testfixture -dir $fixtureDirectory | ConvertFrom-Json
$env:TORX_RELAY_TEST_ENDPOINT = $fixture.endpoint
$env:TORX_RELAY_TEST_PIN = $fixture.certificateSha256
$env:TORX_RELAY_TEST_CONFIG = $fixture.configPath
$env:TORX_RELAY_TEST_BINARY = (Resolve-Path bin/torx-private-relay-test.exe).Path
Set-Location ../../android
.\gradlew.bat --no-daemon --no-parallel :app:testDebugUnitTest --tests 'com.torxone.app.transport.privateServer.*'
```

When `TORX_RELAY_TEST_BINARY` is supplied, the JVM test starts its own disposable relay, waits for authenticated readiness, and stops that child process in `finally`. With only endpoint/pin configured it uses an already-running fixture. Without endpoint/pin the optional live test is skipped. The ordinary transport/recovery tests still run. For Linux use the native `bin/torx-private-relay-test` executable and equivalent environment exports.
