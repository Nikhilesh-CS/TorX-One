# Shared direct-chat themes

Implementation date: 2026-10-29. Production release remains paused.

## Behaviour

The direct-chat appearance editor uses **Apply for both**. Either participant can change the preset, colours, bubbles and a custom photo wallpaper. Each accepted change produces a centred notice in the chat and uses existing notification preferences when received. Global appearance defaults and group appearance settings remain local.

Both clients must advertise `CHAT_THEME_V1`; the editor explains that both apps need updating/reconnecting when the capability is absent. Applying a default shares a concrete snapshot, including the selected accent, rather than a reference to another device's personal preferences. A wallpaper may appear after the theme notice while its encrypted download completes.

## Delivery and security boundaries

`themes/SharedChatThemeService.kt` commits `CHAT_THEME` envelopes through the existing sequenced relationship send coordinator and durable outbox. Existing transport selection, acknowledgements, ratchet encryption and retries remain responsible for delivery. Apply confirms local queueing, not remote receipt.

`SharedThemeReceiver.kt` runs inside the incoming dispatcher's authenticated ratchet, deduplication and Room transaction. It resolves the local direct conversation from the authenticated relationship, checks the sender and validates the bounded payload. Notification work occurs after commit. The wire payload contains no device-local wallpaper path or asset ID.

Conflict order is the lexicographic tuple `(revision, author identity, event ID)`. Each local edit increments the latest observed revision. This avoids dependence on wall-clock ordering, converges simultaneous edits and rejects stale/replayed updates. This is conversation state shared with an already paired participant, not a public theme endpoint.

## Custom wallpapers

The accepted shared row is also a durable upload/download intent. A bounded worker reconciles these intents after restart. Photos use the existing authenticated media descriptor, encrypted chunk transfer, integrity verification, resume and recovery mechanisms. The optional descriptor purpose trailer is restricted to JPEG images of at most 4 MiB. Legacy descriptors without this extension retain their original encoding.

Wallpaper media is stored as a hidden `CHAT_WALLPAPER_ASSET` message, rather than an ordinary photo bubble. It does not replace the conversation preview with a file transfer. Downloads start only for the current matching theme intent. Received files must belong to private media storage, match the announced SHA-256, decode as a bounded JPEG, and match the conversation and authenticated sender. The imported received JPEG is copied without another compression pass. Initial photo import still uses the existing wallpaper editor's image preparation.

Transient failures use bounded exponential retry from 5 seconds to 5 minutes. Invalid content is marked rejected and shown in the editor; choosing another photo creates a new intent. Event-conditional updates prevent a late old photo from overwriting a newer theme. Active shared wallpaper IDs participate in the existing asset cleanup references.

## Storage and compatibility

Room migration 20 to 21 adds only `shared_chat_theme`; it does not replace existing chat, contact, identity or message tables. Old clients cannot apply shared themes until updated. The current production build 15 does not include this feature. No production database or package is updated by the isolated validation build.

## Validation

See `.tools/shared-theme-validation*.log` for local build history. JVM tests cover deterministic merge/replay policy, validation, media extension compatibility and the encrypted wallpaper transfer pipeline. Android test sources cover actual Room routing/rollback/migration, JPEG integrity and byte preservation, editor callbacks and the in-chat notice. Results must be recorded separately from test source existence. Two physical updated peers, offline recovery across devices, and notification delivery remain unverified until exercised on devices.

Latest JVM run: **603 tests, 0 failures, 0 errors, 0 skipped**. Isolated debug and instrumentation APKs compiled and their package names were verified with aapt. The receipt-recovery map fake now serializes pending reads with its simulated transaction; this prevents its scheduler from observing uncommitted state during a forced rollback. Production delivery code was not weakened. Device execution remains pending; run `.tools/Test-SharedThemes.ps1` in the normal Windows session.

Final automated validation: `testDebugUnitTest` and `lintDebug` completed successfully in 8m 19s. Lint issue counts: {'Warning': 39}. Evidence is saved in `release-artifacts/shared-theme-validation/`. No 23-test device-run output was available at completion; no two-phone delivery claim is made.

Phone run 20261029-201234: both isolated APK installations succeeded; 22/23 tests passed. Room routing, replay, rollback, migration, JPEG hash/byte-copy, theme notice, and prior chat regression checks passed. The shared Apply test stopped before interacting because its Ocean text selector matched both a preset and accent. It now selects the unique Depth preset and still asserts the shared callback and unchanged personal settings; its rerun is pending.

Final phone rerun: **OK (23 tests)** in 38.765 seconds on Realme RMX5070 (e4a7f4c0). The corrected shared Apply test passed along with all selected Room, wallpaper, notice, appearance and chat regression tests. The test-only APK rebuild succeeded. Both isolated packages were removed successfully afterward; production com.torxone.app remains build 15 / 0.1.2-rc11. Evidence: `release-artifacts/shared-theme-device/agent-rerun/instrumentation.txt`. These are single-phone synthetic tests; live two-peer sharing remains unverified and publication is still paused.
