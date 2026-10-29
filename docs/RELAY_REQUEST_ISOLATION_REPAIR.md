# Relay request isolation repair - build 10 candidate

## Evidence and diagnosis

The user confirmed both phones are on build 9. The distant app was reported backgrounded. Realme diagnostics showed many independent relationship workers retrying while one outgoing sequence 34 was accepted by PRIVATE_SERVER at 18:59:09 and acknowledged at 19:00:55. This proves that message delivered after about 106 seconds, not that every queued message delivered.

Build 9 uses a single mutex for mailbox GET, mailbox ACK and every outgoing submission. A slow onion operation can monopolize that shared lane. Waiting for the mutex is outside the transport request deadline, but inside the router's 20-second fallback deadline.

The private transport also implements RecoverableTransport.invalidate(destination) by calling HTTP cancelAll. The router invokes invalidate for a timed-out/cancelled destination, so a failed attempt for one relationship can cancel the current mailbox operation and other relationships. HTTP already owns each individual socket with invokeOnCancellation; global cancellation is unnecessary for per-attempt cleanup.

These are confirmed code defects and consistent with live retry congestion. They do not establish the exact share of the observed delay caused by each defect, nor remotely prove the distant phone's lifecycle/queue state.

## Change

- Reserve one request slot for mailbox fetch/ack; allow at most four concurrent outgoing submissions.
- Include capacity waiting inside the same existing bounded request deadline.
- A locally saturated queue does not invalidate known authenticated reachability.
- Remove the private transport from RecoverableTransport. Router coroutine cancellation still cancels its HTTP request and closes that request's socket; it cannot call global cancelAll.
- Configuration changes/disablement retain explicit administrative global cancellation.
- Rename the shared successful-operation diagnostic to private_server_success; it can originate from a poll or submission, so it must not imply every event is a mailbox fetch.
- No protocol, keys, contact records, ciphertext, Room schema, server identity, certificate pin, retention policy or server data changes.

## Verification

Completed local regression cases:
1. A blocked onion mailbox connection does not block an outgoing submission.
2. Eight queued submissions keep concurrency bounded at four and cannot stop receive/commit/ACK.
3. A real router timeout cancels only its own request, leaving an in-flight mailbox request and another send alive.
4. Existing configuration, disabled routing, ciphertext validation, idempotency and fallback tests remain.

Physical runtime, far-phone update and recipient acknowledgment evidence must be reported separately. Server acceptance alone is never recipient delivery.
## Local checks completed

- Focused request-isolation/server-first routing tests passed.
- Full JVM suite: 587 passed, zero failures/errors/skips, including Kotlin/Go TLS integration against a fresh disposable local fixture. No production service was used by the integration test.
- Release APK assembled and production-signed. Candidate verifier, ZIP alignment and Tor JNI contract checks passed.
- Candidate: 0.1.2-rc6 / versionCode 10; SHA256 dfec4323a36f7988b163df463a4ae04ed97f83ae800ecc6a32e7e5f0f5b70219.
- Existing signer SHA256 ee9d73b0c70e66855a6cbf73dda8c5b0d5e26e9015f29d55a1e96875b5fe607a.
- Final release lint passed; physical installation and initial runtime results follow below.
## Physical installation and initial runtime

Build 10 installed successfully in place on Realme e4a7f4c0. On-device APK SHA256 matched the verified signed candidate. Original first-install timestamp 2026-10-03 23:21:36 was preserved. MainActivity launched successfully, PID 23743; Android reported remoteMessaging foreground type 0x200.

Authenticated private-server operations and accepted encrypted submissions were observed for several independent relationship hashes after startup. Example accepted-operation elapsed times were 5.5 to 11.8 seconds under the existing backlog. These observations do not establish a controlled before/after latency improvement or recipient delivery. Final lint: zero errors, 52 warnings.

The user reports build 9 on the distant phone. It was not remotely inspected or updated by this task. The build 10 APK is ready for its in-place update. A fresh human-composed test message and recipient acknowledgment are requested; new post-repair two-phone delivery is pending. No test messages were composed or sent by the agent.

Evidence: release-artifacts/server-first/validation-build10.json, unit-build10-summary.json, candidate-build10-verification.json, tor-jni-build10.json and server-first-build10.log. Production-signed APK: release-artifacts/server-first/torxone-v0.1.2-rc6-build10.apk.
