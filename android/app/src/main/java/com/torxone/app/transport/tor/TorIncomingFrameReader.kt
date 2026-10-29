package com.torxone.app.transport.tor

import java.io.DataInputStream
import java.io.PushbackInputStream
import java.net.Socket

/** First-frame admission and incomplete frame reads have absolute, socket-closing deadlines. */
internal class TorIncomingFrameReader(
    private val socket: Socket,
    private val stream: PushbackInputStream,
    private val frameTimeoutMs: Long,
    private val keepAliveMinimumMs: Long = 5_000
) {
    private val input = DataInputStream(stream)
    init { require(keepAliveMinimumMs > 0) }
    private var receivedFrame = false
    private var keepAliveAllowed = false
    private var lastKeepAliveAt: Long? = null

    // Only the endpoint manager calls this after the envelope was accepted and admission authenticated.
    fun enableKeepAlive() { check(receivedFrame); keepAliveAllowed = true }

    fun readFrame(): ByteArray? {
        if (receivedFrame) {
            // Between complete frames, SO_TIMEOUT provides the longer persistent-stream idle budget.
            val first = stream.read()
            if (first < 0) return null
            stream.unread(first)
        }
        val payload = TorIoDeadline.watch(socket, frameTimeoutMs).use { TorStreamFraming.readFrame(input, keepAliveAllowed) }
        if (payload != null && payload.isEmpty()) {
            val now = System.nanoTime() / 1_000_000
            require(lastKeepAliveAt?.let { now - it >= keepAliveMinimumMs } != false) { "Tor maintenance rate exceeded" }
            lastKeepAliveAt = now
        }
        if (payload != null && payload.isNotEmpty()) receivedFrame = true
        return payload
    }
}
