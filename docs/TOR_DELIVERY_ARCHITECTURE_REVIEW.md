# Tor delivery repair — design review

Current continuation: [RELEASE_REPAIR_RESULTS.md](RELEASE_REPAIR_RESULTS.md). The audit findings and earlier validation below are historical; use the continuation report for the current candidate's repair and verification status.

Latest follow-up results: [TOR_DELIVERY_REPAIR_RESULTS.md](TOR_DELIVERY_REPAIR_RESULTS.md), 2026-10-03 — 472 unit tests passed, debug/instrumentation APKs and unsigned release assembled, lint 52 warnings / 0 errors. The original Phase 5–7 implementation/428-test evidence below records the earlier candidate and is superseded for current validation by that report. Physical Android acceptance remains pending.

Baseline: `main`, `5c66de0022867ec182418f18267e97ce5fe254dc`, inspected 2026-10-01.
Line references below describe this baseline, before the repair. This document was written before implementation.

## Phase 1 — Architecture and ownership

All Android source paths below are relative to `android/app/src/main/java/com/torxone/app/`.

| Step | Actual owner / reference | Contract |
|---|---|---|
| Compose send → ViewModel | `chat/ChatViewModel.kt:427` | Calls `ChatService.sendTextMessage`. |
| Encrypt and allocate sequence | `chat/ChatService.kt:91`, `connection/RelationshipSendCoordinator.kt` | Relationship crypto actor; authenticated envelope; ratchet, message and outbox committed together. |
| Durable queue | `chat/ChatService.kt:148`, `data/entity/Entities.kt:201` | Ciphertext, exact delivery ID, relationship, sequence, attempts, next retry survive restart. |
| Queue scheduler | `agent/TorXAgent.kt:209`, `:332` | Concurrent destination workers, ordered relationship traffic, control priority, retries. |
| Transport selection | `transport/TransportRouter.kt:24` | Tor → Nearby → Wi-Fi Direct → HaLow → Gateway → LoRa → Relay. Same opaque bytes on fallback. FAKE overrides in tests. |
| Tor route | `transport/tor/TorTransport.kt:24` | Established relationship uses Room endpoint cache; bootstrap uses invite queue route. |
| Endpoint authority | `transport/tor/PeerTorEndpointRepository.kt:13`, `:20`, `:26` | Verified pairing writes Room; cache published after commit; startup imports existing legacy records once. |
| Persistent stream / SOCKS | `transport/tor/TorPeerConnectionManager.kt:19`, `:49`, `:80` | One SOCKS stream per key, bounded 32 cached streams; 64 striped locks. |
| Device onion listener | `transport/tor/OnionEndpointManager.kt:33`, `:70`, `:102` | ONE v3 hidden service; IPv4 loopback listener; length framing. Header onion is not authentication. |
| Receive / authenticate | `incoming/IncomingTransportHub.kt`, `incoming/IncomingDispatcher.kt:117`, `:298` | Queue resolution, constant-time HMAC, exact envelope deduplication. |
| Decrypt / commit | `incoming/IncomingDispatcher.kt:379`, `:459`, `:558` | Relationship actor; identity, recipient, sequence validation; Room message + ratchet + dedup commit. |
| Reverse receipt | `incoming/IncomingDispatcher.kt:587`, `:641` | Encrypted durable ACK after receiver commit; control priority. Duplicate accepted envelope regenerates ACK. |
| Sender delivery authority | `incoming/DeliveryReceiptHandler.kt:29`, `:59`, `agent/TorXAgent.kt:169` | Exact delivery ID + logical ID + authenticated connection required. Socket acceptance is not delivery. |

### Pairing, lifecycle, calls and media

* Initiator: `contacts/ContactsViewModel.kt:260` transaction persists relationship/connection/contact/bootstrap and the signed QR onion, `:288` publishes cache. Signed bootstrap includes initiator onion. Responder: `IncomingDispatcher.kt:156` verifies signature; `:188` persists bindings; `:262` commits session/active state; `:283` publishes route; `:288` sends confirmation. Initiator's durable connection activates only on exact authenticated confirmation in `DeliveryReceiptHandler`. However, the in-memory connection defaults to ACTIVE while its persisted row can still be LOCAL_ESTABLISHED. The baseline coordinator did not guard that mismatch before allocating/encrypting messages or call signals. Connection presentation checks session but does not explain incomplete bootstrap clearly.
* Verified rescan `ContactsViewModel.kt:135`/`:157` updates endpoint and wakes retries. It does not immediately invalidate the old relationship stream or reset a breaker (none exists).
* `ChatService.kt:384` deletes LOCAL conversation/history, preserves relationship/connection/session/outbox. `SessionCrypto.kt:224` closes only the in-memory actor; persisted ratchet survives. Reopening/rescanning reuses the relationship. Do not discard allocated pending sequences when hiding a chat. There is no complete forget-peer API/UI in this baseline; no relationship deletion call site to attach destructive cleanup to. This repair provides exact relationship resource invalidation, without inventing a destructive action.
* Queue rotation remains within a relationship. A socket key is relationship ID, not conversation or generation; route/return onion/SOCKS changes are checked on reuse. Network monitor (`transport/tor/NetworkRecoveryMonitor.kt`) closes cached and connecting sockets and wakes retries. Restart restores endpoints before agent start (`TorXOneApplication.kt:788`).
* Calls: `calls/CallService.kt:200` → `sendDurableUnsequenced` → HIGH-priority encrypted outbox; `IncomingDispatcher.kt:589` invokes handler AFTER the crypto actor commit callback, avoiding actor reentry. `calls/CallHandler.kt:80` → CallManager/notification ringing. Media/audio use WebRTC separately; NAT/TURN provisioning is a separate condition for audio, not message delivery proof.
* Media: `media/MediaService.kt:73` uses 16 KiB chunks; FILE_OFFER descriptor and fallback chunk/control envelopes use durable crypto/outbox, never a whole multi-megabyte plaintext envelope. `media/DedicatedMediaFrame.kt` provides authenticated dedicated chunk transport and RTC preference; `RtcMediaPipe.kt` fragments to 16 KiB and waits for receiver acceptance ACK. Chunk bitmaps, AEAD and FILE_COMPLETE remain authoritative. Tor fallback shares relationship streams; removing stripes isolates unrelated text. A same-peer file can still queue behind its own ordered head, intentionally.
* Tor readiness (`TorController.kt:72`, `:87`): service reference, status ON, bootstrap100, SOCKS port and hostname. It lacks actual SOCKS/listener liveness and retains a true bootstrap flag after a failed control query. A hostname is identity state, not descriptor publication proof.

## Phase 2 — Root causes, ranked

These are **confirmed source defects**, not proof of a particular fresh phone message failure. ADB sees no devices at inspection. Historical phone errors include SOCKS unreachable/broken pipe/TTL expiration; they cannot establish which layer fails on this candidate.

| Priority | Evidence / reproduction | Effect / old comparison |
|---|---|---|
| P0 | `TorPeerConnectionManager.kt:37`, `:50`: IDs `Aa` and `BB` have equal Java hash; hang one connector, send the other. | Unrelated relationship waits on same mutex. Violates isolation. Direct per-contact old sockets need not have had this collision; no old checkout/runtime proof available. |
| P1 | `:27-31`, `:88-104`: 120s connect + 120s header + 120s frame; router `:45` waits without deadline. `withContext(IO)` has no cancellation-close handler. | A first Tor candidate can delay fallback up to the sum, and caller cancellation alone does not promptly release blocking IO. Java SOCKS negotiation is inside `Socket.connect`; no separate configured negotiation budget. |
| P1 | `TorXAgent.kt:337`: limit excludes sequenced deliveries. Transport accepted retries preserve count (`:380`). | Permanent route/ACK failure retries indefinitely; no explicit quiet durable recovery state. |
| P1 | `TorXAgent.kt:278-289`: newly accepted sequence N can fall through to N+1; already accepted head follows a different branch that breaks. | First sweep can transmit later sequence before authenticated ACK. Reproduce with two queued ordered items and a transport that accepts but never ACKs. |
| P1 | `TorPeerConnectionManager.kt:57`: only local isClosed/idle/config checks; no ACK feedback. | A remote closed/blackholed stream can accept local writes repeatedly without receiver commit. Reproduce successful write/no ACK, retry; baseline reuses same socket. |
| P1 | `TorTransport.kt:26-29`: cache miss returns null; router excludes candidate synchronously. | Persisted verified Room route cannot repair an empty cache without external refresh. Reproduce Room row + empty repository; established route excluded. Old direct onion lookup had fewer cache states; trusting arbitrary hints would weaken binding. |
| P1 | Initiator persists LOCAL_ESTABLISHED, but the in-memory connection can default ACTIVE; `RelationshipSendCoordinator` lacks a durable readiness/generation guard. | Text/call signaling can allocate crypto state before bootstrap confirmation. Reproduce a live connection with an unconfirmed or superseded Room row. The repair rejects this before encryption and keeps old queued sequences paused until the correct connection is active. No comparable old-app evidence is available. |
| P2 | No breaker. | Every control/message may repeat expensive dead-onion connects. Only that relationship should back off; healthy Tor peers must continue. |
| P2 | `TorController.kt:97`: bootstrap true retained on query failure; no live SOCKS/listener check. | UI can report local readiness after control/liveness loss. Descriptor publication latency remains a runtime possibility, not a confirmed fresh failure. |
| P2 | `ui/connection/ConnectionUxSnapshot.kt` generic pending presentation. | User cannot distinguish ordered head waiting, no route, reconnect, or exhausted retries. |
| P3 | Diagnostics fragmented across legacy tags. | Hard to distinguish route, transport, auth, decrypt, commit and reverse ACK failures without correlated safe events. |

### Old app comparison limits

The attachment describes Nearby-direct → Tor → Nearby-relay and direct `contact.onionAddress` lookup. An earlier external app checkout and transport-attributed logs are not available here; treat that description as supplied context, not independently verified evidence. Nearby-first can explain apparent old speed without demonstrating Tor success. Current Git history already contains this new secure architecture. Preserve Tor-first, authoritative relationship endpoints and ACK semantics; do not restore the old lookup or priority as a workaround.

## Phase 3 — Design comparison

| Criterion | A: exact map of Mutex | B: reference-counted PeerLane registry (selected) | C: actor/channel per relationship |
|---|---|---|---|
| Architecture | CHM key → mutex, separate stream map | Exact key → mutex + generation + owned connecting/cached stream; router owns per-key Tor breaker | Key → bounded mailbox/worker, actor owns socket/route/health |
| Advantages | Small collision fix; no wire change | Cancellation, invalidation, identity and cleanup have one stream owner; active/waiting references prevent duplicate lane creation | Natural write serialization and priorities; clear actor lifecycle |
| Disadvantages | Naive removal can split mutex identity; permanent map grows; state scattered | Must reference-count waiting users and evict only unused lanes | New mailboxes, lifecycle/restart/shutdown/drain and backpressure semantics; cancellation can leave queued stale requests |
| Security | Unchanged if cleanup correct | Unchanged crypto; no route hints for established peers; cancelled streams never published | Unchanged only with verified binding and correct stale request rejection |
| Ordering | Agent must still own sequence | Agent owns durable order; lane only serializes bytes | Two scheduler owners risk conflicting order; actor must not independently advance protocol sequence |
| Complexity | Low initial, medium production cleanup | Medium, bounded ownership/invalidation tests | High, second actor system alongside existing crypto actors |
| Migration | No Room/wire change | No Room/wire change; new string status in existing column | No wire change; mailbox recovery requires careful reconstruction from outbox |
| Latency | Removes stripes only | Removes stripes; bounded Tor attempts; breaker skips known bad peer; ACK timeout independent | Similar IO latency; actor may improve same-peer priority but cannot interrupt an already writing frame |
| Existing pending items | Unchanged IDs/ciphertext | Retain IDs/ciphertext/sequence; excess retries quiet until recovery | Must drain/replay only durable items, deduplicate queued copies |
| Tor first | Compatible, router still needs repair | Compatible; open breaker temporarily skips unhealthy Tor for that peer only | Compatible; still needs router budgets/breaker |

Select B because it makes resource ownership testable without introducing a second durable scheduler. Exact lane identity persists while any owner/waiter exists; idle lanes are bounded with cached streams, and failed lanes are removed when unused. IO never holds the registry guard. Router health is scoped by stable relationship (bootstrap queue otherwise), shared across rotated queues; success writing bytes does not prove receiver delivery.

### Ordered recovery models

1. FAILED_BLOCKING retains N and requires explicit repair; safe but a permanent failure label wrongly implies recovery is impossible. Cancelling N alone is unsafe without a negotiated skip/epoch protocol.
2. New authenticated epoch could recover permanently lost crypto state; it requires a peer protocol, consent, unsent reconciliation and version negotiation. Not suitable for a transport repair; no unilateral ratchet reset.
3. **Selected: bounded live retries → WAITING_FOR_PEER.** Persist N and all later sequences; release sockets/workers. Resume exact N on explicit retry, validated network/Tor recovery, or verified endpoint refresh. Late authenticated ACK remains accepted. N+1 waits until N is removed by that ACK. A genuinely permanently lost peer still needs authenticated re-pairing; no transport can manufacture delivery.

## Phase 4 — Implementation plan and contracts

1. `TorPeerConnectionManager`: exact reference-counted lanes; per-lane generation, pending socket, cached stream; cancellation handler closes that socket immediately; independent scheduled physical close deadlines; idle eviction; exact-key invalidate; global generation invalidate for network/Tor loss. No automatic replay inside transport.
2. Named policy in `DeliveryTimeouts`: **45s combined SOCKS/onion connect**, **10s header**, **15s frame**, **60s complete Tor candidate**; **2s preparation/availability**, **20s fallback candidate**, **180s whole route attempt**, **30s initial receiver ACK** increasing to 5min; **90s stream idle**. Java's SOCKS Socket API combines proxy negotiation and remote connect; explicitly document this, do not claim separately enforceable subphases. 45s permits slow onion construction while allowing fallback within a minute; retries preserve data during longer publication outages. These are candidate policy values requiring device tuning, not a guarantee Tor will connect in 45s.
3. `TransportRouter`: bounded preparation/availability/send, exceptions contained, Tor first; per-relationship breaker after 3 failures, 30s initial open interval growing to 5min; single half-open probe. Cancellation contracts require closeable native IO; Tor implements it. Reset/probe on validated network, Tor ready and verified endpoint changes. Missing ACK invalidates only that peer stream and records unhealthy Tor. Keep transport accepted separate from ACK delivery.
4. `PeerTorEndpointRepository` / `TorTransport`: bounded authoritative Room reload when established cache is missing; never use unauthenticated hint/legacy fallthrough. Serialize repository writes/cache publication to avoid publishing older concurrent refresh; route change callback invalidates exact lane/reset health/wakes that relationship after commit.
5. `TorXAgent` / DAO / status / UI: stop sequenced sweep after N even when socket accepts; increment every actual attempt including lost ACK resend; at 8 live attempts persist WAITING_FOR_PEER and invalidate owned streams. Nonsequenced exhausted items also wait for repair, rather than lose old encrypted ratchet slots. Pending query includes waiting heads; no sockets opened for waiting entries. Restart recovers interrupted attempts, keeps exhausted heads quiet. Explicit recovery resets count for a new bounded round. Filter endpoint recovery by relationship; later queues cannot skip a waiting head. UI shows pairing incomplete/no route/Tor unavailable/connect/ACK wait/retry/head blocked/waiting for peer and retry/repair guidance.
6. `TorController` / listener: actual bound listener and bounded local SOCKS TCP liveness; failed/stale control query must downgrade readiness; control queries on a single bounded executor so a stuck native query cannot block the readiness loop or spawn unlimited jobs. Local readiness is not descriptor publication proof; bounded outbox retries cover publication delay.
7. `DeliveryDiagnostics`: safe structured TORX_DIAG events at outbox/router/stream/receive/auth/decrypt/commit/ACK boundaries. Hash identifiers; whitelist states/reasons; no exception messages/onion/key/payload bytes.
8. Tests: colliding IDs plus many concurrent peers, socket cancellation/deadline, stale stream/ACK timeout, generation invalidation, bounded fallback and breaker isolation/reset/probe, strict ACK-gated order, quiet retry budget/restart/manual resume, authoritative route restore/no hints, Room waiting-head persistence/late exact ACK, media/call shared-path regressions. Run full unit suite, tool tests, assemble debug + Android tests; run physical instrumentation and fresh messages/calls when devices reconnect.

### State and compatibility

`QUEUED → TRANSMITTING → TRANSPORT_ACCEPTED → authenticated ACK → DELIVERED → READ`.
Failure/ACK timeout: `RETRY_WAIT → TRANSMITTING`; budget exhausted: `WAITING_FOR_PEER`.
Recovery event: `WAITING_FOR_PEER → QUEUED` (new bounded round, same ciphertext/ID/sequence).
Keep WAITING_FOR_PEER rows and persisted sequenced FAILED/EXPIRED rows in getPending and exact receipt lookup. Terminal sequenced rows retain their status/ciphertext as ordered blockers: the scheduler cannot send N or skip to N+1, and global or relationship recovery cannot silently requeue them. An exact authenticated late ACK can still remove the row; otherwise explicit delivery-state repair is required. Nonsequenced terminal rows stay excluded. Connection/message information counts and explains the block without offering an automatic retry time. No new Room columns: status is already TEXT, attempt/next-time fields exist; **schema remains 20**. Existing over-limit live sequenced rows enter waiting on the next scan; existing accepted rows keep their ACK authority. Circuit/stream health is process-local and can safely reset after restart; durable retry exhaustion remains in Room.

Historical distinction: application sequencing arrived with schema 10 in commit `8f44014`; that retry engine retained exhausted sequenced rows in RETRY_WAIT and marked only nonsequenced rows FAILED. Later checked revisions preserved that distinction. Pre-sequence migration rows receive a NULL sequence, and the current producer exhausts into WAITING_FOR_PEER. No checked historical producer naturally created a terminal sequenced head, but restored/inconsistent persisted rows must still enforce the no-skipped-N invariant. Focused scheduler/recovery tests cover FAILED and EXPIRED heads with queued successors and an independent peer; a Room reopen fixture covers pending/exact lookup and pending counters.

### Primary references

* [Java Socket close/connect](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/net/Socket.html): local closed state is not remote liveness; close unblocks socket IO.
* [Coroutine cancellation resource handling](https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/suspend-cancellable-coroutine.html): cancellation callbacks close owned resources; IO dispatch alone is not resource cancellation.
* [Tor controller replies and events](https://spec.torproject.org/control-spec/replies.html): bootstrap and descriptor events are different evidence. Hostname creation is not a reachability test.

## Phase 5 — Implemented code

The implementation preserves one device hidden service, existing encrypted envelopes, delivery IDs, ratchet/session state, and Room schema 20.

| Repair | Current source |
|---|---|
| Exact peer lanes, physical cancellation/deadlines, bounded idle cache and generation invalidation | `transport/tor/TorPeerConnectionManager.kt:54`, `:105`, `:183`, `:189` |
| Tor-first bounded router, per-peer breaker, ACK timeout feedback | `transport/TransportRouter.kt:31`, `:39`, `:45`, `:49`; `transport/TorCircuitBreaker.kt`; `transport/DeliveryTimeouts.kt` |
| Room authority on every established route preparation; verified publication invalidates/retries only that peer | `transport/tor/PeerTorEndpointRepository.kt:18`, `:28`; `transport/tor/TorTransport.kt:48`; `TorXOneApplication.kt` |
| ACK-gated ordered head, bounded persistent attempts, quiet waiting and recovery | `agent/TorXAgent.kt:232`, `:345`; `agent/DeliveryModels.kt`; `data/dao/Daos.kt`; `data/dao/FeatureDao.kt` |
| Bootstrap/generation send guards shared by text, group, media and call signaling | `connection/RelationshipSendCoordinator.kt:66`, `:123`; `TorXOneApplication.kt` queue pause gate |
| Live listener/SOCKS checks and bounded single outstanding control query | `transport/tor/TorController.kt:77`, `:90`; `transport/tor/OnionEndpointManager.kt:32` |
| Native HaLow cancellation and Nearby cancellation propagation | `transport/halow/TcpHaLowGatewayLink.kt`; `transport/nearby/NearbyTransport.kt` |
| Safe correlated diagnostics; delivery event only after receipt transaction commit | `transport/DeliveryDiagnostics.kt`; `incoming/IncomingDispatcher.kt:599`, `:603`; `incoming/DeliveryReceiptHandler.kt` |
| User-visible stages and recovery guidance | `ui/connection/ConnectionUxReader.kt`; `ui/connection/MessageInfoPresentation.kt` |

Additional scheduler repair: worker completion wakes the queue so an ACK/enqueue arriving during an active worker does not add a polling delay to every message. Eligibility excludes paused controls before selecting one; a paused ordered head still blocks its later sequences. Exact delivery removal is now required by the OutboxStore interface; a default no-op cannot silently keep ACKed rows outstanding.

Scope limits: no forget-peer workflow exists in this baseline, so no destructive peer deletion was introduced. Established route preparation notices a deleted endpoint row and removes its cache entry. A stuck third-party Tor control query downgrades local readiness and leaves at most one query outstanding; this change does not automatically restart a permanently stuck embedded Tor process. Router deadlines rely on candidate cancellation contracts; actual blocking Tor and HaLow sockets explicitly close on cancellation. No claim is made that an arbitrary future non-cooperative native transport can be forcibly stopped by a coroutine deadline alone. Descriptor publication and mobile network latency still require physical observation.

## Phase 6 — Local validation

**Final local run, 2026-10-02: successful.** The complete Gradle invocation ran `:app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest` and exited 0 in 1m33s. Its 74 XML suites contain **428 tests, 0 failures, 0 errors, 0 skipped**. The Python suite ran **45 tests, all passed**. Normal `git diff --check` exited 0. Room schema remains 20 with no schema-file changes. Compiler deprecation/style warnings remain; this is a debug build, not a release/lint/device certification.

Earlier failures were repaired before this final run. The first build exposed a missing port in a new Android test fixture. A later 425-test run passed the new real SOCKS negotiation cancellation test but failed the full-duplex message-actions test. Investigation found test stores omitting sequence/relationship fields and using a no-op exact ACK removal, plus the production scheduler wakeup delay described above. The fixtures now preserve the real storage contract and await actual completion with a bounded deadline instead of assuming completion after a fixed sleep. A duplicate exact-removal method in one fixture caused an intermediate compilation failure and was removed. The final whole-suite result above supersedes these earlier results.

| Regression area | Final suite / result |
|---|---|
| Real SOCKS negotiation cancel; native close/deadline; equal-hash and 64 additional peers; missing ACK; dead remote stream; lane cache cleanup; network closeAll | `TorPersistentStreamTest`: 18 passed |
| Candidate and aggregate budgets, cancellation of active fallback at the aggregate deadline, hung availability, same-byte fallback, breaker peer isolation/reset/half-open, bounded route preparation | `BoundedDeliveryRoutingTest`: 7 passed |
| N+1 cannot pass unACKed N; durable waiting budget/restart/late ACK/manual resume; paused control eligibility | `OrderedDeliveryRecoveryTest`: 4 passed |
| Missing, unconfirmed and superseded durable connections fail before sequence/encryption/call enqueue | `PairingDeliveryGateTest`: 1 passed |
| Persisted authoritative cache recovery, verified rescan, endpoint change and deletion | `PeerTorEndpointRepositoryTest`: 4 passed |
| Duplex message/edit/reaction/delete regression | `MessageActionsTest`: 5 passed |
| Pending reason and waiting repair presentation | `ConnectionUxTest`: 14 passed |

Build artifacts:

* Debug application: `android/app/build/outputs/apk/debug/app-debug.apk`, package `com.torxone.app`, version `0.1.0` / code `1`. SHA-256 `fbb71e8154b2271a7f5e142c85969e4d7a8a6b007b5cb69abb8d1e1a6a3f295a`.
* Android test APK: `android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`. SHA-256 `814440ed6de41122326a9ea20ba2d80bdff646572ced154393c7c4b02ef77fb9`.
* Full build log: `android/build/tor-delivery-repair-validation.log`; XML results: `android/app/build/test-results/testDebugUnitTest`; HTML report: `android/app/build/reports/tests/testDebugUnitTest/index.html`; machine-readable candidate evidence: `android/build/tor-delivery-validation.json`.

The Python tools test Room schema-20 queries against a file-backed SQLite database reopened after writes, ordered waiting heads, exact late ACK removal, and privacy-safe trace classification. This complements the Android Room reopen fixture; Python SQLite does not substitute for Android Room instrumentation or Android Keystore/process-death testing.

### Trace collection and classification

`android/tools/analyze_delivery_trace.py` accepts sender and receiver log files and prints only hashed IDs and safe event fields:

```powershell
python android/tools/analyze_delivery_trace.py sender.log receiver.log
```

Use `--paired-complete-window` only when both captures cover the same complete attempt window. Otherwise absence of receiver events reports REMOTE_CAPTURE_REQUIRED, rather than claiming packets disappeared. An `ack_received` without the post-commit `message_delivered` event reports VERIFIED_ACK_COMMIT_UNCONFIRMED.

| Case | Required observation | Interpretation / action |
|---|---|---|
| A | `route_lookup present=false` | Verify signed pairing/Room endpoint state. Never use an unauthenticated onion hint. |
| B | Route present, Tor attempt then connect timeout | Bounded connect failed; examine onion reachability/publication/network and fallback event. |
| C | Sender transport accepted; complete paired capture has no receiver frame | Investigate stream/onion reachability. Incomplete capture cannot establish this case. |
| D | Receiver frame plus connection/auth/decrypt rejection | Transport reached receiver; repair authenticated binding/session/protocol state. |
| E | Receiver DB commit and ACK enqueue; no sender committed receipt | Investigate reverse relationship delivery. ACK enqueue alone does not prove reverse delivery. |
| Waiting | `relationship_degraded state=WAITING_FOR_PEER` | Head remains durable without live retries; use verified endpoint/network recovery or explicit retry. |
| Delivered | Sender `message_delivered state=ACK_COMMITTED` | Exact authenticated receipt processing committed; socket acceptance alone is insufficient. |

## Phase 7 — Physical verification pending

User requested **local checks for now** on 2026-10-02. ADB inventory is empty. No APK was installed and no instrumentation, fresh physical messages, or call ringing was verified for this repair. Earlier beta results concern older APKs and are not evidence for this candidate.

| Required scenario | Local coverage | Physical status |
|---|---|---|
| A: bidirectional text over Tor and exact delivery ACK | Crypto/receipt pipeline, strict head, native SOCKS cancellation | Pending paired sender/receiver logs; require TOR acceptance attribution. |
| B: Bob broken while Charlie stays healthy | Equal-hash Aa/BB isolation plus many parallel peer IDs; independent agent destinations | Pending three-peer network test; two phones cannot prove three-peer isolation. |
| C: restore Bob and safely replay same message | Breaker reset, verified route refresh, manual resume, exact ciphertext/delivery ID | Pending network restore and dedup/ACK proof. |
| D: restart both apps without loss | Unit restart recovery; file-backed SQLite reopen; Android Room fixture compiled into test APK | Pending Android instrumentation, migration tests and two-app restart delivery. |
| E: delivered CALL_OFFER rings receiver | Shared durable call signaling, post-commit handler wiring and existing call regressions | Pending physical ringing. WebRTC audio additionally depends on ICE/network conditions. |

The code and local proof do not establish production readiness. Physical checks, OEM sleep/network transitions, descriptor publication timing and cross-network call media remain unverified.

## 2026-10-02 follow-up review — Phases 1–4 before additional edits

The working tree already contained the repair described above when this review started. Its recorded 428-test run is historical evidence for that tree, not validation of the additional changes below. No devices are currently attached. The current request authorizes implementation as well as review.

The same architecture and three-way comparison above still apply. Retain exact reference-counted peer lanes and bounded live retry followed by durable WAITING_FOR_PEER. Neither a second actor scheduler nor a new cryptographic epoch is needed to repair the remaining faults.

| Priority | Confirmed current source / reproduction | Impact | Focused plan |
|---|---|---|---|
| P1 | `IncomingDispatcher.kt:400` rejects a non-expired encrypted durable message older than 24 hours. Queue it while the peer is offline for two days, then retry the same ciphertext. | The authentic ordered head can never recover; N+1 stays blocked. | Durable freshness comes from authenticated ratchet, exact dedup and sequence, with expiry handled by the content policy. Retain positive timestamp and bounded future skew checks; remove the durable age limit. Ephemeral TTL and call-offer TTL remain separate. Add real encrypted delayed-head/ACK/next-sequence and invalid-future regression tests. |
| P1 | `IncomingDispatcher.kt:650` republishes the onion inside any valid retry of a consumed signed bootstrap. Refresh endpoint B, replay original bootstrap A. | A captured valid bootstrap can roll back the relationship's newer route indefinitely. | A consumed bootstrap verifies peer signature/binding and regenerates exact ACK without replacing an existing endpoint or resetting session. For legacy pairing without an endpoint, fill only an absent Room row under the repository's write mutex and publish Room's winner. Test route refresh followed by signed replay and missing-route legacy recovery. |
| P1 | `DeliveryReceiptHandler.handleDeliveryAck` calls agent delivery updates/health/wake before the enclosing receive transaction commits. | A failed commit can expose delivery success and wake N+1 despite rollback. | Split durable receipt mutation from after-commit effects; exact outbox removal/message/group/bootstrap changes remain in the atomic receive transaction. Apply the same rule to READ effects. Test rollback and subsequent committed receipt. |
| P2 | `TorXAgent` charges every accepted-but-unACKed attempt to Tor; accepted fallback type is not retained. | A missing Nearby ACK wrongly opens the peer's Tor breaker and delays the preferred path. | Track accepted transport by exact delivery for process-local health; unknown restart attribution may invalidate stale Tor but must not claim Tor failure. Scope authenticated Nearby reconnect retry to that relationship. |
| P1 | `TorController.kt:96` retains a hung library control-query Future through stop/restart. | Restart can remain permanently unready even with healthy Tor. | Use owned closeable control IO with bounded reads, cancellation and lifecycle generation checks; do not spawn unbounded abandoned query threads. Compare executor cancellation/rotation with owned socket probing before implementation. |
| P1 | `OnionEndpointManager` limits sockets but its per-read timeout allows indefinite trickled handshake/frame bytes. | Anonymous ingress can occupy every device listener slot and affect unrelated relationships. | Add absolute header/frame deadlines that physically close owned sockets, plus tests against trickled bytes. Onion headers never authorize a peer; admission remains pre-authentication resource control. |
| P1 | Dedicated media chunks treat socket acceptance as sent; no receiver-idle reconciliation until restart/manual resume. | Accepted-but-lost chunks leave a transfer ACTIVE forever. | Use the existing authenticated FILE_RESUME bitmap for bounded receiver recovery rounds; keep FILE_COMPLETE authoritative. Atomically enqueue completion with receiver completion state, bound upload failures, and protect replacement job ownership. Wire recovery to verified endpoint/network/Tor events. |

No new Room columns or wire format are planned. Durable rows, exact delivery IDs, ciphertext, sequence and existing session keys are retained. Tests and build results will be recorded afresh after all edits; Android instrumentation and physical scenarios remain separate acceptance gates.
