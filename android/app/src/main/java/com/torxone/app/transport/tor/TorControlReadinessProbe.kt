package com.torxone.app.transport.tor

import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.*

/** Owns each short-lived control connection, so a stalled library query cannot poison a restart. */
internal class TorControlReadinessProbe(
    private val connectionFactory: () -> Connection,
    private val timeoutMs: Long = 2_000L
) {
    data class BootstrapPhase(val progress: Int, val tag: String?, val complete: Boolean)

    interface Connection : Closeable {
        fun connect()
        val input: InputStream
        val output: OutputStream
        fun endpointUnavailable(error: IOException): Boolean = error is java.net.ConnectException
    }

    private val pending = ConcurrentHashMap.newKeySet<Connection>()

    suspend fun bootstrapComplete(): Boolean = bootstrapPhase()?.complete == true

    suspend fun bootstrapPhase(): BootstrapPhase? = exchange(failureValue = null) { connection ->
        connection.output.write("GETINFO status/bootstrap-phase\r\n".toByteArray(Charsets.US_ASCII))
        connection.output.flush()
        var phase: BootstrapPhase? = null
        var terminated = false
        repeat(16) {
            if (!terminated) {
                val line = readLine(connection.input)
                when {
                    line == "250 OK" -> terminated = true
                    line.startsWith("250-status/bootstrap-phase=") -> {
                        val payload = line.substringAfter('=')
                        val complete = COMPLETE_REGEX.containsMatchIn(payload)
                        val progress = PROGRESS_REGEX.find(payload)?.groupValues?.get(1)
                            ?.toIntOrNull()?.takeIf { it in 0..100 } ?: 0
                        val tag = TAG_REGEX.find(payload)?.groupValues?.get(1)
                        phase = BootstrapPhase(progress, tag, complete)
                    }
                    else -> throw IOException("Unexpected Tor control response")
                }
            }
        }
        if (!terminated) throw IOException("Unterminated Tor control response")
        phase
    }

    /** Recovery uses an owned deadline rather than the library's unbounded control command wait. */
    suspend fun halt(): Boolean = exchange(failureValue = false) { connection ->
        connection.output.write("SIGNAL HALT\r\n".toByteArray(Charsets.US_ASCII))
        connection.output.flush()
        readLine(connection.input) == "250 OK"
    }

    suspend fun controlAvailable(): Boolean = exchange(failureValue = false) { true }

    /** A query timeout is NOT evidence the daemon stopped; only an unavailable connect is. */
    suspend fun endpointClosed(): Boolean = exchange(failureValue = false, authenticate = false,
        ioResult = { connection, error -> connection.endpointUnavailable(error) }) { false }

    private suspend fun <T> exchange(
        failureValue: T,
        authenticate: Boolean = true,
        ioResult: (Connection, IOException) -> T = { _, _ -> failureValue },
        command: (Connection) -> T
    ): T {
        val connection = try { connectionFactory() } catch (_: IOException) { return failureValue }
        pending.add(connection)
        try {
            return TorIoDeadline.watch(connection, timeoutMs).use {
                withTimeoutOrNull(timeoutMs) {
                    coroutineScope {
                        suspendCancellableCoroutine<T> { continuation ->
                            continuation.invokeOnCancellation { runCatching { connection.close() } }
                            launch(Dispatchers.IO) {
                                try {
                                    connection.connect()
                                    if (authenticate) {
                                        connection.output.write("AUTHENTICATE\r\n".toByteArray(Charsets.US_ASCII))
                                        connection.output.flush()
                                        if (readLine(connection.input) != "250 OK") throw IOException("Tor control authentication failed")
                                    }
                                    continuation.resume(command(connection))
                                } catch (error: Exception) { continuation.resumeWithException(error) }
                            }
                        }
                    }
                } ?: failureValue
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IOException) {
            return ioResult(connection, error)
        } finally {
            pending.remove(connection)
            runCatching { connection.close() }
        }
    }

    companion object {
        private val COMPLETE_REGEX = Regex("(?:^|\\s)PROGRESS=100(?:\\s|$)")
        private val PROGRESS_REGEX = Regex("(?:^|\\s)PROGRESS=(\\d{1,3})(?:\\s|$)")
        private val TAG_REGEX = Regex("(?:^|\\s)TAG=([A-Za-z0-9_.-]+)(?:\\s|$)")
    }

    fun cancelPending() { pending.forEach { runCatching { it.close() } } }

    private fun readLine(input: InputStream): String {
        val bytes = java.io.ByteArrayOutputStream()
        while (bytes.size() < 4_096) {
            val next = input.read()
            if (next < 0) throw EOFException("Truncated Tor control response")
            if (next == 10) return bytes.toString(Charsets.US_ASCII.name()).removeSuffix("\r")
            bytes.write(next)
        }
        throw IOException("Tor control response exceeds limit")
    }
}
