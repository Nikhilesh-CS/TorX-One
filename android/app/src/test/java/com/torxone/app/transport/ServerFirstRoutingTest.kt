package com.torxone.app.transport

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ServerFirstRoutingTest {
    private val destination = TransportDestination("queue", relationshipId = "paired")
    private val payload = byteArrayOf(9, 7, 5)
    private class Stub(override val type: TransportType) : Transport, AddressableTransport {
        var ready = true
        var accepts = true
        var sends = 0
        var bytes: ByteArray? = null
        override fun availability() = MutableStateFlow<TransportAvailability>(TransportAvailability.Available)
        override fun canRoute(destination: TransportDestination) = ready
        override suspend fun prepareRoute(destination: TransportDestination) = ready
        override suspend fun send(destination: TransportDestination, payload: ByteArray): TransportResult {
            sends++; bytes = payload
            return if (accepts) TransportResult.Accepted(type) else TransportResult.Failed(type, "offline")
        }
    }
    @Test fun serverFirstThenTorThenRecoveredServerPreservesEnvelope() = runTest {
        val router = TransportRouter().apply { preferPrivateServer = true }
        val server = Stub(TransportType.PRIVATE_SERVER); val tor = Stub(TransportType.TOR)
        router.registerTransport(server); router.registerTransport(tor)
        assertEquals(TransportResult.Accepted(server.type), router.send(destination, payload))
        assertEquals(0, tor.sends)
        server.accepts = false
        assertEquals(TransportResult.Accepted(tor.type), router.send(destination, payload))
        assertSame(payload, server.bytes); assertSame(payload, tor.bytes)
        server.ready = false
        assertEquals(TransportResult.Accepted(tor.type), router.send(destination, payload))
        assertEquals(2, server.sends)
        server.ready = true; server.accepts = true
        assertEquals(TransportResult.Accepted(server.type), router.send(destination, payload))
        assertEquals(2, tor.sends)
    }
    @Test fun offlineServerAndTorAutomaticallyUseAnotherRelay() = runTest {
        val router = TransportRouter().apply { preferPrivateServer = true }
        val server = Stub(TransportType.PRIVATE_SERVER).apply { ready = false }
        val tor = Stub(TransportType.TOR).apply { accepts = false }
        val relay = Stub(TransportType.RELAY)
        listOf(server,tor,relay).forEach(router::registerTransport)
        assertEquals(TransportResult.Accepted(relay.type), router.send(destination,payload))
        assertEquals(0, server.sends);assertSame(payload,relay.bytes)
        relay.accepts = false
        assertTrue(router.send(destination,payload) is TransportResult.Failed)
    }
    @Test fun oldTorFirstPolicyRemainsAvailableWithoutServerPolicy() = runTest {
        val router = TransportRouter()
        val server = Stub(TransportType.PRIVATE_SERVER);val tor = Stub(TransportType.TOR)
        listOf(server,tor).forEach(router::registerTransport)
        assertEquals(TransportResult.Accepted(tor.type),router.send(destination,payload))
        assertEquals(0,server.sends)
    }
}
