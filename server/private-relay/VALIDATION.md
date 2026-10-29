# Local validation - 2026-10-26

Executed on Windows with the official Go 1.27.3 amd64 toolchain. The downloaded
archive was checked against SHA-256 from Go's HTTPS download metadata:
`f26081f438319757f8a1b46d7d0b2c5ec7583d4038e485e0aa725cfde7885fff`.
Toolchain source: [Go downloads](https://go.dev/dl/).
Caches/toolchain stay under ignored `.tools/`; binaries and disposable integration
certificates/config/database stay under ignored `server/private-relay/bin/` and
`server/private-relay/local/`.

| Check | Observed result |
|---|---|
| `go mod verify` | Passed, all modules verified |
| `go test -count=1 ./...` | Passed, 14 top-level tests and 19 subtests; latest run 9.550s; fixture helper also compiled |
| `go vet ./...` | Passed, exit 0 |
| `go run golang.org/x/vuln/cmd/govulncheck@latest ./...` | v1.9.0: No vulnerabilities found |
| `go build -trimpath -o bin/torx-private-relay-final.exe .` | Passed after final bounded-response fix; earlier equivalent-protocol fixture build started only on 127.0.0.1:18443 |
| `GOOS=linux GOARCH=amd64 CGO_ENABLED=0 go build -trimpath -o bin/torx-private-relay .` | Passed, static Linux artifact generated |
| `go test -race ./...` | Not executed successfully: Windows environment lacks enabled cgo/C compiler; Linux CI is configured to run it |

Linux binary SHA-256:
`0678827255067efa4d36be38d8f618b47708163d35a05d4c57d7d29606efccb5`.

Final Windows binary SHA-256:
`98b69bdba669e2006840b602603e776289184eba8353893638d128be6f9312e1`.

Tests use signed HTTPS requests against real TLS listeners and file-backed SQLite.
They verify authentication rejection, victim quota protection against forged
requests, isolated mailbox access, full-skew replay
persistence, delivery and ACK persistence, deduplication after ACK/restart, changed
retry expiry without extending storage, server-owned retention clamping, idle
expiry cleanup, sender/mailbox/global quotas, bounded payloads and aggregate
response bytes with unleased-frame progress, durable 30-second
retrieval leases, concurrent duplicate requests, allowlist revocation, and TLS
1.2/1.3 acceptance with TLS 1.1 rejection.

The localhost fixture uses disposable deterministic test identities (seed bytes
1 and 2 repeated 32 times) and a fresh temporary TLS certificate. It contains no
user identity material and must never be exposed or reused as production config.
The Android-to-Go integration result is recorded by the root engineering report.

Not established by these checks: Linux runtime execution, VM boot/provisioning,
WireGuard routing, phone installation, two-device encrypted-message delivery,
real-time voice, load/performance under adversarial traffic, or power-loss testing.
The vulnerability scan is a point-in-time known-vulnerability check, not proof that
all server/dependency code is secure. CI is configured but has not run remotely.
