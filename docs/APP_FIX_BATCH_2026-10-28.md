# App fix batch — 28 October 2026

The user authorized build and automated testing on 29 October 2026. Build 15 is signed, locally verified and installed/tested on the Realme. The photo-scroll repair and final validation are documented in `docs/CHAT_PHOTO_SCROLL_REPAIR.md`. Build 13 and build 14 did not pass the later photo-heavy-chat device check and are superseded. Publication has not been performed. The sections below preserve implementation-stage notes; the validation result at the end supersedes their deferred-test wording.

## 1. Ordinary chat opening should show the newest message

Source change completed; runtime validation pending the final batch.

The initial timeline repository anchored ordinary chat opens to the first unread message, potentially loading an older message window. The shared direct/group chat screen also explicitly scrolled to that unread entry. Normal opens now load the newest window and use the existing scroll-to-latest path. Explicit message targets (search results, starred messages and quote jumps) retain their history navigation. Unread markers/counts, stored messages and receipt behavior are unchanged.

Changed files: `MainActivity.kt` (initial timeline anchor) and `ui/screens/ChatScreen.kt` (entry scroll choice).

Final verification cases: open a chat with unread history longer than the timeline window; open a fully read chat; reopen after scrolling upward; open direct and group conversations; open an explicit search/message target; check quote jumps and scrolling older history without being pulled to the bottom by incoming messages.

## 2. Camera photos lose quality when sent

Source change completed; camera/device and end-to-end verification pending the final batch.

The chat used `TakePicturePreview`, which returns a small thumbnail bitmap, then encoded that thumbnail again as JPEG quality 92. The result was already missing the camera's original resolution before the media transfer started. The capture flow now uses `TakePicture` with an app-private FileProvider URI and reads the original camera file bytes, without resizing or JPEG recompression. Existing media encryption/chunking receives those original bytes; preview thumbnails are separate.

A dedicated non-exported camera provider grants read/write access only to the capture URI in the private `camera-captures/` cache directory. Captured-file cleanup is limited to that provider/root/filename; cancellation, preview dismissal and successful handoff remove the temporary capture, while gallery files are never deleted. Pending URI metadata is saveable across activity recreation. Launch errors use the existing visible error banner. The preview reuses the bounded EXIF-aware decoder so rotation metadata is respected without rewriting the original. The existing 32 MiB attachment preparation limit remains; oversized captures produce an error rather than silently lowering quality.

Changed files: `ui/screens/ChatScreen.kt`, `ui/components/AttachmentPreview.kt`, `ui/components/LocalImagePreview.kt`, `media/CameraCaptureStorage.kt`, `AndroidManifest.xml`, and `res/xml/camera_capture_paths.xml`.

Final verification cases: full-size capture on both phones, captured-file vs outgoing/received SHA256 and dimensions, portrait/front-camera EXIF rotation, thumbnail separation, camera cancellation, preview cancellation, camera launch failure, rotation/process recreation during capture/preview, oversized-photo errors, and gallery image/video/document flows. Confirm the camera provider exposes no paths outside the private capture directory. Check direct and group photo sends.

## 3. Tor peer connections repeatedly show "Connecting"

User clarified this issue concerns Tor, not the private server. Persistent server-channel work is not part of this fix.

The Tor sender already reuses matching healthy peer sockets. Both sender and receiver have a 90-second idle limit. Foreground presence announcements run every 20 seconds, but ONLINE announcements are suppressed when the user disables online-status sharing; presence is not a privacy-independent transport heartbeat. Earlier wording suggesting there are no periodic foreground packets was too broad.

Two source fixes are staged: the connection and message-info UI now says "Sending message" for `TRANSMITTING`, since this state does not prove a new socket is being created; and an ACK timeout attributed to another known transport no longer invalidates an otherwise healthy Tor peer stream. A timeout attributed to Tor still invalidates that peer's stream and updates its circuit health. Unknown attribution after restart still retires its potentially stale stream. Other peers remain isolated.

A deferred regression uses the real Tor connection manager with in-memory sockets to verify reuse survives private-server/Nearby ACK timeouts, while genuine Tor/unknown ACK failures reconnect only the affected peer. No tests/build have been run for these changes.

Active-use Tor keep-alive is now implemented in source, with validation deferred to the final batch. After an accepted, authenticated frame, updated receivers advertise optional maintenance support on the otherwise unused read half of the existing Tor socket. Only negotiated senders issue zero-length transport pings. Unauthenticated first-frame pings are rejected; receiver admission is never promoted by a heartbeat. Pings are rate-limited, and each response rechecks the admitted relationship, current connection ID/state and known-contact eligibility. The payload/ratchet/receipt protocols are unchanged.

While the app is resumed and unlocked, established eligible streams send a lightweight check every 20 seconds. The existing peer write mutex, active-writer admission limit, socket deadlines and 32-peer cache bound still apply. Missing or malformed responses retire only the owned peer socket; normal sends/retries can reconnect. Inactivity stops the keep-alive checks, so the existing 90-second idle cleanup resumes. No ONLINE/last-seen state is published or updated by these checks. Older peers that do not advertise support receive no pings and retain the old behavior; older senders can ignore the small optional capability response without changing their application framing. This keeps an established connection warm; it does not preconnect to every contact or guarantee connectivity across Android/network interruptions.

Deferred regression cases cover reuse for longer than the idle budget while active, idle cleanup after inactivity, old receiver compatibility, missing-response cleanup, unauthenticated heartbeat rejection and heartbeat flooding. Final device checks must distinguish actual `stream_created`/`stream_reused` events from UI labels, repeat messages within and beyond the idle interval, test both presence-sharing settings, block/delete/rotate a relationship, and check recovery after real network loss. No build or tests have been run for these changes.


## Automated validation — 29 October 2026

Built and signed version 0.1.2-rc9, versionCode 13, using the existing production signing certificate. All 596 JVM tests across 104 suites passed with zero failures, errors or skips. This includes five real localhost-socket keep-alive regressions, other-transport ACK isolation, and the opt-in Kotlin/Go TLS fixture. Go `test ./...` and `vet ./...` passed. Release assembly, trusted signer/package/version verification, ZIP alignment and the packaged Tor JNI contract checks passed.

Full release lint passed with 0 errors and 39 warnings. The initial combined Gradle invocation completed tests and assembly, then was cancelled after silent lint analysis; a standalone offline, one-worker `:app:lintRelease` retry succeeded in 6m 35s. No source changes were made between the completed test/build tasks and the lint retry.

The user explicitly chose automated tests only after ADB showed no connected phones. Build 13 was not installed or published. Chat scrolling, camera capture/received-byte quality, activity recreation, installed upgrade behavior, Android/OEM background handling, distant phones and long-duration live Tor connections remain unverified for this candidate. Local socket tests use shortened timers and do not prove those device behaviors.

Artifact: `release-artifacts/fix-batch-build13/torxone-v0.1.2-rc9-build13.apk`. SHA-256: `d3245cb0668a48df005d7c7ee83e94f44e10b6fdd02b4bc35bb80e61709e4d49`. Reports and candidate notes are in the same folder.


## Final phone repair — build 15, 29 October 2026

See `docs/CHAT_PHOTO_SCROLL_REPAIR.md` for the reproduced photo layout failure, repair, 15 passing device interaction tests, 596 passing JVM tests, production upgrade proof and three successful real-chat opens. Only one phone was available; long-duration/two-device Tor maintenance and delivery are still unverified. No publication was performed.
