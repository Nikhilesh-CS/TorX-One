# Phone A upgrade validation — 2026-10-26

Device: RMX5070, Android 16 / API 36, arm64, 4 KiB pages. Hardware serial and private app contents are omitted from this committed report. Raw local evidence is in ignored `release-artifacts/phone-validation/`.

## Verified

| Check | Observed result |
| --- | --- |
| ADB | Connected and authorized |
| Previous application | `com.torxone.app`, 0.1.1 / versionCode 4 |
| Candidate | **0.1.2-rc1 / versionCode 5**, non-debuggable release APK |
| Signer continuity | Installed previous APK and candidate match SHA256 `ee9d73b0c70e66855a6cbf73dda8c5b0d5e26e9015f29d55a1e96875b5fe607a` |
| Candidate tests/build |574 JVM tests, 0 failures/errors/skips; release build and release lint passed |
| Release lint | 0 errors, 52 warnings; existing custom-pinned-trust-manager warning remains documented |
| Signing/packaging |APK signature verification, 16 KiB ZIP alignment check and packaged Tor JNI contract passed |
| Installation |`adb install -r` returned **Success**; package query confirmed build 5 |
| Installed bytes |Device APK SHA256 exactly matches the verified signed candidate |
| Android data-retention indicators |Application UID, data directory and original first-install timestamp unchanged |
| Launch |MainActivity launch returned **Status: ok**; process remained alive |
| Services |Core service observed in foreground; native TorService bound |
| Error log observation |No AndroidRuntime errors or application-init warnings appeared in the captured post-upgrade window |

Signed candidate: `release-artifacts/phone-validation/torxone-v0.1.2-rc1-build5.apk`.

SHA256: `5aa93a32de47bd5b89277b553d30de945ef674038290e2000990d2149aec27e4`.

Verification JSON: `build5-candidate-verification.json`; device evidence summary: `device-upgrade-summary.json`; build log: `build5-validation.log` (all under the ignored phone-validation directory). The local existing release key was used through the saved signing script; its password/private material was not printed, exported or changed.

## Remaining verification

- No uninstall, app-data clear, root access or private database extraction was performed. Unchanged Android data-retention indicators do not independently prove every conversation row or identity fingerprint: confirm existing chats/contacts and identity through the normal app UI.
- A bound Tor service and successful activity launch do not prove Tor bootstrap, peer reachability, message delivery or realtime voice.
- The private relay was not configured/enabled during these checks. Actual Android pinned-HTTPS/SOCKS/WireGuard behavior remains unverified. No messages were composed or sent to an existing contact for testing.
- Only one phone is connected. VM creation still fails with VirtualBox `E_ACCESSDENIED`; no Ubuntu guest/server was deployed.
- This was a controlled USB upgrade, not a GitHub updater test. No GitHub release was published. A later stable upgrade must use a versionCode greater than 5 and the same production signing identity.

Next: confirm history/contacts in the app, establish the Ubuntu VM through the normal Windows desktop session, configure/enroll designated devices, then connect the second test phone for the two-device checks in [the infrastructure guide](../infra/private-server/README.md).
