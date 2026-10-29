# Background messaging repair - build 9 candidate

Build 8 passed the UI unlock gate to both relay HTTP authorization and the transport. MainActivity records its background timestamp; AppUnlockPolicy denies after the configured lock timeout. A 500 ms monitor then cancelled relay requests and marked the transport disconnected, even while its process and foreground service were alive.

Build 9 removes UI unlock from transport authorization. Server configuration, authentication, exact certificate pin, hostname verification, ciphertext validation and database-commit-before-mailbox-ack remain. Explicit disable still cancels operations. The same incoming funnel used by Tor receives background private-server frames. UI unlock, notification-action gates, key protection and database schema are unchanged.

The core service uses remoteMessaging on Android 14+ for device-to-device text transfer. The separate bounded WorkManager dataSync service is unchanged. Android 15+ gives dataSync a six-hour background budget; this is a separate long-duration limitation, not evidence that the reported short disconnect hit that limit.

Official references:
- https://developer.android.com/develop/background-work/services/fgs/service-types#remote-messaging
- https://developer.android.com/develop/background-work/services/fgs/timeout

Successful authenticated private-server operations emit a safe local diagnostic with no addresses, identity keys or payloads. This permits observation without reopening the app and changing lifecycle state.

Verification results are recorded below. Regression covers incoming frame processing and mailbox acknowledgment plus sending already-encrypted queued bytes after screen authorization expires. Configuration disable/change still resets reachability. The hardware authorization checks remain authoritative if unavailable after process recreation.

No continuous-connectivity guarantee applies after user Force stop, OS termination, physical network loss or device shutdown. Encrypted server mailboxes retain messages during offline intervals. OEM battery restrictions and prolonged screen-off/Doze require separate runtime evidence; no battery or security settings are changed.
## Verification record

- Focused private transport and AppUnlockPolicy tests: passed.
- First full run: 584 tests, 583 passed, one failed. The Kotlin/Go localhost integration fixture certificate had expired. A strict TLS probe independently reported CERTIFICATE_VERIFY_FAILED / certificate has expired. No TLS checks were disabled.
- Created a new disposable fixture with the existing Go testfixture tool, then enabled its open-registration mode and empty enrollment list. No VM configuration, identity, certificate or queued messages changed.
- Full rerun and release/lint checks: passed; see completed candidate checks below.
## Additional phone evidence

On the Realme (Android API 36), dumpsys activity exit-info recorded build 8 PID 3812 killed by the system at device timestamp 2026-10-27 18:21:06: reason 13 OTHER KILLS BY SYSTEM, subreason 2099 UNKNOWN, description o-kill(99), importance 125. A later process PID 19331 and its foreground-service wake lock were observed. The crash buffer did not contain a matching app exception. This establishes a system termination, not a proven battery-setting root cause. Evidence: release-artifacts/server-first/realme-build8-background-exit.txt.

The lock-related cancellation and a system process kill are distinct failure modes. The code repair does not claim to override OEM process management. Real-device background survival must be reported with duration, PID continuity, service state and successful authenticated operation timestamps.
## Candidate verification completed

Build 9 / 0.1.2-rc5:
- All 584 JVM tests passed, zero failures/errors/skips, including Kotlin/Go TLS interoperability against the fresh disposable fixture.
- assembleRelease and lintRelease passed. Lint: zero errors, 52 warnings.
- APK production signer verified; signed-candidate, ZIP alignment and Tor JNI contract checks passed.
- APK SHA256: 06bde7313a40969550efe2fa9dbbeea91d8f63ca2968b0825389ed81613e8864.
- Installed in place on Realme e4a7f4c0 with ADB Success. On-device APK hash matched. Version code 9; original first install 2026-10-03 23:21:36 preserved.
- MainActivity launched successfully; new PID 12687. Android reported isForeground=true and type 0x200 (remoteMessaging).
- Successful authenticated server operations were observed before backgrounding. The diagnostic event is named private_server_poll but is emitted from the shared success callback for both mailbox polls and submissions; it proves authenticated relay operations, not that every logged event is an empty mailbox poll.
- Background observation completed for at least 247 seconds while other apps were foreground. Two-phone background message delivery and long screen-off/Doze survival remain unverified. No messages were composed by the agent; normal existing outbox processing continued.

## Physical background result

At least 247 seconds continuously backgrounded while other apps were foreground: PID stayed 12687, remoteMessaging foreground service stayed active, and authenticated private-server operations continued through device timestamp 18:46:58 on 2026-10-27. No new process termination appeared in the observed exit history. TorX-One was not reopened to trigger reconnection during that interval.

This confirms bounded background connectivity on the connected Realme, not an all-night guarantee or a two-phone message-delivery result. Vivo was absent from ADB and was not updated to build 9. User Force stop, OS/OEM termination and network loss remain external limitations. Persistent encrypted server mailboxes provide offline retention; existing automatic fallback remains.

Evidence: release-artifacts/server-first/validation-build9.json, unit-build9-summary.json, candidate-build9-verification.json, tor-jni-build9.json, server-first-build9-confirm.log, and the preserved build 9 mapping. The production-signed APK is release-artifacts/server-first/torxone-v0.1.2-rc5-build9.apk. No GitHub release was published.
## Subsequent real delivery evidence

At device timestamp 2026-10-27 18:59:09, outgoing directional sequence 34 (diagnostic delivery hash 060875ae4282) was accepted by PRIVATE_SERVER. At 19:00:55, the same delivery hash and sequence produced ack_received, followed by message_delivered state ACK_COMMITTED. This proves an authenticated recipient acknowledgment for that particular existing user message, about 106 seconds after server acceptance. It does not prove every queued message delivered or identify the distant phone's precise lifecycle state at receipt. The user reported the distant app was not open. Its current build and background settings were not remotely inspected.
