package com.torxone.app.transport.tor

import java.io.DataInputStream
import java.io.IOException
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*

/** Optional, peer-advertised transport maintenance. It never authenticates or delivers a message. */
internal class TorPeerKeepAlive(
    private val socket: Socket,
    private val scope: CoroutineScope,
    private val deadlines: ScheduledExecutorService,
    private val userActive: () -> Boolean,
    private val sendPing: suspend () -> Boolean,
    private val onBroken: () -> Unit,
    private val intervalMs: Long = 20_000,
    private val pongTimeoutMs: Long = 30_000,
    private val negotiationTimeoutMs: Int = 30_000
) {
    private val closed = AtomicBoolean(false)
    private val guard = Any()
    private var pending: ScheduledFuture<*>? = null
    private var pingGeneration = 0L
    private var reader: Job? = null
    private var heartbeat: Job? = null

    init { require(intervalMs > 0 && pongTimeoutMs > 0 && negotiationTimeoutMs > 0) }

    fun start() {
        if (closed.get()) return
        reader = scope.launch(Dispatchers.IO) {
            if (closed.get()) return@launch
            try {
                val input = DataInputStream(socket.getInputStream())
                socket.soTimeout = negotiationTimeoutMs
                // Legacy receivers send no capability response. A timeout leaves their socket usable.
                val capability = try { input.readInt() } catch (_: SocketTimeoutException) { return@launch }
                if (capability != TorStreamFraming.KEEPALIVE_CAPABILITY) return@launch
                socket.soTimeout = 0
                heartbeat = scope.launch {
                    try {
                        while (isActive && !closed.get()) {
                            delay(intervalMs)
                            if (!userActive()) continue
                            val armed = synchronized(guard) {
                                if (closed.get() || pending != null) false else {
                                    val ticket = ++pingGeneration
                                    pending = deadlines.schedule({
                                        val expired = synchronized(guard) {
                                            !closed.get() && pending != null && pingGeneration == ticket
                                        }
                                        if (expired) onBroken()
                                    }, pongTimeoutMs, TimeUnit.MILLISECONDS)
                                    true
                                }
                            }
                            if (armed && !sendPing()) clearPending()
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { if (!closed.get()) onBroken() }
                }
                while (isActive && !closed.get()) {
                    if (input.readInt() != TorStreamFraming.KEEPALIVE_PONG) throw IOException("Invalid Tor maintenance response")
                    if (!clearPending()) throw IOException("Unsolicited Tor maintenance response")
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { if (!closed.get()) onBroken() }
            finally { if (!socket.isClosed) runCatching { socket.soTimeout = 0 } }
        }
    }

    private fun clearPending(): Boolean = synchronized(guard) {
        val wasPending = pending != null
        pingGeneration++
        pending?.cancel(false); pending = null
        wasPending
    }

    /** Called outside the connection-manager guard; job cancellation may close a blocked writer. */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        clearPending()
        heartbeat?.cancel()
        reader?.cancel()
    }
}
