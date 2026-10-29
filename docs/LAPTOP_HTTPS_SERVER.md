# Laptop HTTPS messaging server

This supersedes the onion-only server route. The existing Go relay and SQLite mailbox stay inside the existing Ubuntu VM. Phones use HTTPS through a public Tailscale Funnel address; they do not install Tailscale. The app's separate peer Tor transport remains the automatic fallback, with durable retries if no route succeeds. Funnel is an external TCP relay, so this is not a geographically independent or shutdown-resistant network. It has provider bandwidth limits and availability constraints.

## Path and trust

Phone -> https://n-shadow.taild8329b.ts.net:443 -> Funnel raw TCP forwarding -> Windows 127.0.0.1:18443 -> authenticated local SSH forwarding -> Ubuntu 127.0.0.1:8443 -> existing encrypted mailbox.

Funnel forwards TLS bytes without terminating the relay's HTTPS connection in this configuration (`--tcp`, not `--tls-terminated-tcp`). The app still verifies the exact leaf-certificate SHA256, hostname and validity, then signs requests with its existing Ed25519 identity. Server ID, quotas, SQLite data, message IDs and Android E2E encryption are preserved. SSH remains key-only and loopback-forwarded on Windows port 2222. Guest SSH permits local forwarding only to 127.0.0.1:8443; no new router, VM or public administration port is opened.

A second relay certificate covers the Funnel hostname. The original certificate remains unchanged for a controlled transition; Go selects the matching certificate using TLS SNI. The root-only backup for the first deployment is `/root/torx-direct-backup-kOFGrvpH`. No mailbox database or application identity is copied into the repository.

Build 12 defaults to the HTTPS tunnel. Only the exact previous operator default (endpoint + server ID + pin) migrates to the new signed release default. An explicit opt-out stays disabled. Other custom servers remain unchanged; corrupt saved settings fail closed. Import still requires explicit enabling. Direct mailbox polling uses two seconds rather than the onion path's ten seconds; server acceptance is still not a recipient delivery receipt.

## Everyday start and stop

In the user's own Windows PowerShell:

```powershell
& "C:\Projects\torX One\infra\private-server\Start-LaptopServer.ps1"
```

The helper checks the existing Tailscale connection, configured hostname and Funnel target, starts the existing VM headlessly if needed, and opens the loopback SSH bridge. Enter the SSH key passphrase locally and leave that window open. It does not save credentials. Press Ctrl+C to close the bridge; apps should detect failed requests and use their other available transports. After an unplanned bridge disconnect, rerun the helper. Ubuntu shutdown, Windows sleep, laptop power loss, Internet loss, Tailscale expiration or tunnel failure also make this server unreachable. Closing the chat UI is unrelated to hosting.

The first Funnel setup uses `Enable-LaptopTunnel.ps1` and requires the account owner's browser approval. Neither helper alters unrelated Tailscale services. Do not rename the Tailscale machine or change the endpoint without a coordinated certificate and signed app configuration update.

## Expiration and rollback

The direct self-signed certificate is pinned and expires after 90 days. It must be renewed through a coordinated trusted pin update; no automatic pin bypass or acceptance of a replacement certificate is permitted. Keep the original certificate and onion identity files until migration is verified. The VM's Tor service was stopped, its master service disabled, and `tor@default.service` masked after direct phone tests passed. This does not disable embedded Tor on Android. For rollback, unmask/start the VM Tor service only if restoring the retired onion route is intended. Rollback restores the backed-up relay binary/config and SSH configuration, validates `sshd -t`, reloads SSH, and restarts the relay. Never reset the mailbox or reinstall the Android app to recover connectivity.

## Verification

`direct_tls_test.go` exercises real TLS handshakes against both certificates and rejects a wrong hostname. Go tests and vet passed before deployment. The guest validated its direct hostname and returned 401 to an unsigned request. `verify-direct-relay.py` authenticates the public certificate against the trusted SSH-transferred pin before sending any signed requests, then verifies signed health, replay and forgery rejection, an ephemeral encrypted self-mailbox, duplicate suppression and ACK deletion. The probe accesses no real contact mailbox. Its Python dependency is `cryptography`.

Public probe evidence: `release-artifacts/server-first/direct-funnel-probe.json`. Physical phone delivery, background receipt, outage fallback and recovery must be recorded separately after the signed build is installed. A public laptop probe alone is not proof of delivery between phones or of mobile-network connectivity.

## Completed physical validation — 28 October 2026

Both connected devices (Realme RMX5070 and Oppo CPH2729) received production-signed build 12 / 0.1.2-rc8 in place. Installed APK hashes match `0f2cf8c41d5ec6ff617dd685db57f504fe1098fcc98ba9ea8b35bc824c28f445`; original UIDs and first-install timestamps were preserved. No app data was cleared and no mailbox was reset.

- HTTPS messages arrived in both directions and authenticated delivery acknowledgments reached the senders.
- With the Oppo on its launcher for longer than the UI unlock grace period, it committed the new message, posted a notification, and returned its delivery ACK. Its process stayed unchanged.
- Stopping only the owned Windows SSH bridge made the primary server unreachable. With the VM's Tor service also stopped, a labeled test arrived through the phones' independent Tor transport and its ACK committed. The recipient displayed one copy despite repeated transmission of the same delivery ID.
- After restoring the bridge, both phones resumed authenticated HTTPS polling automatically. A new reverse-direction message used PRIVATE_SERVER and arrived; the sender UI showed Delivered.
- Both core foreground services reported `remoteMessaging` type 0x200.

This is a simulated server-path outage, not a literal power-off test. Separate distant mobile-carrier coverage, Doze/OEM long-duration behavior, and GitHub release distribution remain unverified. Device clock offsets differed by about 1.18 seconds; raw cross-device timestamps are retained as observations rather than precise latency benchmarks. The isolated public probe still passed after retiring the VM Tor service.

Validation: 590 Android JVM tests passed, zero failures/errors/skips, including the disposable Kotlin-to-Go TLS fixture on localhost:18444 (separate from the live bridge on 18443). Lint reported zero errors and 52 warnings. Signing, zip alignment and embedded Tor JNI checks passed. Go tests, vet and dual-certificate TLS handshakes passed. The first build attempt used an unavailable release-test task; the next caught a test expecting the old ten-second poll cadence. That assertion was updated for the two-second direct polling policy, and the full final check run passed.

Runtime evidence: `release-artifacts/two-phone-2026-10-28/build12-validation.json`, `build12-installed.json`, and `ui-events.jsonl`. Release evidence: `release-artifacts/server-first-build12.log`, `server-first/unit-build12-summary.json`, `server-first/candidate-build12-verification.json`, and `server-first/direct-funnel-probe.json`.

For everyday use, double-click `Start-TorX-Server.cmd` in the project folder or run the PowerShell command above. The currently running bridge is owned by this Codex session; use your own startup helper for future hosting sessions and leave its terminal window open. The public Funnel setting persists, but the SSH bridge is deliberately not installed as a credential-bearing background service.
