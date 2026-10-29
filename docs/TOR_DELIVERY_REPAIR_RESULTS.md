# TorX One delivery audit and repair results

Further release repairs and fresh-candidate validation are tracked in [RELEASE_REPAIR_RESULTS.md](RELEASE_REPAIR_RESULTS.md). The 472-test results and APK hashes below describe the earlier candidate; new receipt/group-media/quota/recovery/logging changes supersede those source and artifact bytes.

Reviewed checkout: `C:\Projects\torX One`, HEAD `5c66de0022867ec182418f18267e97ce5fe254dc`. Follow-up date: **2026-10-03**. This checkout already had substantial uncommitted repairs when the follow-up started; existing work was preserved. The original pre-edit architecture, ranked baseline defects, three-way design comparison, and implementation plan are in [TOR_DELIVERY_ARCHITECTURE_REVIEW.md](TOR_DELIVERY_ARCHITECTURE_REVIEW.md). Its recorded 428-test run is historical, and must not be used as proof for this candidate.

The pasted request authorizes a phased investigation and repair of Tor delivery, pairing, receipt authority, calls and media. This report covers that runtime chain and its recovery boundaries. It does not claim visual inspection of every unrelated screen, a complete cryptographic audit, or physical-device launch certification. Source defects and local reproductions are separated from device observations. No attached devices were available during this review.

## Phase 1 — Current wiring and ownership

All source references below are relative to `android/app/src/main/java/com/torxone/app/`; line numbers describe the follow-up candidate.

| Boundary | Actual source | Current contract |
|---|---|---|
| Chat UI → durable send | `chat/ChatViewModel.kt:427`, `chat/ChatService.kt:91`, `:121` | UI calls ChatService; it allocates one application sequence through the relationship coordinator. |
| Session actor → Room | `connection/RelationshipSendCoordinator.kt:56`, `:88`; `crypto/SessionCrypto.kt:315` | Encryption, updated ratchet, message and ciphertext outbox row commit together. Durable connection/session/generation guards run before allocating or encrypting. |
| Pairing → initial session/bootstrap | `contacts/ContactsViewModel.kt:264`; `crypto/SessionCrypto.kt:281` | Initial session, relationship/contact/conversation/connection, consumed invite, signed endpoint and bootstrap outbox commit together. Cache/register/wake happen afterward. Failed initial commits publish no session; the API regression retries identical inputs, while a new UI retry generates a fresh bootstrap. Existing advanced sessions cannot be overwritten. |
| Room → scheduler | `data/dao/Daos.kt`, `agent/TorXAgent.kt` | Pending rows include waiting heads and persisted terminal sequenced blockers. Exact delivery lookup is an indexed Room query. The scheduler preserves N until its authenticated ACK removes it. Controls can run independently within that relationship when protocol permits. |
| Scheduler → router | `agent/TorXAgent.kt:396`; `transport/TransportRouter.kt:47`, `:54` | Tor is first, then permitted registered fallback transports. Router/candidate/preparation/availability deadlines contain failures. Exact ciphertext and delivery ID survive retries. |
| Router → authenticated endpoint | `transport/tor/TorTransport.kt:48`, `:56`; `transport/tor/PeerTorEndpointRepository.kt:18`, `:45`, `:63` | An established relationship refreshes its authoritative Room endpoint; no normal-message onion hint substitutes for it. Startup restores endpoints before agent start. |
| Endpoint → SOCKS/peer onion | `transport/tor/TorPeerConnectionManager.kt:55`, `:114` | Exact reference-counted relationship lanes own mutex, generation, connecting socket and cached stream. Blocking operations have cancellation-close and independently scheduled close deadlines. |
| Device onion → receive hub | `transport/tor/OnionEndpointManager.kt:39`, `:57`, `:83`; `incoming/IncomingTransportHub.kt` | One device hidden service. Generation-owned listener admission, bounded absolute handshake/frame time, length limits. The header onion is untrusted framing metadata, ignored for routing and authentication. |
| Receive → authentication/decryption | `incoming/IncomingDispatcher.kt:318`, `:402`, `:419`, `:451` | Queue HMAC, authenticated peer/recipient binding, ratchet, dedup and sequence validation precede message/ratchet/dedup commit. Durable age alone no longer rejects an offline head; ephemeral TTL/content expiry/call TTL remain separate. |
| Receiver commit → reverse ACK | `incoming/IncomingDispatcher.kt:613`, `:630`, `:665` | Receiver enqueues encrypted ACK after successful receive commit. A duplicate already-committed delivery regenerates ACK without applying content twice. |
| Exact ACK → sender DELIVERED | `incoming/DeliveryReceiptHandler.kt:40`, `:89`; `incoming/IncomingDispatcher.kt:621`; `agent/TorXAgent.kt:205` | Exact delivery + logical ID + authenticated connection are required. Durable removal/message/bootstrap effects commit before agent delivery events, health reset and scheduler wake. Live-attempt acceptance/retry cannot follow its committed ACK event. A late direct ACK preserves READ already persisted at receipt processing; broader READ event ordering is a remaining issue below. |
| Calls | `calls/CallService.kt:200`, `:224`; `calls/CallHandler.kt:82`; `incoming/IncomingDispatcher.kt:626` | Call signaling uses the repaired encrypted durable control path; handler invocation happens after actor commit. WebRTC audio/video is a separate network path. Signaling tests do not prove ringing or audio on phones. |
| Media | `media/MediaService.kt:842`, `:1292`, `:1368`, `:1527`; `media/DedicatedMediaFrame.kt:53`; `media/FileRtcClient.kt:122` | Encrypted descriptor/control, authenticated chunks and receiver completion remain distinct. Missing chunks use existing authenticated FILE_RESUME bitmap. Optional device RTC busy state returns immediately to encrypted fallback rather than blocking another peer. |
| Recovery lifecycle | `TorXOneApplication.kt:599`, `:802`, `:814`, `:821`, `:827` | Verified endpoint update invalidates/retries that relationship. Validated network recovery closes stale resources; Tor non-Ready closes streams, and the next Ready resets health and starts a bounded recovery round, including media. |

Deletion audit: deleting chat history preserves relationship/session and allocated pending ciphertext. There is no complete forget-peer/re-pair epoch workflow in this checkout. It would be unsafe to invent deletion of N or unilateral session reset as a transport repair. Existing damaged pairing state without the original ephemeral key/session cannot be reconstructed from a public QR alone; atomic pairing prevents the same crash window in new pairings.

## Phase 2 — Findings grouped by severity

“Confirmed” means current source plus a local deterministic reproduction or direct ownership trace. It does not establish that a particular earlier phone failure had this cause. Old-app behavioral comparison is limited: no separately running old build with transport-attributed paired logs is available. A simpler direct contact→onion lookup has fewer cache boundaries, and Nearby-first can look faster without proving Tor success.

### Critical — functionality, isolation or authenticated state

| File/location | What was wrong and reproduction | Impact | Fix / status |
|---|---|---|---|
| `TorPeerConnectionManager`, baseline striped mutex/120s operations; `TransportRouter`, unbounded candidate | Equal-hash IDs Aa/BB shared a mutex; hang A and B waited. Native socket IO could outlive coroutine cancellation. | A dead peer delayed an unrelated peer and delayed fallback. **Confirmed baseline**, already repaired in the dirty tree. | Exact reference-counted lane ownership; physical close on cancellation/deadline; named layered budgets and router deadline. Local socket/isolation regressions retained. |
| `TorXAgent`, baseline sequence sweep/retry rules | First acceptance of N could fall through to N+1; sequenced attempts escaped the retry ceiling. | Violated ACK-gated order or consumed resources indefinitely on a dead route. **Confirmed baseline**, already repaired. | Stop after ordered head; persist bounded attempt count; enter WAITING_FOR_PEER after eight live attempts, retain data and release worker/socket. |
| `IncomingDispatcher.kt:419` | Authentic, non-expired durable ciphertext older than 24h was rejected forever. Queue a head for seven days, then reconnect. | Transport repair could never recover N; N+1 stayed blocked. **Confirmed follow-up**. | Durable replay authority remains ratchet/dedup/sequence; reject nonpositive or excessively future timestamp, retain separate content/ephemeral/call expiry. Real encrypted delayed-head, duplicate, ACK and next-sequence tests. |
| `IncomingDispatcher.kt:637`; `PeerTorEndpointRepository.kt:32` | Replay of a consumed valid signed bootstrap could reinstall its old onion after a newer verified route was persisted. | Captured authentic old bootstrap could repeatedly roll back route recovery. **Confirmed follow-up**. | Retry verifies signature/relationship and regenerates ACK; fill only an absent legacy endpoint under the repository write lock. Existing Room endpoint wins; never reset session. |
| `DeliveryReceiptHandler.kt:40`, `:89`; `IncomingDispatcher.kt:621`; `TorXAgent.kt:205` | Delivery/READ events, health reset and wake could occur before enclosing receipt commit, or an in-flight send could emit stale acceptance after committed ACK. | UI could report success after rollback, or regress success to pending and release later work at the wrong boundary. **Confirmed follow-up**. | Split durable receipt mutations and after-commit effects; per-active-delivery acknowledgment token serializes live-attempt and committed ACK events without holding a lock during network IO. Commit-failure/retry, synchronous ACK and existing READ plus late ACK tests. |
| `contacts/ContactsViewModel.kt:264`; `SessionCrypto.kt:281` | Pairing metadata/bootstrap and initial initiator ratchet were separate commits. Crash left consumed invite/queued bootstrap without recoverable session key state. | Restart could leave a permanently unusable conversation; rescan cannot derive the lost private ephemeral key. **Confirmed follow-up**. | One initial actor command and Room transaction, postcommit publication, reject replacement of advanced sessions. Unit rollback tests and real Room rollback/reopen instrumentation fixture. |
| `TorController.kt:108`; `TorControlReadinessProbe`; `TorReadinessGate` | A hung library Future survived stop/restart; stale successful samples could publish Ready after OFF/error. | Local Tor could stay permanently unready or falsely ready; retries operated against lost lifecycle ownership. **Confirmed follow-up**. | Owned short-lived app-private control socket, absolute close deadline, cancellation close; generation-gated atomic publication; lifecycle loss forbids new probes until a fresh allowed generation. |
| `OnionEndpointManager.kt:57`, `:137`; `TorIoDeadline`; `TorListenerAdmission` | Per-read timeout accepted endless trickled bytes; accepted socket could register after stop's client snapshot. | Unauthenticated ingress occupied listener resources indefinitely; stopped listener leaked raced clients. **Confirmed follow-up**. | Absolute header/first-frame/partial-frame deadlines, completed-stream idle budget; atomic generation-owned admission closes before transferring sockets for shutdown. Real TCP trickle/cancel/stop-race tests. |
| `MediaService.kt:1293`, `:1368` | Legacy receive finalization deleted ciphertext before outer ratchet/receive commit; crash could roll back the chunk bitmap after deleting data needed to resume. Separately, completion enqueue failure could leave valid local plaintext without a durable FILE_COMPLETE signal. | A valid accepted transfer could become unrecoverable or never complete at sender. **Confirmed source ownership faults**, not a physical crash-kill reproduction. | Keep receiver ciphertext until successful completion outbox+ratchet+transfer commit; mark transfer COMPLETED inside that transaction; restart recovery reconciles local file/bitmap and requeues completion. The regression proves enqueue-failure retention and deletion after success; actual Room crash-kill remains pending. |

### Major — recovery, UX and bug-prone ownership

| File/location | What was wrong / why it matters | Suggested fix / status |
|---|---|---|
| `TorTransport.kt:48`; `PeerTorEndpointRepository.kt:45`, `:63` | Empty/stale cache could exclude Tor despite a valid persisted signed route. **Confirmed baseline**, repaired. | Reload authoritative Room before established send; serialize persistence/cache publication; verified route change invalidates exact lane and wakes that relationship. |
| `TorXAgent`; `TransportRouter.kt:39`; `NearbyTransport` | Missing ACK after fallback acceptance was counted as a Tor failure; reconnect woke every peer instead of just the authenticated relationship. | Exact delivery→accepted transport attribution; unknown restart attribution does not invent a Tor failure; authenticated Nearby reconnect is relationship scoped. Regressions added. |
| `data/dao/Daos.kt`; `TorXAgent`; `ConnectionUxReader` | Pending query hid persisted FAILED/EXPIRED sequenced N, letting queued N+1 appear to be the head. Current/historical production retry producers did not normally create these terminal sequenced rows, so this is a **confirmed robustness gap for inconsistent/restored data**, not evidence of a naturally occurring retry-limit failure. | Include terminal sequenced blockers in pending/exact lookup; scheduler and automatic recovery leave them blocked; exact authenticated late ACK can remove the row. UI explicitly says route retry cannot bypass the sequence. Both terminal states tested with an independent healthy peer. |
| `MediaService.kt:1527` | Socket acceptance of a lost chunk could leave ACTIVE transfer without reconciliation until restart/manual resume. | Bounded receiver idle rounds send existing authenticated FILE_RESUME bitmap. Retry only missing chunks; after three rounds/failures persist quiet queued state. Verified route/network/Tor or explicit resume restarts recovery. |
| `MediaService.kt:842` | Concurrent resume/recovery could publish two upload workers under one map key; old worker cleanup could remove its replacement. | Atomic compute cancels/replaces/publishes lazy worker; exact Job removal; bounded chunk failures release the worker. |
| `FileRtcClient.kt:122`; `FileRtcSendGate`; `DedicatedMediaFrame.kt:53`; `FileRtcConnectionDeadline.kt:20` | Global RTC mutex waited through setup/chunk ACK before unrelated peer could reach Tor fallback; PREPARING/CONNECTING could retain failed resources. | Busy optional RTC returns immediately; whole optional attempt bounded to 40s; DATA setup watchdog and terminal cleanup; original encrypted frame/destination pass unchanged to Tor fallback. |
| `ConnectionUxReader.kt:114`; `MessageInfoPresentation` | Generic pending clock hid pairing incomplete, no route, waiting ACK and retry exhaustion. | Explicit bounded connect/ACK/retry/waiting/blocked reason and repair guidance; message info exposes safe retry only where appropriate. UI presentation tests are local; responsive layout/accessibility on phones remains unverified. |
| **Remaining:** `TorListenerAdmission.kt:7`; `TorPeerConnectionManager.kt:27`, `:177` | Shared inbound cap is 32 sockets, without an authenticated per-peer quota. Cached idle cap is 32, but active outbound lane/socket count is not globally capped. Repeated ingress or a very large peer set can still exhaust device resources and disturb unrelated peers. | Add bounded global nonblocking admission plus authenticated per-peer quotas after binding; reject/defer excess work without retaining a global IO lock. Keep fair independent scheduling. This broader resource-admission change is not implemented; do not claim adversarial global isolation. |
| **Remaining:** `OnionEndpointManager.kt:50`; `TorController.kt:94` | Accept-loop failure downgrades local readiness but there is no automatic listener rebind / embedded Tor restart policy. | Add a bounded listener/service supervisor preserving onion identity, with backoff and generation invalidation; prove restart on Android. No hostname-only readiness workaround. |
| **Remaining:** `ContactsViewModel` verified QR refresh; signed endpoint payload | A valid old QR manually scanned by the user has no signed monotonic endpoint revision to compare with the current route. Automatic bootstrap rollback is fixed, but manual old-QR rollback is still possible. | Version the signed endpoint update with authenticated monotonic revision or explicit user-confirmed change policy; requires compatibility design. Never trust onion data from normal unauthenticated messages. |
| **Remaining:** `MediaService.kt:498`, `:1680`, `:1682`, `:1697`, `:1709` | Group recipient transfer IDs are `mediaId:relationshipId`, but generic pause/resume uses mediaId as the transfer ID and singular lookup chooses one recipient. A group pause can leave recipient workers and rows active. | Query all transfers for the group media item; pause/resume each exact recipient transfer and worker, keeping per-recipient bitmaps/recovery separate. Add multi-recipient pause/resume/cancel regressions. This pre-existing group-control issue is not repaired in the direct Tor delivery work. |
| **Remaining:** `TorXAgent.kt:220`, `:237`; `data/dao/GroupDaos.kt:122` | READ publication does not share the live-attempt/ACK event gate. A newer READ event can precede delayed postcommit ACK publication. Group recipient `markDelivered` also unconditionally assigns DELIVERED even when READ was already stored. Direct persisted READ protection is narrower than global observable/group receipt monotonicity. | Serialize receipt publication per logical message or derive visible events from committed monotonic database state; make group delivered update preserve READ. Add concurrent postcommit READ/ACK and late group ACK regressions. This is a source-derived remaining risk; the concurrent event interleaving has not been reproduced on phones. |
| **Remaining:** `MediaService.kt:474`, `:937`, `:1335`, `:1795`; `TorController.kt:68` | Legacy logs outside TORX_DIAG still include raw identity, filenames, service error strings or exception details. New structured diagnostics are safe, but that does not make all production logging private. | Apply the same allowlisted reason/hash policy to legacy production logs and strip unnecessary debug logging in release; audit retained device captures. No evidence of an actual secret leak is claimed here. |

### Minor — consistency and diagnosability

| File/location | Specific problem / impact | Fix / suggested follow-up |
|---|---|---|
| `DeliveryDiagnostics.kt`; `TransportDestination`; `analyze_delivery_trace.py` | Transport-stage events lacked delivery/conversation/sequence correlation; analyzer merged relationship-level unscoped activity into every delivery, creating false causal traces. | Optional diagnostic-only destination context plus hashed IDs and allowlisted event/state fields. Analyzer leaves unscoped events unassigned. Privacy and attribution tests added. |
| Original design report validation section | Historical 428-pass result could be mistaken for the current candidate after additional edits. | This report records fresh command exits/counts and supersedes historical evidence for this follow-up. |
| `transport/TransportRouter.kt:3` | Unused `android.util.Log` import adds noise in the rewritten router. | Remove the unused import during cleanup; no functional impact. |
| `res/values/colors.xml:3`; `res/values/strings.xml:2`; `res/drawable/ic_github_brand.xml`; `res/drawable/ic_qr_brand.xml` | Fresh lint flags these four resources as unused; source search finds no runtime consumers for the named resources. Declared brand tokens/icons are disconnected from the active UI. | Remove abandoned resources or deliberately wire them into the theme/icon/label consumers; avoid parallel unused branding definitions. |
| `ui/screens/ChatScreen.kt:86`, `:193`, `:379`; `ContactInfoScreen.kt:46`; `ConversationListScreen.kt:43`, `:94` | Six composables place Modifier after other optional parameters, making their call contracts inconsistent. | Make Modifier the first optional parameter and update callers together; no runtime failure is established. |
| `ui/components/AvatarEditor.kt:52` | Both EXIF uses reference platform `android.media.ExifInterface`; lint recommends the AndroidX implementation. | Consolidate on the app's supported AndroidX EXIF parser and verify orientation/crop with representative images. No image failure was reproduced here. |
| Compiler/API deprecations | LocalBroadcastManager, older Compose tab/clipboard APIs, unnecessary assertions and test override parameter-name warnings remain. | Prioritize cleanup separately; passing lint has 52 warnings and does not prove UX/accessibility or dependency security. |

## Phase 3 — Alternatives considered

| Design | Ordering/security | Cleanup/migration | Complexity/latency/pending data | Decision |
|---|---|---|---|---|
| Exact `ConcurrentHashMap<String, Mutex>` | Removes collisions; agent still owns order/ACK; crypto unchanged. | Naive remove splits mutex identity while waiters retain old lock; permanent map grows. No Room/wire migration. | Simple first patch, scattered route/socket/health ownership; pending data retained but timeout/dead-stream bugs remain. | Insufficient alone. |
| Reference-counted `PeerLane` registry | Exact relationship mutex/generation/socket; agent owns durable ordering; Room owns signed route; router owns per-peer breaker. | References include waiters; remove only unused lane, close invalidated sockets. Existing string state column; no Room/wire migration. | Moderate complexity; bounded Tor and immediate optional RTC fallback; same ciphertext/ID/sequence preserved. | **Selected**: coherent ownership without another scheduler. |
| Actor/channel per relationship | Natural serialized writes, but must not become a second protocol sequence scheduler beside crypto actor and outbox. | Mailbox cancellation/shutdown/drain/restart reconstruction required; preserve only durable pending entries. | Larger refactor; cannot avoid Tor latency or skip N; adds queue/backpressure states. | Deferred. |

Ordered recovery alternatives: FAILED_BLOCKING is safe but needs an explicit protocol repair workflow; a new authenticated session epoch requires peer negotiation and pending-message reconciliation. The selected model is **bounded live retries → durable WAITING_FOR_PEER**. Network/Tor/verified-route/manual recovery starts a new bounded round for exact N; ACK alone removes it. No silent sequence skip, false delivery, unilateral ratchet reset or new per-conversation hidden service.

Tor readiness alternatives: interrupting or rotating executor Futures cannot reliably terminate hung native library IO and risks abandoned workers. The selected adapter owns a closeable local control socket with a two-second absolute deadline. The actual resolved `tor-android:0.4.9.13` AAR was inspected: SHA-256 `6a1fd13e9961e5398fe73e4dc507a859431ed7998f229b121d43dcc56b311b0a`; bytecode confirms app-private `TorService/data/ControlSocket`, owner-only data directory, empty-byte authentication and existing `CookieAuthentication 0`. The adapter preserves that pinned dependency contract. It does not expose a remote control endpoint.

Media recovery alternatives: treating socket acceptance as completion is invalid; a new per-chunk ACK protocol would need wire/version support; full-file replay wastes bandwidth. The selected existing authenticated FILE_RESUME bitmap gives selective missing-chunk replay without changing the wire protocol. FILE_COMPLETE remains receiver authority for the entire verified file.

## Phases 4–5 — Contracts and implementation

Phases 1–4 preceded the follow-up edits in the original design document. The changes above implement that plan plus concrete final-review ownership repairs. No schema files, crypto primitives, envelope formats or hidden-service multiplicity changed. Room remains schema **20** (`data/TorXDatabase.kt:48`); statuses already use TEXT. The new initial-session API is implemented by the real actor and its test stores, not a default no-op.

State machine: `QUEUED → TRANSMITTING → TRANSPORT_ACCEPTED → authenticated committed ACK → DELIVERED → READ`. Failure/ACK timeout becomes `RETRY_WAIT`; eight actual attempts becomes `WAITING_FOR_PEER`. Recovery resets the live attempt budget while retaining ciphertext, delivery ID and sequence. Existing terminal sequenced rows remain visible blockers and are not automatically resurrected. Restart recovers interrupted live attempts; a fresh validated network/Tor-ready event can resume waiting rows, so waiting is not promised to stay quiet through every restart event.

| Budget | Value / meaning |
|---|---|
| SOCKS + onion connect | 45s combined; Java SOCKS Socket exposes one connect operation, not independently enforceable phases. |
| Header / outbound frame | 10s / 15s; independent physical socket close deadlines. |
| Tor candidate / complete router | 60s / 180s. |
| Route preparation / availability / each fallback | 2s / 2s / 20s. |
| Initial receiver ACK | 30s, bounded backoff up to 5min; separate from transport acceptance. |
| Persistent completed-stream idle | 90s. |
| Incoming first/partial frame | Absolute 15s, after absolute 10s header. |
| Optional file RTC | 40s complete optional attempt (existing 8s readiness + 30s chunk ACK + allowance); busy lane returns immediately. |
| Breaker | Three failures; open initially 30s, bounded exponential to 5min, one half-open probe. |

These are explicit candidate policies, not measured production latency guarantees. A slow real onion can exceed one live attempt while durable retry preserves data. Dead socket/missing-ACK/route change/network/Tor generation invalidates the relevant resources. Fallback always receives the same opaque bytes.

## Phase 6 — Fresh local validation

**Final coordinated run exited 0 — BUILD SUCCESSFUL in 18m59s**, on 2026-10-03:

```powershell
cd 'C:\Projects\torX One\android'
.\gradlew.bat --no-daemon :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease :app:lintDebug
```

The fresh settled-source unit report contains **83 suites, 472 tests, zero failures, errors or skipped tests**. Debug app, debug instrumentation APK and minified **unsigned** release APK assembly succeeded. Fresh debug lint completed with **52 warnings, zero errors**. Release assembly also ran the release vital-lint tasks; this is not a separately executed full release lint/test suite. The release APK is build evidence, not a signed or approved publishable candidate.

The fresh Python tools run exited 0: **46 tests passed** in 2.422s, including production schema/query reopen checks for waiting and terminal ordered heads. Final `git diff --check` exited 0; no Room schema-file diff. The long final lint run was sampled using JVM thread/heap diagnostics: active Kotlin FIR/UAST lint analysis, not an observed deadlock; it eventually completed normally. No check was disabled or suppressed to obtain the result.

Earlier evidence: the whole follow-up run compiled both debug APKs and ran 458 tests with four failures caused by incorrect test envelope field order / invalid-timestamp fixture construction. Corrected focused receipt/bootstrap/E2E tests passed. The failed whole run is superseded by the fresh **472-pass complete run**, which includes the late media/terminal/lifecycle edits. Supplemental helper runs alone are not the acceptance evidence.

| Regression coverage | Fresh full-suite result |
|---|---|
| Real stalled SOCKS cancellation, equal-hash Aa/BB and many-peer isolation, physical socket deadline, dead remote stream, missing ACK and generation close | `TorPersistentStreamTest`: 18 passed |
| Hanging candidate/availability/preparation/aggregate deadline, exact opaque fallback bytes, breaker peer isolation/reset/half-open | `BoundedDeliveryRoutingTest`: 8 passed |
| ACK-gated N, quiet retry budget/restart, exact resend/late ACK, accepted-vs-ACK races, fallback attribution, FAILED/EXPIRED blockers and independent peer | `OrderedDeliveryRecoveryTest`: 12 passed |
| Real encrypted delayed head, dedup/ACK/next sequence, invalid future/zero timestamp, consumed bootstrap replay and authenticated route | `EndToEndPipelineTest`: 15 passed |
| Postcommit receipt publication, transaction failure/retry, existing direct READ plus late ACK | `ReceiptCommitRecoveryTest`: 3 passed |
| Exact colliding bootstrap queue lanes/cancellation cleanup | `BootstrapDispatchIsolationTest`: 1 passed |
| Authoritative endpoint restore/refresh, absent legacy fill, replay cannot replace Room winner | `PeerTorEndpointRepositoryTest`: 5 passed |
| Initial-session rollback, retry identical API input, advanced-session reset refusal and separate peer progress | `AtomicSessionInitializationTest`: 3 passed; `PairingDeliveryGateTest`: 1 passed |
| Owned control query close/cancel/malformed/recovery; trickled headers/frames/idle; lifecycle stale publication and stop/accept ownership | `TorControlReadinessProbeTest`: 4, `TorIoDeadlineTest`: 3, `TorReadinessGateTest`: 3, `TorListenerAdmissionTest`: 2 passed |
| Missing accepted chunk reconciliation, finite failure/recovery, completion enqueue failure and ciphertext retention/cleanup | `MediaTransferTest`: 18 passed |
| Busy RTC A does not delay peer B fallback; optional deadline, cancellation, unchanged encrypted frame; stalled local/remote setup cleanup | `HybridMediaTransportTest`: 6, `FileRtcConnectionDeadlineTest`: 3 passed |
| Pending/terminal-block presentation, hashed safe events, scoped authenticated Nearby recovery | `ConnectionUxTest`: 15, `DeliveryDiagnosticsTest`: 2, `NearbyTransportTest`: 7 passed |

Android instrumentation sources include real Room atomic-pairing rollback/reopen, terminal-head reopen/exact-query/counters, and schema 15→20 migration fixtures. They compiled into the candidate test APK; no Android execution occurred. Python SQLite tests do not substitute for Room/Keystore/process death on Android. Local TCP tests do not substitute for Android LocalSocket or Tor-circuit behavior.

Artifact evidence:

| Artifact | SHA-256 |
|---|---|
| `android/app/build/outputs/apk/debug/app-debug.apk` | `83f2b208f2f7da591e9ff1bee65b1b828306ac7c887782eb93ffb14c67558d9d` |
| `android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` | `e79ea57dec055a07b53eb16cca9bbe21084d042621707df755a525840e9ef2ad` |
| `android/app/build/outputs/apk/release/app-release-unsigned.apk` | `b99d7ec1bbcaf4bd5749f76121d3adb8395b083ef90d0123beb059445648fa8c` |

Full log: `android/build/tor-delivery-followup-complete.log`. Unit XML: `android/app/build/test-results/testDebugUnitTest`; HTML: `android/app/build/reports/tests/testDebugUnitTest/index.html`. Fresh lint: `android/app/build/reports/lint-results-debug.html` and `.xml`. Python log: `android/build/tor-delivery-followup-tools-final.log`. Machine-readable evidence: `android/build/tor-delivery-followup-validation.json`.

Lint groups: 12 UseKtx; 11 GradleDependency; 6 ModifierParameter; 6 ObsoleteSdkInt; 4 NewerVersionAvailable; 4 UnusedResources; 2 ExifInterface; 2 UnusedAttribute; one each AndroidGradlePluginVersion, InlinedApi, OldTargetApi, UseRequiresApi and VectorRaster. These are tool findings, not a verified dependency vulnerability scan. For example, `CallScreen.kt:133` InlinedApi is guarded indirectly by `fullScreenAllowed` at line71, so the warning alone does not establish an API<34 crash. The SDK also reports a duplicate platform-tools directory; build/ADB execution still succeeded.

## Phase 7 — Device proof and acceptance gates

No physical devices were attached. No candidate APK installation, Android instrumentation execution, Room migration execution on Android, Tor descriptor publication measurement, fresh two-device bidirectional text, call ringing, WebRTC audio or OEM sleep recovery is claimed. Compiling instrumentation proves source compatibility, not execution.

| Required scenario | Concrete proof needed |
|---|---|
| Installation/startup | Install this exact candidate APK, verify package/hash and crash-free cold-start initialization before transport tests. |
| A: fresh Tor text | Paired sender/receiver traces: TOR transport acceptance, receiver auth/decrypt/DB commit/ACK enqueue, exact sender ACK_COMMITTED. Test both directions; no duplicate visible message. |
| B: Bob unavailable, Charlie healthy | Three identities/devices (or equivalent independently attributed endpoints). Bob connect/ACK failures and waiting must overlap successful Charlie commit/ACK. Two phones alone do not demonstrate this scenario. |
| C: restore Bob | Same delivery ID/ciphertext resumes N; receiver dedup handles accepted-but-lost ACK; N+1 sends only after committed N ACK. |
| D: restart both apps | Pending/accepted/waiting ciphertext survives; Room migration/reopen instrumentation passes; fresh bidirectional text follows restart. |
| E: calls and media | Delivered CALL_OFFER rings once; separately verify answer/audio. Drop a media chunk and completion signal, recover bitmap/completion safely while another relationship can send. |
| Tor lifecycle | Android LocalSocket close during stalled query; listener stop/accept race; network switch/sleep/Tor process restart; readiness never comes solely from a cached hostname. |

Capture paired `TORX_DIAG` logs over the same full attempt window and use `android/tools/analyze_delivery_trace.py`. Without complete paired captures, missing receiver events mean missing evidence, not proof that packets disappeared. Hashed IDs are correlation identifiers, not peer authorization.

| Success criterion | Current assessment |
|---|---|
| 1 Tor first | Implemented; router tests; physical transport attribution pending. |
| 2 Dead peer cannot block another | Local outbound collision/dead-peer tests; shared resource quotas remain a limit; three-peer device test pending. |
| 3 Hard Tor attempt bound | Implemented physical close deadlines; real local socket tests; Android/Tor proof pending. |
| 4 Relationship synchronization | Exact outbound/bootstrap lanes and scoped reconnect/recovery; local tests. |
| 5 Half-dead stream recovery | Missing-ACK/write/generation/idle invalidation; local tests; mobile sleep/network test pending. |
| 6 Safe endpoint repair | Room authority, verified refresh and bootstrap replay guard; old manually rescanned QR has no revision. |
| 7 Acceptance differs from delivery | Explicit durable states and tests. |
| 8 Receiver ACK authoritative | Exact binding and postcommit authority; rollback/race tests. |
| 9 Failed N releases live resources | WAITING_FOR_PEER retains N; finite retries/workers; local tests. |
| 10 Explicit safe ordered recovery | Same N resumes on authenticated/validated/manual recovery; terminal rows cannot be bypassed. No new epoch protocol. |
| 11 Restart durability | Local restart/reopen fixtures; Android Room/Keystore/process death not executed. |
| 12 Repaired call signaling | Wiring traced; local regressions; physical ringing/audio pending. |
| 13 Media isolation | RTC busy fallback, finite workers/reconciliation and tests; global resource quotas/live proof pending. |
| 14 Layer diagnostics | Hashed correlated allowlisted events and analyzer tests; paired live trace pending; legacy logging debt remains. |
| 15 Crypto/privacy retained | No primitive/key/session reset/wire weakening; replay authority tested; comprehensive crypto and production-log audit not claimed. |

**Launch assessment: not release-ready.** Local implementation can be evaluated independently of the missing physical gates. All fifteen acceptance criteria have not been demonstrated on Android devices, and remaining resource-admission/logging/repair-workflow gaps need explicit launch decisions.
