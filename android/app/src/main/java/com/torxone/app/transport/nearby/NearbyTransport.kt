package com.torxone.app.transport.nearby

import android.content.Context
import android.util.Log
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*
import com.torxone.app.agent.TorXAgent
import com.torxone.app.connection.ConnectionManager
import com.torxone.app.identity.IdentityCrypto
import com.torxone.app.incoming.IncomingTransportHub
import com.torxone.app.profile.AppSettingsRepository
import com.torxone.app.transport.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * NearbyTransport — Production-quality Google Nearby Connections direct pipe.
 *
 * Implements:
 * - Exact peer binding and endpoint <-> relationship mapping via DirectRouteTable
 * - Connection authentication handshake (HELLO -> AUTH_PROOF -> AUTH_OK) before user traffic
 * - Deterministic tie-breaker arbitration avoiding double connection races
 * - Automatic reconnect and outbox recovery (TorXAgent.triggerImmediateRetry())
 * - Transfer timeout cleanup (no leaked pendingTransfers)
 * - Per-endpoint bounded send concurrency and backpressure control
 * - BYTES payload size enforcement (MAX_DIRECT_FRAME_SIZE = 64KB)
 * - Transport health state machine (DISCONNECTED -> DISCOVERING -> CONNECTING -> AUTHENTICATING -> READY)
 * - Stale endpoint detection and heartbeat ping/pong
 */
class NearbyTransport(
    private val context: Context,
    private val incomingTransportHub: IncomingTransportHub,
    private val connectionManager: ConnectionManager? = null,
    private val agent: TorXAgent? = null,
    customEndpointName: String? = null,
    adapter: NearbyConnectionsAdapter? = null,
    val directRouteTable: DirectRouteTable = DirectRouteTable(),
    private val appSettingsRepository: AppSettingsRepository? = null,
    private val clock: () -> Long = System::currentTimeMillis
) : Transport, AddressableTransport {

    companion object {
        private const val TAG = "NearbyTransport"
        private const val SERVICE_ID = "com.torxone.mesh"
        private const val MAX_CONCURRENT_TRANSFERS_PER_PEER = 2
        private const val TRANSFER_TIMEOUT_MS = 15_000L
        private const val HEARTBEAT_INTERVAL_MS = 15_000L
        private const val STALE_PING_THRESHOLD_MS = 30_000L
        private const val STALE_DISCONNECT_THRESHOLD_MS = 60_000L
    }

    override val type: TransportType = TransportType.NEARBY

    private val connectionsAdapter: NearbyConnectionsAdapter =
        adapter ?: GmsNearbyConnectionsAdapter(Nearby.getConnectionsClient(context))

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Deterministic tie-breaker for duplicate connection arbitration
    val localTieBreaker: Long = customEndpointName?.removePrefix("TorX_")?.toLongOrNull(16)
        ?: (SecureRandom().nextLong() and Long.MAX_VALUE)
    val localEndpointName: String = customEndpointName ?: "TorX_${localTieBreaker.toString(16)}"

    private val _healthState = MutableStateFlow(TransportHealthState.DISCONNECTED)
    val healthState: Flow<TransportHealthState> = _healthState.asStateFlow()

    private val _availability = MutableStateFlow<TransportAvailability>(TransportAvailability.Unavailable("Not started"))
    override fun availability(): Flow<TransportAvailability> = _availability.asStateFlow()

    override fun canRoute(destination: TransportDestination): Boolean {
        val endpoint = directRouteTable.getEndpointForQueue(destination.address) ?: return false
        return destination.address.startsWith("invite-") || directRouteTable.isEndpointReady(endpoint)
    }

    private val pendingTransfers = ConcurrentHashMap<Long, CompletableDeferred<TransportResult>>()
    private val payloadIdToEndpoint = ConcurrentHashMap<Long, String>()
    private val endpointSemaphores = ConcurrentHashMap<String, Semaphore>()
    private val inboundChannels = ConcurrentHashMap<String, Channel<ByteArray>>()
    private val inboundJobs = ConcurrentHashMap<String, Job>()

    private val localChallenges = ConcurrentHashMap<String, ByteArray>()
    private val remoteChallenges = ConcurrentHashMap<String, ByteArray>()

    private var heartbeatJob: Job? = null
    private val secureRandom = SecureRandom()

    @Volatile
    private var autoConnectEnabled: Boolean = true

    init {
        appSettingsRepository?.let { repo ->
            scope.launch {
                repo.autoConnectNearby.collect { enabled ->
                    autoConnectEnabled = enabled
                    Log.d(TAG, "autoConnectNearby setting updated")
                }
            }
        }
    }

    private fun getSemaphoreForEndpoint(endpointId: String): Semaphore =
        endpointSemaphores.computeIfAbsent(endpointId) { Semaphore(MAX_CONCURRENT_TRANSFERS_PER_PEER) }

    fun bindQueueToEndpoint(queueAddress: String, endpointId: String) {
        directRouteTable.bindQueue(queueAddress, endpointId)
        Log.d(TAG, "[ROUTING] Queue endpoint bound")
    }

    val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            if (payload.type != Payload.Type.BYTES) return
            val bytes = payload.asBytes() ?: return
            if (bytes.size > MAX_DIRECT_FRAME_SIZE) {
                Log.w(TAG, "[RX REJECT] Frame exceeds size limit")
                return
            }

            directRouteTable.updateLastSeen(endpointId)

            val frame = try {
                NearbyWireFrame.decode(bytes)
            } catch (e: Exception) {
                Log.w(TAG, "[RX REJECT] Malformed wire frame")
                return
            }
            when (frame) {
                is NearbyWireFrame.Data -> {
                    Log.d(TAG, "[RX DATA] Received data bytes from endpoint")
                    val channel = inboundChannels.computeIfAbsent(endpointId) {
                        Channel<ByteArray>(capacity = 64).also { inbound ->
                            inboundJobs[endpointId] = scope.launch {
                                for (rawFrame in inbound) {
                                    val relationshipId = directRouteTable.getRelationshipForEndpoint(endpointId)
                                    if (relationshipId != null) {
                                        incomingTransportHub.onRawFrameReceivedFromAuthenticatedPeer(
                                            rawFrame, TransportType.NEARBY, relationshipId
                                        )
                                    } else {
                                        incomingTransportHub.onRawFrameReceived(rawFrame, TransportType.NEARBY)
                                    }
                                }
                            }
                        }
                    }
                    if (channel.trySend(frame.payload).isFailure) {
                        Log.w(TAG, "[RX BACKPRESSURE] Queue saturated; disconnecting to preserve wire order")
                        connectionsAdapter.disconnectFromEndpoint(endpointId)
                        cleanupEndpoint(endpointId)
                    }
                }
                is NearbyWireFrame.Control.Hello -> {
                    handleHelloReceived(endpointId, frame)
                }
                is NearbyWireFrame.Control.AuthProof -> {
                    handleAuthProofReceived(endpointId, frame)
                }
                is NearbyWireFrame.Control.AuthOk -> {
                    handleAuthOkReceived(endpointId, frame)
                }
                is NearbyWireFrame.Control.Ping -> {
                    sendControlMessage(endpointId, NearbyWireFrame.Control.Pong)
                }
                is NearbyWireFrame.Control.Pong -> {
                    Log.d(TAG, "[HEARTBEAT] Received PONG from endpoint")
                }
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            val deferred = pendingTransfers[update.payloadId] ?: return
            when (update.status) {
                PayloadTransferUpdate.Status.SUCCESS -> {
                    Log.i(TAG, "[TX COMPLETE] Payload transferred")
                    deferred.complete(TransportResult.Accepted(TransportType.NEARBY))
                    pendingTransfers.remove(update.payloadId)
                    payloadIdToEndpoint.remove(update.payloadId)
                }
                PayloadTransferUpdate.Status.FAILURE,
                PayloadTransferUpdate.Status.CANCELED -> {
                    Log.w(TAG, "[TX FAIL] Payload failed")
                    deferred.complete(TransportResult.Failed(TransportType.NEARBY, "Transfer failed with status ${update.status}"))
                    pendingTransfers.remove(update.payloadId)
                    payloadIdToEndpoint.remove(update.payloadId)
                }
                PayloadTransferUpdate.Status.IN_PROGRESS -> {}
            }
        }
    }

    enum class EndpointHandshakeState {
        CONNECTED,
        HELLO_EXCHANGED,
        AUTH_OK_EXPECTED,
        READY
    }

    private val endpointHandshakeStates = ConcurrentHashMap<String, EndpointHandshakeState>()
    private val endpointExpectedAuthOk = ConcurrentHashMap<String, MutableSet<String>>()
    private val pendingInviteIds = ConcurrentHashMap.newKeySet<String>()
    private val scannedInviteIds = ConcurrentHashMap.newKeySet<String>()

    fun registerPendingInvite(inviteId: String) {
        pendingInviteIds.add(inviteId)
        refreshHelloCapabilities()
    }

    fun unregisterPendingInvite(inviteId: String) {
        pendingInviteIds.remove(inviteId)
        refreshHelloCapabilities()
    }

    fun registerScannedInvite(inviteId: String) {
        scannedInviteIds.add(inviteId)
        refreshHelloCapabilities()
    }

    fun unregisterScannedInvite(inviteId: String) {
        scannedInviteIds.remove(inviteId)
        refreshHelloCapabilities()
    }

    private fun refreshHelloCapabilities() {
        for (endpointId in directRouteTable.getAllEndpoints()) {
            val challenge = ByteArray(16).apply { secureRandom.nextBytes(this) }
            localChallenges[endpointId] = challenge
            directRouteTable.markAuthenticating(endpointId)
            endpointHandshakeStates[endpointId] = EndpointHandshakeState.CONNECTED
            sendControlMessage(endpointId, NearbyWireFrame.Control.Hello(
                protocolVersion = NEARBY_PROTOCOL_VERSION,
                peerTieBreaker = localTieBreaker,
                supportedFeatures = buildHelloFeatures(challenge),
                maxFrameSize = MAX_DIRECT_FRAME_SIZE,
                challenge = challenge
            ))
        }
    }

    fun bindInviteEndpoint(inviteId: String, endpointId: String) {
        val queueAddress = "invite-$inviteId"
        directRouteTable.bindQueue(queueAddress, endpointId)
        Log.i(TAG, "[BOOTSTRAP ROUTE] Queue endpoint explicitly bound")
    }

    fun computeRelHint(relationshipId: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hash = digest.digest("torx-rel-hint-v1:$relationshipId".toByteArray(Charsets.UTF_8))
        return hash.take(8).joinToString("") { "%02x".format(it) }
    }

    fun computeInviteHint(inviteId: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hash = digest.digest("torx-invite-hint-v1:$inviteId".toByteArray(Charsets.UTF_8))
        return hash.take(8).joinToString("") { "%02x".format(it) }
    }

    private fun computeSecretHint(secret: ByteArray, label: String, challenge: ByteArray): String =
        IdentityCrypto.hmacSha256(secret, "torx-$label-hint-v2:".toByteArray(Charsets.UTF_8) + challenge)
            .take(16).joinToString("") { "%02x".format(it) }

    private fun buildHelloFeatures(challenge: ByteArray): List<String> {
        val features = mutableListOf("direct-chat-v1", "fast-ack-v1")
        val activeConnections = connectionManager?.getAllActiveConnections() ?: emptyList()
        for (conn in activeConnections) {
            if (conn.sendAuth.size == 32) features.add("rel-hint:${computeSecretHint(conn.sendAuth, "rel", challenge)}")
        }
        for (invId in pendingInviteIds) {
            features.add("invite-hint:${computeSecretHint(invId.toByteArray(Charsets.UTF_8), "invite", challenge)}")
        }
        for (invId in scannedInviteIds) {
            features.add("invite-hint:${computeSecretHint(invId.toByteArray(Charsets.UTF_8), "invite", challenge)}")
        }
        return features.distinct().sorted().also {
            require(it.size <= NearbyWireFrame.MAX_HELLO_FEATURES) {
                "Too many Nearby authentication candidates; refusing a partial HELLO"
            }
        }
    }

    val connectionLifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, connectionInfo: ConnectionInfo) {
            if (!autoConnectEnabled) {
                Log.w(TAG, "autoConnectNearby disabled; rejecting incoming connection")
                connectionsAdapter.rejectConnection(endpointId)
                return
            }
            Log.d(TAG, "Connection initiated; accepting")
            _healthState.value = TransportHealthState.CONNECTING
            connectionsAdapter.acceptConnection(endpointId, payloadCallback)
        }

        override fun onConnectionResult(endpointId: String, resolution: ConnectionResolution) {
            if (resolution.status.isSuccess) {
                Log.i(TAG, "Nearby connected; beginning authentication")
                directRouteTable.registerEndpoint(endpointId)
                endpointHandshakeStates[endpointId] = EndpointHandshakeState.CONNECTED
                _healthState.value = TransportHealthState.AUTHENTICATING

                // Begin TorX connection handshake: Send HELLO with fresh challenge
                val challenge = ByteArray(16).apply { secureRandom.nextBytes(this) }
                localChallenges[endpointId] = challenge

                val hello = NearbyWireFrame.Control.Hello(
                    protocolVersion = NEARBY_PROTOCOL_VERSION,
                    peerTieBreaker = localTieBreaker,
                    supportedFeatures = buildHelloFeatures(challenge),
                    maxFrameSize = MAX_DIRECT_FRAME_SIZE,
                    challenge = challenge
                )
                sendControlMessage(endpointId, hello)
                updateAvailability()
            } else {
                Log.w(TAG, "Connection failed to endpoint")
                cleanupEndpoint(endpointId)
            }
        }

        override fun onDisconnected(endpointId: String) {
            Log.i(TAG, "Disconnected from Nearby endpoint")
            cleanupEndpoint(endpointId)
        }
    }

    val endpointDiscoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            val remoteName = info.endpointName
            Log.d(TAG, "Discovered endpoint")

            if (!autoConnectEnabled) {
                Log.d(TAG, "autoConnectNearby is disabled in settings; suppressing auto connection")
                return
            }

            // Deterministic collision arbitration:
            // Compare tie-breaker tokens to ensure only one peer initiates connection request
            val remoteTieBreaker = remoteName.removePrefix("TorX_").toLongOrNull(16)
            if (remoteTieBreaker != null) {
                if (localTieBreaker > remoteTieBreaker) {
                    Log.i(TAG, "[ARBITRATION] Local > Remote : requesting connection")
                    connectionsAdapter.requestConnection(localEndpointName, endpointId, connectionLifecycleCallback)
                } else {
                    Log.i(TAG, "[ARBITRATION] Local <= Remote : waiting for remote peer to request")
                }
            } else {
                // Peer using non-standard naming format: request connection
                connectionsAdapter.requestConnection(localEndpointName, endpointId, connectionLifecycleCallback)
            }
        }

        override fun onEndpointLost(endpointId: String) {
            Log.d(TAG, "Lost Nearby endpoint")
        }
    }

    private fun handleHelloReceived(endpointId: String, hello: NearbyWireFrame.Control.Hello) {
        Log.d(TAG, "[HANDSHAKE] Received HELLO")
        if (hello.protocolVersion != NEARBY_PROTOCOL_VERSION || hello.challenge.size != 16 ||
            hello.maxFrameSize !in 1..MAX_DIRECT_FRAME_SIZE
        ) {
            Log.w(TAG, "[HANDSHAKE REJECT] Unsupported or invalid HELLO")
            connectionsAdapter.disconnectFromEndpoint(endpointId)
            cleanupEndpoint(endpointId)
            return
        }
        remoteChallenges[endpointId] = hello.challenge
        directRouteTable.markAuthenticating(endpointId)
        endpointHandshakeStates[endpointId] = EndpointHandshakeState.HELLO_EXCHANGED

        // If this node hasn't sent its challenge yet, send HELLO
        if (!localChallenges.containsKey(endpointId)) {
            val challenge = ByteArray(16).apply { secureRandom.nextBytes(this) }
            localChallenges[endpointId] = challenge
            val myHello = NearbyWireFrame.Control.Hello(
                protocolVersion = NEARBY_PROTOCOL_VERSION,
                peerTieBreaker = localTieBreaker,
                supportedFeatures = buildHelloFeatures(challenge),
                maxFrameSize = MAX_DIRECT_FRAME_SIZE,
                challenge = challenge
            )
            sendControlMessage(endpointId, myHello)
        }

        // 1. Process invite hints for deterministic bootstrap route binding
        val remoteInviteHints = hello.supportedFeatures.filter { it.startsWith("invite-hint:") }.map { it.removePrefix("invite-hint:") }.toSet()
        val allLocalInvites = pendingInviteIds + scannedInviteIds
        for (invId in allLocalInvites) {
            val hint = computeSecretHint(invId.toByteArray(Charsets.UTF_8), "invite", hello.challenge)
            if (hint in remoteInviteHints) {
                bindInviteEndpoint(invId, endpointId)
            }
        }

        // 2. Prove active relationship capability:
        // Do not broadcast entire address book to unauthenticated peers
        val activeConnections = connectionManager?.getAllActiveConnections() ?: emptyList()
        val remoteRelHints = hello.supportedFeatures.filter { it.startsWith("rel-hint:") }.map { it.removePrefix("rel-hint:") }.toSet()

        val matchingConnections = if (remoteRelHints.isNotEmpty()) {
            activeConnections.filter { conn ->
                conn.recvAuth.size == 32 && computeSecretHint(conn.recvAuth, "rel", hello.challenge) in remoteRelHints
            }
        } else {
            val boundRel = directRouteTable.getRelationshipForEndpoint(endpointId)
            if (boundRel != null) {
                activeConnections.filter { it.relationshipId == boundRel }
            } else {
                // Reject blind proofs to unauthenticated strangers
                emptyList()
            }
        }

        for (conn in matchingConnections) {
            val proofData = hello.challenge + "torx-nearby-auth-v1".toByteArray(Charsets.UTF_8)
            val proof = IdentityCrypto.hmacSha256(conn.sendAuth, proofData)
            val authProofMsg = NearbyWireFrame.Control.AuthProof(
                relationshipId = conn.relationshipId,
                proof = proof,
                sendQueueId = conn.sendQueueId,
                recvQueueId = conn.recvQueueId
            )
            endpointExpectedAuthOk.computeIfAbsent(endpointId) { ConcurrentHashMap.newKeySet() }.add(conn.relationshipId)
            endpointHandshakeStates[endpointId] = EndpointHandshakeState.AUTH_OK_EXPECTED
            sendControlMessage(endpointId, authProofMsg)
        }
    }

    private fun handleAuthProofReceived(endpointId: String, proofMsg: NearbyWireFrame.Control.AuthProof) {
        val challenge = localChallenges[endpointId]
        if (challenge == null) {
            Log.w(TAG, "[AUTH FAIL] No local challenge found for endpoint")
            connectionsAdapter.disconnectFromEndpoint(endpointId)
            cleanupEndpoint(endpointId)
            return
        }

        val conn = connectionManager?.getConnectionByRelationship(proofMsg.relationshipId)
        if (conn == null || conn.sendQueueId.isBlank() || conn.recvQueueId.isBlank()) {
            Log.w(TAG, "[AUTH] Unknown or invalid relationship")
            connectionsAdapter.disconnectFromEndpoint(endpointId)
            cleanupEndpoint(endpointId)
            return
        }

        val proofData = challenge + "torx-nearby-auth-v1".toByteArray(Charsets.UTF_8)
        val expectedProof = IdentityCrypto.hmacSha256(conn.recvAuth, proofData)

        if (MessageDigest.isEqual(expectedProof, proofMsg.proof)) {
            Log.i(TAG, "[AUTH SUCCESS] Verified relationship with endpoint")
            directRouteTable.bindRoute(
                relationshipId = conn.relationshipId,
                endpointId = endpointId,
                state = RouteState.READY,
                sendQueueId = conn.sendQueueId,
                recvQueueId = conn.recvQueueId
            )
            endpointHandshakeStates[endpointId] = EndpointHandshakeState.READY
            sendControlMessage(endpointId, NearbyWireFrame.Control.AuthOk(conn.relationshipId))
            _healthState.value = TransportHealthState.READY
            updateAvailability()

            // Reconnect recovery: trigger immediate retry so all queued messages flush
            agent?.triggerImmediateRetry(relationshipId = conn.relationshipId)
        } else {
            Log.e(TAG, "[AUTH REJECT] Invalid capability proof for relationship")
            // Disconnect peer upon cryptographic authentication failure (M25)
            connectionsAdapter.disconnectFromEndpoint(endpointId)
            cleanupEndpoint(endpointId)
        }
    }

    private fun handleAuthOkReceived(endpointId: String, authOk: NearbyWireFrame.Control.AuthOk) {
        val expectedState = endpointHandshakeStates[endpointId]
        val expectedRel = endpointExpectedAuthOk[endpointId]?.remove(authOk.relationshipId) == true
        val validState = expectedState == EndpointHandshakeState.AUTH_OK_EXPECTED || expectedState == EndpointHandshakeState.READY
        if (!validState || !expectedRel) {
            Log.w(TAG, "[AUTH OK REJECT] Unexpected authenticated route confirmation")
            connectionsAdapter.disconnectFromEndpoint(endpointId)
            cleanupEndpoint(endpointId)
            return
        }

        val conn = connectionManager?.getConnectionByRelationship(authOk.relationshipId)
        if (conn == null || conn.sendQueueId.isBlank() || conn.recvQueueId.isBlank()) {
            Log.w(TAG, "[AUTH OK REJECT] Missing or invalid connection for relationship")
            connectionsAdapter.disconnectFromEndpoint(endpointId)
            cleanupEndpoint(endpointId)
            return
        }

        Log.i(TAG, "[AUTH OK] Peer confirmed route for relationship")
        directRouteTable.bindRoute(
            relationshipId = authOk.relationshipId,
            endpointId = endpointId,
            state = RouteState.READY,
            sendQueueId = conn.sendQueueId,
            recvQueueId = conn.recvQueueId
        )
        endpointHandshakeStates[endpointId] = EndpointHandshakeState.READY
        _healthState.value = TransportHealthState.READY
        updateAvailability()

        // Reconnect recovery: trigger immediate retry
        agent?.triggerImmediateRetry(relationshipId = conn.relationshipId)
    }

    private fun sendControlMessage(endpointId: String, msg: NearbyWireFrame.Control) {
        val encoded = msg.encode()
        val payload = Payload.fromBytes(encoded)
        connectionsAdapter.sendPayload(endpointId, payload) { e ->
            Log.e(TAG, "Failed to send control message")
        }
    }

    private fun cleanupEndpoint(endpointId: String) {
        inboundChannels.remove(endpointId)?.close()
        inboundJobs.remove(endpointId)?.cancel()
        directRouteTable.removeEndpoint(endpointId)
        localChallenges.remove(endpointId)
        remoteChallenges.remove(endpointId)
        endpointSemaphores.remove(endpointId)
        endpointHandshakeStates.remove(endpointId)
        endpointExpectedAuthOk.remove(endpointId)

        // Cancel all pending transfers to this endpoint
        val iterator = payloadIdToEndpoint.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value == endpointId) {
                pendingTransfers[entry.key]?.complete(
                    TransportResult.Failed(type, "Endpoint $endpointId disconnected during transfer")
                )
                pendingTransfers.remove(entry.key)
                iterator.remove()
            }
        }

        updateAvailability()
    }

    private val started = java.util.concurrent.atomic.AtomicBoolean(false)
    private val radioRecoveryLock = Any()
    @Volatile private var advertisingActive = false
    @Volatile private var discoveryActive = false
    private var lastRadioRetryAtMs = 0L

    fun start() {
        if (!started.compareAndSet(false, true)) return
        Log.i(TAG, "Starting Nearby advertising and discovery")
        _healthState.value = TransportHealthState.DISCOVERING
        synchronized(radioRecoveryLock) {
            lastRadioRetryAtMs = clock()
            startRadiosLocked(forceAll = true)
        }
        startHeartbeat()
        updateAvailability()
    }

    /** Retries Nearby advertising/discovery when Bluetooth or Wi-Fi turns on after an earlier failure. */
    fun retryIfNeeded() {
        if (!started.get()) return
        if (advertisingActive && discoveryActive) return
        val now = clock()
        synchronized(radioRecoveryLock) {
            if (!started.get() || (advertisingActive && discoveryActive)) return
            if (now - lastRadioRetryAtMs < 5_000L) return
            lastRadioRetryAtMs = now
            Log.i(TAG, "Retrying Nearby radio startup")
            startRadiosLocked(forceAll = false)
        }
    }

    private fun startRadiosLocked(forceAll: Boolean) {
        if (forceAll || !advertisingActive) {
            if (!forceAll) runCatching { connectionsAdapter.stopAdvertising() }
            connectionsAdapter.startAdvertising(localEndpointName, SERVICE_ID, connectionLifecycleCallback) { ok ->
                advertisingActive = ok
            }
        }
        if (forceAll || !discoveryActive) {
            if (!forceAll) runCatching { connectionsAdapter.stopDiscovery() }
            connectionsAdapter.startDiscovery(SERVICE_ID, endpointDiscoveryCallback) { ok ->
                discoveryActive = ok
            }
        }
    }

    fun stop() {
        if (!started.compareAndSet(true, false)) return
        Log.i(TAG, "Stopping Nearby transport")
        advertisingActive = false
        discoveryActive = false
        heartbeatJob?.cancel()
        connectionsAdapter.stopAdvertising()
        connectionsAdapter.stopDiscovery()
        connectionsAdapter.stopAllEndpoints()
        directRouteTable.clear()
        pendingTransfers.clear()
        payloadIdToEndpoint.clear()
        inboundChannels.values.forEach { it.close() }
        inboundChannels.clear()
        inboundJobs.values.forEach { it.cancel() }
        inboundJobs.clear()
        localChallenges.clear()
        remoteChallenges.clear()
        endpointSemaphores.clear()
        _healthState.value = TransportHealthState.DISCONNECTED
        updateAvailability()
    }

    private fun anyPeerRadioEnabled(): Boolean = runCatching {
        val btOn = context.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.isEnabled == true
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val wifiConnected = cm?.activeNetwork?.let { network ->
            cm.getNetworkCapabilities(network)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true
        } == true
        btOn || wifiConnected
    }.getOrDefault(false)

    private fun startHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            var lastRadioSeen = false
            while (isActive) {
                delay(HEARTBEAT_INTERVAL_MS)
                val radioAvailable = anyPeerRadioEnabled()
                if ((!advertisingActive || !discoveryActive) && (radioAvailable && (!lastRadioSeen || !advertisingActive && !discoveryActive))) {
                    retryIfNeeded()
                }
                lastRadioSeen = radioAvailable
                val now = System.currentTimeMillis()
                for (endpointId in directRouteTable.getAllEndpoints()) {
                    val lastSeen = directRouteTable.getLastSeen(endpointId)
                    val idleMs = now - lastSeen

                    if (idleMs > STALE_DISCONNECT_THRESHOLD_MS) {
                        Log.w(TAG, "[STALE] Endpoint inactive; disconnecting")
                        connectionsAdapter.disconnectFromEndpoint(endpointId)
                        cleanupEndpoint(endpointId)
                    } else if (idleMs > STALE_PING_THRESHOLD_MS) {
                        Log.d(TAG, "[HEARTBEAT] Pinging idle endpoint")
                        sendControlMessage(endpointId, NearbyWireFrame.Control.Ping)
                    }
                }
            }
        }
    }

    override suspend fun send(
        destination: TransportDestination,
        payload: ByteArray
    ): TransportResult {
        // 1. Frame framing limits
        if (payload.size > MAX_DIRECT_FRAME_SIZE) {
            return TransportResult.Failed(
                type,
                "Payload size (${payload.size} bytes) exceeds MAX_DIRECT_FRAME_SIZE ($MAX_DIRECT_FRAME_SIZE bytes)"
            )
        }

        // 2. Exact peer routing via DirectRouteTable
        val targetEndpoint = if (destination.address.startsWith("invite-")) {
            // Explicit bootstrap route binding: must be explicitly bound to specific endpoint
            directRouteTable.getEndpointForQueue(destination.address)
        } else {
            val ep = directRouteTable.getEndpointForQueue(destination.address)
            if (ep != null && directRouteTable.isEndpointReady(ep)) {
                ep
            } else {
                null
            }
        }

        if (targetEndpoint == null) {
            val reason = if (destination.address.startsWith("invite-")) {
                "No bound bootstrap endpoint for ${destination.address.take(16)}"
            } else {
                "No authenticated READY route for destination ${destination.address.take(8)}"
            }
            return TransportResult.Failed(type, reason)
        }

        // 3. Bounded concurrency / Flow control backpressure
        val semaphore = getSemaphoreForEndpoint(targetEndpoint)
        val acquired = withTimeoutOrNull(5000L) {
            semaphore.acquire()
            true
        } ?: false

        if (!acquired) {
            return TransportResult.Failed(type, "Backpressure: endpoint $targetEndpoint send queue is full")
        }

        // Wrap payload in canonical NearbyWireFrame.Data
        val wireBytes = NearbyWireFrame.Data(payload).encode()
        val nearbyPayload = Payload.fromBytes(wireBytes)
        val deferred = CompletableDeferred<TransportResult>()

        pendingTransfers[nearbyPayload.id] = deferred
        payloadIdToEndpoint[nearbyPayload.id] = targetEndpoint

        try {
            connectionsAdapter.sendPayload(targetEndpoint, nearbyPayload) { e ->
                Log.e(TAG, "sendPayload call failed")
                deferred.complete(TransportResult.Failed(type, e.message ?: "sendPayload failed"))
                pendingTransfers.remove(nearbyPayload.id)
                payloadIdToEndpoint.remove(nearbyPayload.id)
            }

            // Wait for PayloadTransferUpdate.Status.SUCCESS callback
            return withTimeout(TRANSFER_TIMEOUT_MS) {
                deferred.await()
            }
        } catch (e: TimeoutCancellationException) {
            pendingTransfers.remove(nearbyPayload.id)
            payloadIdToEndpoint.remove(nearbyPayload.id)
            return TransportResult.Failed(type, "Transfer timed out awaiting SUCCESS callback")
        } catch (e: Exception) {
            pendingTransfers.remove(nearbyPayload.id)
            payloadIdToEndpoint.remove(nearbyPayload.id)
            if (e is kotlinx.coroutines.CancellationException) throw e
            return TransportResult.Failed(type, e.message ?: "Send exception")
        } finally {
            semaphore.release()
        }
    }

    private fun updateAvailability() {
        val readyRoutes = directRouteTable.getAllReadyRoutes()
        _availability.value = if (readyRoutes.isNotEmpty()) {
            TransportAvailability.Available
        } else {
            TransportAvailability.Unavailable("No authenticated Nearby routes")
        }
    }
}
