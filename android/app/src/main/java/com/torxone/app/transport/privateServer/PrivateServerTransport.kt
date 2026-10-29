package com.torxone.app.transport.privateServer

import com.torxone.app.transport.*
import com.torxone.app.media.DedicatedMediaFragments
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.encodeToString
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

enum class PrivateServerState { DISCONNECTED, CONNECTING, CONNECTED, RECONNECTING, AUTHENTICATION_FAILED, SERVER_UNREACHABLE }
private class RelayRequestQueueTimeout : Exception()

data class PrivateServerStatus(val state: PrivateServerState = PrivateServerState.DISCONNECTED, val lastSuccess: Long = 0, val failure: String? = null)

class PrivateServerTransport(
    private val configuration: StateFlow<PrivateServerConfig?>,
    private val http: RelayHttp,
    private val recipientFor: suspend (TransportDestination) -> String?,
    private val localMailbox: suspend () -> String?,
    private val receive: suspend (ByteArray) -> Boolean,
    private val abort: () -> Unit = {},
    private val onSuccess: (Long) -> Unit = {},
    lastSuccess: Long = 0,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onConnectionRecovered: () -> Unit = {}
) : Transport, AddressableTransport {
    override val type = TransportType.PRIVATE_SERVER
    private val mutableStatus = MutableStateFlow(PrivateServerStatus(lastSuccess = lastSuccess))
    val status = mutableStatus.asStateFlow()
    private var polling: Job? = null
    // Reserve mailbox/ACK capacity so an outgoing backlog cannot stop receiving.
    private val mailboxRequests = Semaphore(1)
    private val submissions = Semaphore(4)
    private val authenticatedReachable = AtomicBoolean(false)
    override fun availability(): Flow<TransportAvailability> = configuration.map {
        if (it?.enabled == true) TransportAvailability.Available else TransportAvailability.Unavailable("Private server disabled")
    }
    override fun canRoute(destination: TransportDestination) = !destination.ephemeral && configuration.value?.enabled == true && destination.relationshipId != null
    // Background polling probes recovery; offline sends immediately use the other transports.
    override suspend fun prepareRoute(destination: TransportDestination) = canRoute(destination) &&
        authenticatedReachable.get() && recipientFor(destination) != null
    // Administrative cancellation only. Each HTTP coroutine owns its own socket;
    // router cancellation must never tear down another conversation or mailbox poll.
    fun configurationChanged() = abort()

    // Screen locking protects UI actions, not the authenticated messaging worker.
    // Configuration changes still cancel requests and disable routing immediately.
    fun start(scope: CoroutineScope) {
        if (polling?.isActive == true) return
        polling = scope.launch {
            configuration.collectLatest { config ->
                authenticatedReachable.set(false)
                abort()
                if (config?.enabled != true) { update(PrivateServerState.DISCONNECTED); return@collectLatest }
                var failures = 0
                while (isActive) {
                    if (!authenticatedReachable.get())
                        update(if (failures == 0) PrivateServerState.CONNECTING else PrivateServerState.RECONNECTING)
                    try {
                        pollOnce(config)
                        success(config)
                        failures = 0
                        delay(if (config.onion) 10_000 else 2_000)
                    } catch (cancelled: CancellationException) {
                        currentCoroutineContext().ensureActive()
                        if (cancelled is TimeoutCancellationException) failure(config, cancelled)
                        else { authenticatedReachable.set(false); update(PrivateServerState.DISCONNECTED) }
                        delay(1_000)
                    }
                    catch (error: Exception) {
                        failure(config, error)
                        failures = (failures + 1).coerceAtMost(5)
                        delay((5_000L shl failures).coerceAtMost(120_000L))
                    }
                }
            }
        }
    }

    override suspend fun send(destination: TransportDestination, payload: ByteArray): TransportResult {
        if (destination.ephemeral) return TransportResult.Failed(type, "Ephemeral events do not use durable mailboxes")
        val config = configuration.value?.takeIf { it.enabled }
            ?: return TransportResult.Failed(type, "Private server disabled")
        if (payload.isEmpty() || payload.size > PrivateRelayProtocol.MAX_PAYLOAD || DedicatedMediaFragments.isFragment(payload))
            return TransportResult.Failed(type, "Frame cannot be durably relayed")
        return try {
            val recipient = recipientFor(destination) ?: return TransportResult.Failed(type, "No enrolled contact route")
            val message = RelayMessage(PrivateRelayProtocol.digest(payload), recipient, clock() / 1000 + 86_400,
                Base64.getEncoder().encodeToString(payload))
            request(config, "POST", "/v1/messages", PrivateRelayProtocol.json.encodeToString(message).toByteArray())
            success(config)
            TransportResult.Accepted(type)
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (cancelled is TimeoutCancellationException) failure(config, cancelled)
            TransportResult.Failed(type, "Private server request cancelled")
        }
        catch (error: Exception) { failure(config, error); TransportResult.Failed(type, "Private server unavailable or request rejected") }
    }

    internal suspend fun pollOnce(config: PrivateServerConfig) {
        val mailbox = localMailbox() ?: throw IllegalStateException("Identity unavailable")
        val batch = PrivateRelayProtocol.json.decodeFromString<RelayBatch>(request(config, "GET", "/v1/messages", timeoutMs = if (config.onion) 55_000 else 18_000).toString(Charsets.UTF_8))
        require(batch.messages.size <= 16)
        val accepted = mutableListOf<String>()
        for (message in batch.messages) {
            if (configuration.value != config) break
            val bytes = runCatching { PrivateRelayProtocol.decode(message, mailbox, clock() / 1000) }.getOrNull() ?: continue
            // Fragment reassembly is process memory, so it must never cause server deletion.
            if (DedicatedMediaFragments.isFragment(bytes)) continue
            try { if (receive(bytes)) accepted += message.id }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Keep durable server copy for a later retry. */ }
        }
        if (accepted.isNotEmpty()) request(config, "POST", "/v1/ack", PrivateRelayProtocol.json.encodeToString(RelayAck(accepted)).toByteArray())
    }

    private suspend fun request(config: PrivateServerConfig, method: String, path: String, body: ByteArray = byteArrayOf(), timeoutMs: Long = 18_000): ByteArray {
        val capacity = if (method == "POST" && path == "/v1/messages") submissions else mailboxRequests
        var entered = false
        try {
            // The deadline includes waiting for capacity, not just socket activity.
            return withTimeout(timeoutMs) {
                capacity.withPermit {
                    entered = true
                    check(configuration.value == config && config.enabled) { "Private server disabled or changed" }
                    http.request(config, method, path, body)
                }
            }
        } catch (cancelled: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            if (!entered) throw RelayRequestQueueTimeout()
            throw cancelled
        }
    }
    private suspend fun success(config: PrivateServerConfig) {
        if (configuration.value != config) return
        val now = clock(); onSuccess(now)
        mutableStatus.value = PrivateServerStatus(PrivateServerState.CONNECTED, now)
        // Wake the durable outbox once per reachability transition, never once per poll/message.
        if (authenticatedReachable.compareAndSet(false, true)) onConnectionRecovered()
    }
    private suspend fun failure(config: PrivateServerConfig, error: Exception) {
        if (configuration.value != config) return
        if (error is RelayRequestQueueTimeout) {
            // Local backlog is not evidence that authenticated server reachability was lost.
            update(if (authenticatedReachable.get()) PrivateServerState.CONNECTED else PrivateServerState.SERVER_UNREACHABLE,
                "Private server request queue busy; retrying automatically")
            return
        }
        if (error is RelayHttpFailure && error.code !in setOf(401, 403)) {
            // Rejected submissions/rate limits do not mean an authenticated connection was lost.
            update(if (authenticatedReachable.get()) PrivateServerState.CONNECTED else PrivateServerState.SERVER_UNREACHABLE,
                "Private server rejected request (HTTP ${error.code})")
            return
        }
        authenticatedReachable.set(false)
        if (error is RelayHttpFailure) update(PrivateServerState.AUTHENTICATION_FAILED, "Check enrollment and device time")
        else update(PrivateServerState.SERVER_UNREACHABLE, connectionFailure(error))
    }
    private fun connectionFailure(error: Exception): String {
        val causes = generateSequence<Throwable>(error) { it.cause }.take(6).toList()
        return when {
            causes.any { it is TimeoutCancellationException || it is java.net.SocketTimeoutException } -> "Server connection timed out; retrying automatically"
            causes.any { it is javax.net.ssl.SSLException || it is java.security.cert.CertificateException } -> "Server TLS verification failed; check device time and server certificate"
            causes.any { it is java.net.UnknownHostException } -> "Server address could not be resolved"
            error is IllegalStateException && error.message == "Tor is not ready" -> "Embedded Tor is not ready; waiting automatically"
            else -> "Server connection failed (${error.javaClass.simpleName}); retrying automatically"
        }
    }
    private fun update(state: PrivateServerState, failure: String? = null) { mutableStatus.value = mutableStatus.value.copy(state = state, failure = failure) }
}
