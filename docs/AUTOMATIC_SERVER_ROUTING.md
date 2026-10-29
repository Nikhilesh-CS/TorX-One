> Current deployment: [laptop HTTPS server](LAPTOP_HTTPS_SERVER.md). Build 12 replaces this operator's bundled onion route with the signed HTTPS Funnel configuration while preserving opt-outs and custom servers. The deployment evidence below describes earlier builds.

# Automatic server routing â€” implementation and deployment

This supersedes the original optional/Tor-first private-server design for the operator's requested TorX-One distribution. The signed app bundles this operator's public onion endpoint, server ID and leaf-certificate pin, enabled for installations with no saved server preference. Existing custom settings and explicit opt-outs are preserved. Manual imports remain disabled until enabled by the user. Identities, conversations, Room schema, ciphertext and message IDs are unchanged.

## Runtime behavior

The app polls the configured mailbox with signed requests while enabled and allowed to run by Android, including while the chat UI is locked. After authenticated reachability, the router tries the server first. A failed server send uses the existing bounded router to try Tor, local transports and other registered relays. An offline/unauthenticated server is skipped immediately on subsequent sends; polling probes recovery with bounded backoff (up to 120 seconds). First recovery wakes the durable outbox and restores server preference. All routes receive the same envelope bytes. Existing authenticated receipts and durable queues determine delivery and retries; server acceptance is not recipient delivery. No new test messages are sent to existing contacts by deployment.

This onion server still requires working embedded Tor on the phones. Falling back to direct peer Tor helps when the laptop/server is down; it does not bypass a Tor-wide outage. Other transports work only when implemented, enabled and physically reachable. Android background execution restrictions, host sleep and laptop power affect availability. UI app lock protects user actions without deliberately disconnecting the private mailbox (build 9 onward). Hardware key authorization can still require unlock after process recreation.

## Open membership

The guest must explicitly set `openRegistration: true` using the upgraded binary. Any correctly signed request can join using its existing Ed25519 identity; there is no second identity or shared registration password. Each request is bound to server ID, route, body, time and nonce. Mailboxes are SHA256(public key), so clients can access only their own mailbox. Messages may be queued for a valid recipient mailbox before its first connection. Ciphertext, retention and storage quotas remain enforced. Closed configurations retain the enrolled-key requirement.

Open membership allows attackers to generate many identities: signature verification proves key ownership, not a unique human or trusted app installation. Global request/concurrency/storage limits and a capped 4096-entry identity rate limiter bound resource growth, but cannot guarantee availability against sustained Sybil abuse. Idle limiter entries expire after five minutes when capacity is needed. `blockedPublicKeys` (up to 256 canonical Base64 public keys) denies revoked identities even in open mode; removing a key from `publicKeys` alone does not revoke open access.

## Apply the guest update

From normal Windows PowerShell:

```powershell
& "C:\Projects\torX One\infra\private-server\Update-PrivateServer.ps1"
```

The helper copies the built Linux relay and `upgrade-relay.sh`, then runs the protected update over key-only SSH. Enter the key passphrase and Ubuntu sudo password locally when prompted. It checks the copied binary SHA256, saves a root-only backup, stops the service, preserves all identity/database files, enables open membership and starts the service. A startup failure restores the old binary/config. Review the output and recheck phone authenticated connectivity after success. Do not run a second VM clone of the same mailbox.

## App update

Build 6 / 0.1.2-rc2 contains automatic defaults and server-first routing. It must be signed by the existing production signer and installed as an in-place update. New users need no server-configuration import or public-key copying. Existing users who explicitly disabled the server retain their opt-out and can enable it in Settings > Connections > Private server. Existing contact pairing is still necessary; registration does not create contacts.

The currently pinned certificate is issued for 90 days. Certificate replacement needs a planned authenticated pin update (currently a signed app update); never disable pin or hostname verification to renew it. Keep the onion identity stable. Controlled USB installation is not evidence of GitHub updater distribution, two-phone delivery or outage recovery on physical devices. Those checks remain separate deployment gates.

## Verification evidence

See `release-artifacts/server-first-build6.log` for Android checks, `automatic_membership_test.go` for open membership/replay/ownership/revocation tests, `ServerFirstRoutingTest.kt` for primary/fallback/recovery order and unchanged bytes, `BundledServerConfigTest.kt` for defaults and preserved opt-outs, and `PrivateServerTransportTest.kt` for reachability/outbox/background and configuration recovery. These tests do not establish physical two-device delivery or implementations of every named transport.
## Final local check results

- Android: 580 JVM tests passed, zero failures/errors/skips. The full rerun included the Kotlin TLS client against the new Go binary in open-registration mode with an empty enrollment list.
- Go: 18 top-level tests and existing subtests passed; go vet passed. A static Linux amd64 binary was built.
- Release: assembleRelease and lintRelease completed successfully. Lint: zero errors, 52 warnings.
- Signed build 6 / 0.1.2-rc2: existing production signer verified; APK SHA256 `fd37bac0554cbab9e78f3bd6e2c5741a9e687c5c41655afe3cdff74ed7bd6da6`. Alignment and Tor JNI checks passed; packaged defaults match the guest trust anchors.
- Linux relay SHA256: `1c23ec9c4743ad3a518f72cb6d59a6bb885bb323bdcc8cfd6f816a84edb46e48`.
- Guest upgrade applied: open membership enabled, service active, protected backup retained. Live checks using an ephemeral identity returned health 200 through the onion endpoint, replay 401, forged signature 401, wrong server ID 401 and an empty new mailbox. Server identity/pin were verified unchanged. No real contact messages were submitted or retrieved. Build 6 was subsequently installed in place on the connected phone: installed APK hash matched the signed candidate, UID and original install timestamp were unchanged, and MainActivity launched successfully. Runtime initially reported the server unreachable; direct Tor accepted queued sends, then the app automatically recovered and PRIVATE_SERVER accepted queued encrypted messages. A separate ephemeral signed health probe through the phone's Tor SOCKS route returned 200 with the expected pinned certificate. No messages were composed by the agent; the app processed its existing outbox. Recipient acknowledgments and a controlled physical server-shutdown test are still unverified. GitHub CLI is signed out; no release has been published. Physical two-phone server shutdown/fallback/recovery remains unverified.

Machine-readable evidence: `release-artifacts/server-first/validation.json`. The signed APK and ready release notes are beside it. The new guest upgrade script has been reviewed and the Windows helper parsed successfully, and the guest upgrade and Python verification probe executed successfully on Ubuntu.
## Background continuity repair

Build 9 removes the UI unlock gate from relay polling and uses the remoteMessaging foreground-service type for device-to-device text transfer on Android 14+. See BACKGROUND_MESSAGING_REPAIR.md for cause, security boundary, test results and physical-device evidence. Earlier validation results above describe their respective builds.
