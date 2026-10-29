# Private server implementation and validation — 2026-10-26

This report covers the initial infrastructure validation before a phone was available. [Phone A follow-up](PHONE_VALIDATION_2026-10-26.md) records the subsequent signed build-5 upgrade and supersedes its device-availability/version/signing status.

Baseline: `96b620e`, branch `codex/release-hardening`, workspace `C:\Projects\torX One`. Existing untracked reports were preserved. The architecture inspection completed before Android edits is in [PRIVATE_SERVER_ARCHITECTURE_AUDIT.md](PRIVATE_SERVER_ARCHITECTURE_AUDIT.md); design and threat-model decisions are in [PRIVATE_SERVER_DESIGN.md](PRIVATE_SERVER_DESIGN.md).

## Implemented

- One Go HTTPS/SQLite relay: existing Ed25519 identity enrollment, server-bound signed requests, durable replay prevention, offline ciphertext mailboxes, ACK tombstones, duplicate rejection, retention, retrieval leases, rate limits and storage quotas. The server receives no application E2EE private keys.
- An explicitly enabled Android fallback using the existing opaque-byte `Transport` contract. Tor and existing local routes keep their priority. Mailboxes derive from stored contact public keys and the matching existing send queue. Contact pairing, chat UI, Room schema/history, cryptographic identities and Tor configuration remain in place.
- Encrypted configuration storage, trusted server/certificate import, disabled imports, connection/failure/last-success display, existing identity signing, direct HTTPS for LAN/external WireGuard, and embedded-Tor SOCKS for onion endpoints. Disablement/app locking cancel pending signing and network I/O.
- Mailbox removal follows authenticated local processing and durable application ACK scheduling. A receiver-commit/ACK-storage-failure regression verifies that retries remain possible without duplicate messages. In-memory-only media fragments are excluded from this durable route; bounded complete encrypted chunks reuse existing media handling.
- Authenticated connection recovery wakes the existing durable outbox once, including when the VM starts after retry exhaustion. Healthy polling and rejected/rate-limited submissions do not continually reset retries.
- Ubuntu acquisition, stopped VirtualBox VM creation, guest SSH/firewall/update/time hardening, systemd installation, optional WireGuard/onion configuration, public enrollment/configuration examples, a disposable integration-fixture generator, and deployment/recovery documentation. These scripts are preparation, not guest deployment evidence.

## Final observed results

| Check | Result |
| --- | --- |
| Full Android JVM suite | **574 tests; 0 failures, 0 errors, 0 skips** |
| Debug APK | Built successfully |
| Android instrumentation APK | Built successfully; not executed on a device |
| Release APK | R8/resource shrinking and unsigned packaging passed |
| Debug and release lint | Each: **0 errors, 52 warnings** |
| Final combined Gradle run | `BUILD SUCCESSFUL`, 16m 32s; 139 tasks, 33 executed |
| Packaged release Tor JNI contract | Verified: TorService, 4 required instance fields and 6 native methods retained |
| Native APK inventory | 28 shared-library entries inventoried; not a vulnerability scan or ABI runtime test |
| Go HTTPS/SQLite suite | **14 top-level tests and 19 subtests passed**; fixture helper compiled |
| Go vet and dependency verification | Passed |
| Known-vulnerability scan | govulncheck 1.9.0 reported no findings at the recorded check; not a security guarantee |
| Linux amd64 static relay and Windows relay | Built successfully |
| Client against final relay binary | Both HTTPS/signing-cancellation contract tests passed using the actual Gradle JVM runtime classpath and a fresh localhost fixture |
| Provisioning script validation | Initial PowerShell parsing and Bash syntax checks passed; guest execution unverified |
| Ubuntu ISO | 24.04.5 server amd64 downloaded and SHA-256 verified over official HTTPS; independent GPG verification unverified |
| VirtualBox guest creation | Blocked by `VirtualBoxClientWrap E_ACCESSDENIED (0x80070005)` when querying VMs; also reproduced with an isolated workspace profile |
| Physical phones, installation and upgrade | Unverified; ADB listed no devices |
| Actual WireGuard/onion/LAN routing, two-phone delivery and voice media | Unverified |
| Production signing, GitHub publication and remote CI | Not performed; CI is configured locally |

The final build includes `testDebugUnitTest`, `assembleDebug`, `assembleDebugAndroidTest`, `lintDebug`, `assembleRelease` and `lintRelease`. Its log is `release-artifacts/private-server-complete.log`. The fresh JUnit XML and lint reports are under `android/app/build/`. Earlier interrupted/failed attempts remain under separate log names and are not final-pass evidence.

The live client test verifies existing Ed25519 signing into real pinned HTTPS, submit/retry/poll/ACK, duplicate-after-deletion behavior, wrong-pin rejection, wrong-server-ID rejection, and signing-stage cancellation. The fixture starts/stops inside the test and contains disposable test identities only. A separate final-binary rerun passed in 6.913s (`release-artifacts/private-server-final-contract.log`). The initial selected-source harness also passed 30 tests; the full configured Android suite above supersedes its narrower dependency coverage. None of these JVM checks prove Android Keystore, native runtime, UI or physical networking behavior.

## Artifact integrity

The full path/size/SHA-256 manifest is `release-artifacts/private-server-summary.json`.

| Artifact | SHA-256 |
| --- | --- |
| Debug APK | `98883a65cd5a642949800d67eea05476264851f64ca8c7fc2bbcac125e941573` |
| Unsigned release APK | `d177dd38a9dd6096becaa2c2a41889a54c1a09cab8ab270925a2cc4ea36a9ac8` |
| Linux relay | `0678827255067efa4d36be38d8f618b47708163d35a05d4c57d7d29606efccb5` |
| Windows relay | `98b69bdba669e2006840b602603e776289184eba8353893638d128be6f9312e1` |
| Ubuntu ISO | `97f3d7ffb032c3eb3b23d2c8be9cc76e60c2c1f2c0146ba5ba9fe01cafae0fd8` |

The initial unsigned build-4 APK is archived at `release-artifacts/initial-private-server-v4-unsigned.apk`; current build-output paths may contain the later build-5 candidate. Other APKs are under `android/app/build/outputs/apk/`; relay binaries are under ignored `server/private-relay/bin/`; the ISO is under ignored `.tools/ubuntu/`. This initial validation used **0.1.1 / versionCode 4**; the later phone candidate is **0.1.2-rc1 / versionCode 5**. Debug-signed and unsigned APKs are validation artifacts, not approved upgrades for existing production-signed installations. No production signing key was accessed during this initial phase. The later controlled phone upgrade used the existing signer as documented in the follow-up report. No GitHub release was published.

## Security and validation limits

Both lint variants retain `CustomX509TrustManager` for the explicitly pinned self-signed TLS path. The client compares the independently imported DER SHA-256, checks certificate validity, and retains the default hostname verifier. Wrong pins fail in real JVM HTTPS tests. No lint suppression was added. Android TLS/SOCKS behavior remains a device acceptance gate. Android 8's [AOSP HTTP SOCKS implementation](https://android.googlesource.com/platform/external/okhttp/+/android-8.0.0_r1/okhttp/src/main/java/com/squareup/okhttp/internal/http/RouteSelector.java) uses unresolved destination addresses; that source inspection does not replace testing actual phones.

Retrieval remains at most 16 records and additionally limits aggregate Base64 payload to 64 KiB, always allowing one full maximum-size frame. Only returned records receive leases, so subsequent requests progress. This reduces oversized replies on slow links; it is not a throughput guarantee. File transfer reuses bounded existing encrypted chunks; complete attachment/resume and voice-media behavior remain unverified.

Java's Google Maven TLS downloads failed in this sandbox. Exact Android tooling artifacts were fetched from official Google HTTPS URLs with certificate verification into an ignored file repository, scoped to those exact modules by a temporary Gradle init script. Application dependency versions, repository configuration, TLS verification and lint rules were not weakened. Automatic approval review blocked an earlier temporary proxy-helper launch; the file-based method completed validation without that helper.

Independent Ubuntu GPG verification could not execute because Git's GPG runtime hit Windows named-object access restrictions. No trusted-signature result is claimed. A later Bash rerun hit the same runtime restriction; the initial script parser checks are preparation evidence only. No VM boot, guest SSH/firewall enforcement, kernel WireGuard, Linux service execution or power-loss experiment occurred. Windows Go race execution lacked cgo/C tooling; Linux CI is configured to run the race detector but has not run remotely.

A compromised server can observe routing/timing/size/source metadata, withhold or replay ciphertext, and deny availability. It cannot supply authenticated recipient ACKs or decrypt content merely by possessing its TLS/WireGuard/onion keys. A compromised host/device has broader consequences described in the threat model. SQLite deletion is not forensic erasure of snapshots/backups. Laptop sleep and power loss interrupt service.

## Next deployment steps

1. Open VirtualBox from the normal Windows desktop account and establish that `VBoxManage list vms` works. Independently verify the ISO signature, then use [New-PrivateServerVm.ps1](../infra/private-server/New-PrivateServerVm.ps1) with the downloaded image/hash. It creates a stopped 2 CPU / 3 GiB / dynamic 32 GiB NAT VM with localhost-only SSH forwarding.
2. Complete Ubuntu installation and follow the [deployment guide](../infra/private-server/README.md): prove key-only SSH before hardening; install the Linux relay; enroll both phones' existing public application keys; configure and verify one actually reachable WireGuard/LAN/onion path. Production secrets are generated locally and excluded from Git.
3. Import the independently verified public server configuration into each designated phone, explicitly enable it, and test offline mailbox/ACK recovery, duplicate suppression, server/app restart, app locking/disablement, a small attachment, network switching and local operation without internet. Call signaling and realtime media require separate evidence.
4. For any upgrade candidate, increment versionCode and use the existing production signing certificate. Verify old-to-new installation and history/identity preservation on designated devices before stable publication. The current updater has no cohort targeting; controlled drafts/manual testing are required until this gate passes. Do not uninstall to conceal a failed upgrade.

A VM, VPN or onion address requires a functioning underlying network. A national shutdown across separated locations remains unsolved without independent physical infrastructure.
