# Active-use Tor peer maintenance — staged source change

Status: implementation and regression cases are staged for the user's combined fix batch. No build, device update or automated test run has been performed for this change.

## Behavior

The Android activity tells the Tor transport whether the app is resumed and unlocked. Existing peer sockets are maintained while active, independently of the setting that controls online-status announcements. No contacts are contacted just to prewarm a connection. After ordinary authenticated traffic establishes a supported stream, its sender sends a transport check every 20 seconds while active. The normal 90-second idle timer is refreshed by successful writes. When inactive, checks stop; idle cleanup is allowed. A missing response has a bounded 30-second deadline, including any admission/write wait; only that stream is retired. Existing message retries or a later send establish a replacement.

These checks do not prove recipient delivery, alter encryption identities, advance a ratchet/sequence, queue a chat message, acknowledge a message or update presence/last-seen. Normal HMAC/AEAD validation and authenticated persisted receipts remain authoritative. The app's private-server transport is unchanged.

## Wire compatibility

The ordinary return-onion header and positive-length message frames are unchanged. An updated receiver can write the four-byte `TKA1` marker on the socket's read-half only after an accepted frame and authenticated relationship admission, and only for a current active known-contact connection. Updated senders listen for that optional capability for up to 30 seconds. A legacy receiver remains usable if no marker arrives; the sender sends no new control frames to it. Legacy senders do not read the optional response and continue writing their original frames.

After negotiation, a zero-length frame is a transport ping, and the receiver returns the four-byte `TKP1` marker. The receiver enables zero-length parsing only after admission has been authenticated. It checks the connection ID/state and known-contact eligibility again for each ping. It rejects heartbeat intervals shorter than five seconds. The sender rejects unsolicited/invalid responses. No heartbeat bytes are passed to the message dispatcher. A connection without negotiated support retains the original idle behavior; both endpoints need the new version for maintenance.

## Ownership and resource limits

The same relationship lane mutex serializes message writes and heartbeat writes. Heartbeats reserve the existing bounded outbound admission, have an absolute write deadline, and never initiate a new socket on their own. Idle deadlines are rescheduled under the bookkeeping guard. Socket close and maintenance-job cancellation happen outside that guard. Missing responses and stale read tasks retire a socket only if the lane still owns that exact peer instance, so a replaced connection or another relationship cannot be closed by an old callback. Closing Tor sockets on network generation changes also cancels their maintenance jobs. Sender and receiver retain the existing peer/unauthenticated/per-relationship limits.

## Deferred verification

`TorActiveKeepAliveTest` stages loopback tests for active retention beyond the normal idle budget, inactivity cleanup, legacy receivers, missing PONG responses, unauthenticated pings and heartbeat flooding. `BoundedDeliveryRoutingTest` also stages the earlier unrelated-ACK timeout isolation regression. All remain unexecuted until the final batch run.

Device checks must cover two updated phones with online-status sharing both enabled and disabled; an old/new version pair; inactivity beyond 90 seconds; lock/background transitions; contact deletion and connection rotation; network switching; message/ACK ordering; and unchanged outgoing ciphertext/message IDs. Temporary transport support is not an always-connected guarantee: OS suspension, lost connectivity and peer shutdown still require reconnection.
