# Chat scrolling through photo layout changes

## Observed defect

On 29 October 2026, the connected Realme RMX5070 reproduced ordinary chat opens above the newest message in builds 13 and 14. The newest message became visible after explicitly using Scroll to latest. Waiting for a populated item count alone did not fix the device behavior. Those candidates must not be described as having a verified latest-message fix.

`ui/screens/ChatScreen.kt` renders image bubbles with a default 4:3 ratio, then recomputes their height from the asynchronously decoded bitmap/GIF. Media metadata can also arrive after the message rows. Both change layout without changing the last message ID or message count. The previous scroll observer treated the resulting viewport change as a decision to stop following the bottom.

## Repair

The chat now keeps bottom-following active through layout-only changes. Actual touch drags and explicit accessibility scroll/jump actions disable that following while the user reads history; returning to the bottom enables it again. Initial placement waits for populated layout, and explicit message/quote targets retain their navigation. This changes presentation only: it does not alter photos, stored messages, encryption, identity, receipts or database schema.

## Device regression evidence

An isolated debug application (`com.torxone.app.uivalidation`) ran on the connected Realme, with synthetic messages and separate application storage. The final run passed all 15 selected Compose tests, covering delayed portrait-thumbnail decoding, late media metadata, history scrolling, accessibility jumps, quote navigation, reactions, attachment confirmation/cancellation and existing chat controls. Results: `release-artifacts/media-resize-device/run-2.txt`, with package/source hashes in `passed-summary.json`. The first run identified an accessibility-jump regression, which was fixed, and an obsolete reaction-test label, which was updated to the actual Unicode catalogue name and awaited search result.

The production-signed build 15 (0.1.2-rc11) was subsequently installed in place on the same Realme. Its installed APK SHA-256 matched the verified candidate, and app UID 10591 and first-install date were unchanged. The actual photo-heavy chat passed three ordinary opens, including reopening after manually scrolling into history: the newest list-preview text was visible in the chat and the Scroll to latest action was absent, without using that action to position the view. The comparison stores hashes rather than private message bodies.

Production build 15 also passed external camera launch/cancel. During 116.1 seconds in the background, the app PID remained unchanged and its remote-messaging foreground service remained active. This is a short service-liveness check, not delivery or long-duration Doze proof. The earlier covered-lens capture/preview/cancel flow passed on build 13; received attachment quality/byte equality was not measured.

Build 15 passed all 596 JVM tests (no skips/failures/errors), release assembly, full release lint (0 errors, 39 warnings), trusted signing/package/version checks, ZIP alignment and Tor JNI packaging checks. Its combined Gradle invocation succeeded in 15m 15s. Redundant lintVitalAnalyzeRelease was excluded because full lintRelease was executed. Artifact and validation reports are under `release-artifacts/fix-batch-build15`; real-phone observations are under `release-artifacts/phone-build15-2026-10-29`.

Only one phone was connected. This session does not verify two-phone delivery, the negotiated Tor heartbeat between updated devices, long-duration live Tor behavior, or original-vs-received photo bytes. No release was published.
