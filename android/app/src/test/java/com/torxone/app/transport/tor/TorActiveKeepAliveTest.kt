package com.torxone.app.transport.tor

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.PushbackInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class TorActiveKeepAliveTest {
    private val onion = "a".repeat(56) + ".onion"

    @Test fun activePeerStaysReusablePastIdleBudgetAndInactivePeerExpires() = runBlocking {
        val listener = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val sockets = AtomicInteger(); val pings = AtomicInteger()
        val first = CompletableDeferred<Unit>(); val finalPayload = CompletableDeferred<ByteArray>()
        val manager = TorPeerConnectionManager(socketFactory = { sockets.incrementAndGet(); Socket() },
            connectSocket = { socket, _ -> socket.connect(InetSocketAddress("127.0.0.1", listener.localPort), 1_000) },
            idleMs = 1_500, keepAliveEnabled = true, keepAliveIntervalMs = 100,
            keepAliveTimeoutMs = 1_000, keepAliveNegotiationMs = 1_000)
        val receiver = async(Dispatchers.IO) {
            listener.accept().use { socket ->
                socket.soTimeout = 5_000
                val stream = PushbackInputStream(socket.getInputStream(), 4)
                assertEquals(onion, TorStreamFraming.readHeader(DataInputStream(stream)))
                val frames = TorIncomingFrameReader(socket, stream, 1_000, keepAliveMinimumMs = 10)
                assertArrayEquals(byteArrayOf(1), frames.readFrame())
                // Represents promotion after the real endpoint's HMAC/AEAD and relationship checks.
                frames.enableKeepAlive()
                val replies = DataOutputStream(socket.getOutputStream())
                replies.writeInt(TorStreamFraming.KEEPALIVE_CAPABILITY); replies.flush(); first.complete(Unit)
                while (true) {
                    val frame = frames.readFrame() ?: break
                    if (frame.isEmpty()) {
                        pings.incrementAndGet(); replies.writeInt(TorStreamFraming.KEEPALIVE_PONG); replies.flush()
                    } else finalPayload.complete(frame)
                }
            }
        }
        try {
            manager.setUserActive(true)
            manager.send("peer", TorRoute(onion), 9050, onion, byteArrayOf(1))
            withTimeout(5_000) { first.await() }
            delay(3_200) // More than twice the normal idle budget, without any chat-message writes.
            manager.send("peer", TorRoute(onion), 9050, onion, byteArrayOf(2))
            assertEquals(1, sockets.get()); assertTrue(pings.get() >= 2)
            assertArrayEquals(byteArrayOf(2), withTimeout(5_000) { finalPayload.await() })
            manager.setUserActive(false)
            withTimeout(5_000) { receiver.await() }
            assertEquals(0, manager.retainedLaneCount())
        } finally { manager.closeAll(); listener.close(); receiver.cancelAndJoin() }
    }

    @Test fun legacyPeerGetsNoHeartbeatAndNegotiationTimeoutDoesNotCloseItsSocket() = runBlocking {
        val listener = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")); val sockets = AtomicInteger()
        val manager = TorPeerConnectionManager(socketFactory = { sockets.incrementAndGet(); Socket() },
            connectSocket = { socket, _ -> socket.connect(InetSocketAddress("127.0.0.1", listener.localPort), 1_000) },
            idleMs = 2_000, keepAliveEnabled = true, keepAliveIntervalMs = 50,
            keepAliveTimeoutMs = 500, keepAliveNegotiationMs = 200)
        val received = async(Dispatchers.IO) {
            listener.accept().use { socket ->
                socket.soTimeout = 3_000
                val input = DataInputStream(socket.getInputStream()); TorStreamFraming.readHeader(input)
                // The legacy decoder rejects zero-length frames, so this proves no unnegotiated ping is sent.
                listOf(TorStreamFraming.readFrame(input)!!.single(), TorStreamFraming.readFrame(input)!!.single())
            }
        }
        try {
            manager.setUserActive(true); manager.send("peer", TorRoute(onion), 9050, onion, byteArrayOf(1))
            delay(500)
            manager.send("peer", TorRoute(onion), 9050, onion, byteArrayOf(2))
            assertEquals(listOf(1.toByte(), 2.toByte()), withTimeout(5_000) { received.await() })
            assertEquals(1, sockets.get())
        } finally { manager.closeAll(); listener.close(); received.cancelAndJoin() }
    }

    @Test fun missingPongRetiresTheOwnedStreamBeforeItsNormalIdleDeadline() = runBlocking {
        val listener = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val manager = TorPeerConnectionManager(socketFactory = { Socket() },
            connectSocket = { socket, _ -> socket.connect(InetSocketAddress("127.0.0.1", listener.localPort), 1_000) },
            idleMs = 5_000, keepAliveEnabled = true, keepAliveIntervalMs = 100,
            keepAliveTimeoutMs = 500, keepAliveNegotiationMs = 1_000)
        val receiver = async(Dispatchers.IO) {
            listener.accept().use { socket ->
                socket.soTimeout = 3_000
                val input = DataInputStream(socket.getInputStream()); TorStreamFraming.readHeader(input)
                assertArrayEquals(byteArrayOf(1), TorStreamFraming.readFrame(input))
                DataOutputStream(socket.getOutputStream()).apply { writeInt(TorStreamFraming.KEEPALIVE_CAPABILITY); flush() }
                assertTrue(TorStreamFraming.readFrame(input, allowKeepAlive = true)!!.isEmpty())
                assertEquals(-1, input.read()) // No PONG: the sender must close this exact socket.
            }
        }
        try {
            manager.setUserActive(true); manager.send("peer", TorRoute(onion), 9050, onion, byteArrayOf(1))
            withTimeout(4_000) { receiver.await() }
            assertEquals(0, manager.retainedLaneCount())
        } finally { manager.closeAll(); listener.close(); receiver.cancelAndJoin() }
    }

    @Test fun keepaliveRequiresAcceptedFrameAndCannotRefreshUnauthenticatedAdmission() {
        val listener = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        Socket("127.0.0.1", listener.localPort).use { sender -> listener.accept().use { receiver ->
            val output = DataOutputStream(sender.getOutputStream())
            val frames = TorIncomingFrameReader(receiver, PushbackInputStream(receiver.getInputStream(), 4), 1_000)
            assertTrue(runCatching { frames.enableKeepAlive() }.isFailure)
            TorStreamFraming.writeKeepAlive(output)
            assertTrue(runCatching { frames.readFrame() }.isFailure)
            val admission = TorListenerAdmission(); val ticket = admission.start()
            assertTrue(admission.register(ticket, receiver)); assertNull(admission.authenticatedRelationship(ticket, receiver))
            assertTrue(admission.authenticate(ticket, receiver, "peer")); assertEquals("peer", admission.authenticatedRelationship(ticket, receiver))
            admission.release(receiver); assertNull(admission.authenticatedRelationship(ticket, receiver))
        } }
        listener.close()
    }

    @Test fun authenticatedHeartbeatFloodCannotOccupyAnUnboundedReaderLoop() {
        val listener = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        try { Socket("127.0.0.1", listener.localPort).use { sender -> listener.accept().use { receiver ->
            val output = DataOutputStream(sender.getOutputStream())
            val frames = TorIncomingFrameReader(receiver, PushbackInputStream(receiver.getInputStream(), 4), 1_000)
            TorStreamFraming.writeFrame(output, byteArrayOf(1)); assertArrayEquals(byteArrayOf(1), frames.readFrame())
            frames.enableKeepAlive()
            TorStreamFraming.writeKeepAlive(output); assertTrue(frames.readFrame()!!.isEmpty())
            TorStreamFraming.writeKeepAlive(output); assertTrue(runCatching { frames.readFrame() }.isFailure)
        } } } finally { listener.close() }
    }
}
