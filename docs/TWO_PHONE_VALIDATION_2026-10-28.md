# Two-phone runtime validation - 28 October 2026

Scope: connected Realme RMX5070 and Oppo CPH2729, production-signed build 10 / 0.1.2-rc6. This is a bounded functional check, not proof that every feature is secure or production-ready. User authorized testing between these phones.

## Baseline

- Realme e4a7f4c0: build 10 already installed, original installation retained, UID 10591.
- Oppo fc3b84a7: initially build 4 / 0.1.1. Updated in place to build 10 after user handled Android's installation confirmation. Original first install 2026-10-05 18:45:18 and UID 10490 preserved.
- Oppo installed APK hash matched signed build 10: dfec4323a36f7988b163df463a4ae04ed97f83ae800ecc6a32e7e5f0f5b70219.
- Existing contact connection used. The Realme contact safety fingerprint matched the Oppo's own currently displayed contact-invite public key fingerprint. No contact verification state, identity or session was reset.
- Realme private-server UI reported connected. Both app core services were observed as foreground remoteMessaging type 0x200.
- Test markers begin TORX-TEST-20261028-0025. Existing unrelated message contents and databases were not copied.

## Test observations so far

A1 Realme -> Oppo: marker visible on Oppo; Realme UI later showed Delivered. Sender diagnostics recorded delivery hash 6648522d1c56 / directional sequence 14, authenticated ack_received at 00:26:49.453 and ACK_COMMITTED at 00:26:49.464. Initial acknowledgment latency was several minutes under existing retry traffic; this is not a low-latency pass.

B1 Oppo -> Realme: marker visible on Realme. Outgoing hash 7be5609e101b / sequence 11 accepted by PRIVATE_SERVER at 00:26:18.239; Realme database commit at 00:26:30.112 and ACK enqueued at 00:26:30.365. Oppo sender acknowledgment verification pending.

A2 Realme -> Oppo: marker visible on Oppo; Realme UI showed Delivered. Sent at host epoch 1793127495.723976. Exact receiver/ack timing still being collected.

A3BG Realme -> Oppo: sent at host epoch 1793127721.111418, but the Oppo had stopped before the send. This is an offline/restart-recovery case, not valid background-delivery proof.

## Installation interruption

The initial streaming install stalled. Its host client was interrupted and a push install completed after user confirmation. Android later completed the earlier pending installation at 00:29:29.574, stopping Oppo PID 25731 with reason PACKAGE UPDATED. This interrupted the test. No app crash or OEM background kill may be inferred from that stop.

At restart, package-manager output showed zero active TorX install references and zero active shell-install references. Oppo restarted as PID 10102. The invalidated background case must be repeated. No further install is planned during this test matrix.

## Pending

- Fresh bidirectional acknowledgments after initial catch-up.
- True background receipt and notification observation on each phone.
- Server-off fallback and recovery, preserving queues.
- Small synthetic attachment and duplicate-count checks.
- Call signaling/media checks only if basic messaging is stable; no voice-call success claim from signaling alone.
## Confirmed saturation and ephemeral-channel finding

Read-only VM counters before adjustment:
- global limit 4096 records, sender limit 256, mailbox limit 256, retention 86400 seconds.
- total 433 records: 213 pending payloads and 220 tombstones, 1,417,403 payload bytes.
- largest sender exactly 256 records: 202 pending and 54 tombstones.
- the Oppo recipient prefix had 27 records, so its per-mailbox cap was not the observed saturated limit.

Applied the root-only set-relay-capacity.py helper: sender cap 256 -> 1024; global cap 4096, byte limits, authentication, identity, certificate and storage path unchanged. Backup: /root/torx-capacity-backup-20261027T190930Z. Service active after restart. Live signed health through the onion endpoint passed 200; replay, wrong server ID and forged signatures remained rejected (401). No mailbox was reset.

Subsequent counters were 523 total records, with largest sender 339. Header-only parsing of still-encrypted payloads found 128 pending ephemeral-channel frames, 141 other outer transport frames and 12 unclassified frames. No message plaintext or ciphertext was printed or copied. The ephemeral channel is used for presence/typing; it must not consume a durable 24-hour mailbox.

Build 11 candidate:
- TorXAgent marks sendEphemeral routing explicitly; PrivateServerTransport refuses those destinations before network I/O. Tor/local live transports retain the same encrypted bytes.
- Authenticated, recipient-bound, allowed-type ephemeral events older than their TTL are consumed without applying presence/typing or changing ratchet state. Invalid HMAC, recipient, type and future timestamps remain rejected. This permits old clients' stale retained events to leave the active mailbox normally.
- Ordinary messages, ACKs and other durable controls retain their original mailbox behavior.
- VM installer now explicitly provisions sender capacity 1024. Low-level Go default remains conservative without the explicit provisioning profile.

B1 eventually received its exact authenticated ACK at 00:48:25.248 (ACK_COMMITTED at 00:48:25.253). Its extreme delay is recorded as a pre-fix reliability failure, not a normal delivery-time pass; the install interruption also overlapped this interval.

A3BG was accepted by PRIVATE_SERVER at 00:40:04.591 after the capacity update. Oppo PID 10102 authenticated it and committed sequence 16 at 00:40:08.140, then enqueued ACK at 00:40:09.856. Another app was foreground; a TorX message NotificationRecord was observed alongside its running remoteMessaging foreground service. This is evidence of background receipt/notification for the queued recovery message, not a screen-off/Doze endurance test.
