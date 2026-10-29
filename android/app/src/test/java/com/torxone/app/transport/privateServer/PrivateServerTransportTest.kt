package com.torxone.app.transport.privateServer

import com.torxone.app.transport.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import java.io.IOException
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

@OptIn(ExperimentalCoroutinesApi::class)
class PrivateServerTransportTest {
    private val config = PrivateServerConfig("https://10.77.0.1:8443", "a".repeat(64), "b".repeat(64), true)
    private val mailbox = "c".repeat(64)
    private val now = 1_800_000_000_000L
    private val destination = TransportDestination("queue", relationshipId = "relationship")
    private fun message(bytes: ByteArray) = RelayMessage(PrivateRelayProtocol.digest(bytes), mailbox, now / 1000 + 600, Base64.getEncoder().encodeToString(bytes))
    private fun adapter(state: MutableStateFlow<PrivateServerConfig?>, http: RelayHttp, receive: suspend (ByteArray) -> Boolean = { true }, recipient: suspend (TransportDestination) -> String? = { mailbox }) =
        PrivateServerTransport(state, http, recipient, { mailbox }, receive, clock = { now })

    @Test fun disabledDefaultAndImportConfigCannotSupplyCredentialsOrDowngrade() {
        assertFalse(PrivateServerConfig(config.endpoint, config.serverId, config.certificateSha256).enabled)
        listOf("http://10.77.0.1:8443", "https://user@host", "https://host/path", "https://host?x=1", "https://host/#fragment", "https://bad.onion", "https://host:0").forEach {
            assertTrue(it, runCatching { config.copy(endpoint = it).validated() }.isFailure)
        }
        assertEquals(config, config.validated())
        assertTrue(runCatching { config.copy(certificateSha256 = "").validated() }.isFailure)
    }

    @Test fun canonicalRequestBindsExactBodyAndServerDomain() {
        val bytes = PrivateRelayProtocol.canonical(config.serverId, "GET", "/v1/messages", "1800000000", "0".repeat(32), byteArrayOf())
        assertEquals("TORX-RELAY-V1\n${config.serverId}\nGET\n/v1/messages\n1800000000\n${"0".repeat(32)}\ne3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", bytes.toString(Charsets.UTF_8))
        assertFalse(bytes.contentEquals(PrivateRelayProtocol.canonical("d".repeat(64), "GET", "/v1/messages", "1800000000", "0".repeat(32), byteArrayOf())))
        assertFalse(bytes.contentEquals(PrivateRelayProtocol.canonical(config.serverId, "GET", "/v1/messages", "1800000000", "0".repeat(32), byteArrayOf(1))))
    }

    @Test fun disabledOrUnknownContactNeverTouchesNetwork() = runTest {
        var calls = 0
        val state = MutableStateFlow<PrivateServerConfig?>(config.copy(enabled = false))
        val http = RelayHttp { _, _, _, _ -> calls++; byteArrayOf() }
        assertTrue(adapter(state, http).send(destination, byteArrayOf(1)) is TransportResult.Failed)
        state.value = config
        assertTrue(adapter(state, http, recipient = { null }).send(destination, byteArrayOf(1)) is TransportResult.Failed)
        assertEquals(0, calls)
    }

    @Test fun retriesKeepSameOpaqueBytesAndMailboxId() = runTest {
        val sent = mutableListOf<RelayMessage>()
        val transport = adapter(MutableStateFlow(config), RelayHttp { _, method, path, body ->
            assertEquals("POST", method); assertEquals("/v1/messages", path)
            sent += PrivateRelayProtocol.json.decodeFromString<RelayMessage>(body.toString(Charsets.UTF_8))
            "{}".toByteArray()
        })
        repeat(2) { assertTrue(transport.send(destination, byteArrayOf(1, 2, 3)) is TransportResult.Accepted) }
        assertEquals(sent[0].id, sent[1].id)
        assertArrayEquals(byteArrayOf(1, 2, 3), Base64.getDecoder().decode(sent[0].payload))
    }

    @Test fun mailboxAckRequiresSuccessfulLocalAuthenticationAndPersistence() = runTest {
        val good = message(byteArrayOf(1)); val bad = message(byteArrayOf(2))
        val requests = mutableListOf<Pair<String, ByteArray>>()
        val transport = adapter(MutableStateFlow(config), RelayHttp { _, _, path, body ->
            requests += path to body
            if (path == "/v1/messages") PrivateRelayProtocol.json.encodeToString(RelayBatch(listOf(bad, good))).toByteArray() else "{}".toByteArray()
        }, receive = { it[0] == 1.toByte() })
        transport.pollOnce(config)
        val ack = PrivateRelayProtocol.json.decodeFromString<RelayAck>(requests.single { it.first == "/v1/ack" }.second.toString(Charsets.UTF_8))
        assertEquals(listOf(good.id), ack.ids)
    }

    @Test fun crashBeforeCommitKeepsServerCopyAndRetriesReceive() = runTest {
        var fail = true; var acknowledgments = 0
        val transport = adapter(MutableStateFlow(config), RelayHttp { _, _, path, _ ->
            if (path == "/v1/ack") { acknowledgments++; "{}".toByteArray() }
            else PrivateRelayProtocol.json.encodeToString(RelayBatch(listOf(message(byteArrayOf(1))))).toByteArray()
        }, receive = { if (fail) throw IllegalStateException("transaction aborted") else true })
        transport.pollOnce(config); assertEquals(0, acknowledgments)
        fail = false
        transport.pollOnce(config); assertEquals(1, acknowledgments)
    }

    @Test fun wrongMailboxDigestAndExpiredMessagesNeverReachDispatcher() = runTest {
        var received = 0; var acks = 0
        val good = message(byteArrayOf(1))
        val transport = adapter(MutableStateFlow(config), RelayHttp { _, _, path, _ ->
            if (path == "/v1/ack") acks++
            PrivateRelayProtocol.json.encodeToString(RelayBatch(listOf(good.copy(recipient = "d".repeat(64)), good.copy(id = "e".repeat(64)), good.copy(expiresAt = now / 1000)))).toByteArray()
        }, receive = { received++; true })
        transport.pollOnce(config)
        assertEquals(0, received); assertEquals(0, acks)
    }

    @Test fun configChangeDuringFetchPreventsOldMailboxProcessing() = runTest {
        var received = 0
        val state = MutableStateFlow<PrivateServerConfig?>(config)
        val transport = adapter(state, RelayHttp { _, _, _, _ ->
            state.value = config.copy(enabled = false)
            PrivateRelayProtocol.json.encodeToString(RelayBatch(listOf(message(byteArrayOf(1))))).toByteArray()
        }, receive = { received++; true })
        transport.pollOnce(config)
        assertEquals(0, received)
    }

    @Test fun oversizedFrameRejectedBeforeNetworkAndAuthFailureVisible() = runTest {
        var count = 0
        val transport = adapter(MutableStateFlow(config), RelayHttp { _, _, _, _ -> count++; throw RelayHttpFailure(401) })
        assertTrue(transport.send(destination, ByteArray(PrivateRelayProtocol.MAX_PAYLOAD + 1)) is TransportResult.Failed)
        assertEquals(0, count)
        assertTrue(transport.send(destination, byteArrayOf(1)) is TransportResult.Failed)
        assertEquals(PrivateServerState.AUTHENTICATION_FAILED, transport.status.value.state)
    }

    @Test fun torRemainsFirstAndPrivateFallbackMustBeExplicitlyEnabled() = runTest {
        val order = mutableListOf<TransportType>()
        val tor = object : Transport {
            override val type = TransportType.TOR
            override fun availability() = MutableStateFlow<TransportAvailability>(TransportAvailability.Available)
            override suspend fun send(destination: TransportDestination, payload: ByteArray): TransportResult {
                order += type; return TransportResult.Failed(type, "offline")
            }
        }
        val relay = adapter(MutableStateFlow(config), RelayHttp { _, method, _, _ ->
            if (method == "GET") "{\"messages\":[]}".toByteArray()
            else { order += TransportType.PRIVATE_SERVER; "{}".toByteArray() }
        })
        relay.start(backgroundScope); runCurrent()
        val router = TransportRouter().apply { registerTransport(tor); registerTransport(relay) }
        assertEquals(TransportResult.Accepted(TransportType.PRIVATE_SERVER), router.send(destination, byteArrayOf(1)))
        assertEquals(listOf(TransportType.TOR, TransportType.PRIVATE_SERVER), order)
    }

    @Test fun authenticatedReachabilityWakesOutboxOnceAndHealthyPollsStayConnected() = runTest {
        var recovered = 0
        var polls = 0
        lateinit var transport: PrivateServerTransport
        transport = PrivateServerTransport(MutableStateFlow(config), RelayHttp { _, method, _, _ ->
            if (method == "GET") {
                if (polls++ > 0) assertEquals(PrivateServerState.CONNECTED, transport.status.value.state)
                "{\"messages\":[]}".toByteArray()
            } else "{}".toByteArray()
        }, { mailbox }, { mailbox }, { true }, clock = { now }, onConnectionRecovered = { recovered++ })
        transport.start(backgroundScope)
        runCurrent()
        assertEquals(1, recovered)
        repeat(2) {
            advanceTimeBy(2_000); runCurrent()
            assertTrue(transport.send(destination, byteArrayOf(1)) is TransportResult.Accepted)
        }
        assertEquals(3, polls)
        assertEquals(1, recovered)
    }

    @Test fun vmStartingAfterFailedPollWakesOutboxAndNetworkLossArmsRecoveryAgain() = runTest {
        var recovered = 0
        var online = false
        val transport = PrivateServerTransport(MutableStateFlow(config), RelayHttp { _, method, _, _ ->
            if (!online) throw IOException("VM unavailable")
            if (method == "GET") "{\"messages\":[]}".toByteArray() else "{}".toByteArray()
        }, { mailbox }, { mailbox }, { true }, clock = { now }, onConnectionRecovered = { recovered++ })
        transport.start(backgroundScope); runCurrent()
        assertEquals(0, recovered)
        assertEquals(PrivateServerState.SERVER_UNREACHABLE, transport.status.value.state)
        assertFalse(transport.prepareRoute(destination))
        online = true
        advanceTimeBy(10_000); runCurrent()
        assertEquals(1, recovered)
        assertTrue(transport.prepareRoute(destination))
        online = false
        assertTrue(transport.send(destination, byteArrayOf(1)) is TransportResult.Failed)
        assertFalse(transport.prepareRoute(destination))
        online = true
        advanceTimeBy(10_000); runCurrent()
        assertEquals(2, recovered)
        advanceTimeBy(10_000); runCurrent()
        assertEquals(2, recovered)
    }

    @Test fun rejectedOrRateLimitedSubmissionDoesNotRearmHealthyRecovery() = runTest {
        var recovered = 0
        var rejection = 400
        val transport = PrivateServerTransport(MutableStateFlow(config), RelayHttp { _, method, _, _ ->
            if (method == "POST") throw RelayHttpFailure(rejection)
            "{\"messages\":[]}".toByteArray()
        }, { mailbox }, { mailbox }, { true }, clock = { now }, onConnectionRecovered = { recovered++ })
        transport.start(backgroundScope); runCurrent()
        assertEquals(1, recovered)
        for (code in listOf(400, 429)) {
            rejection = code
            assertTrue(transport.send(destination, byteArrayOf(1)) is TransportResult.Failed)
            assertEquals(PrivateServerState.CONNECTED, transport.status.value.state)
            advanceTimeBy(10_000); runCurrent()
            assertEquals(1, recovered)
        }
    }

    @Test fun authenticationFailureRearmsRecoveryAfterEnrollmentIsFixed() = runTest {
        var recovered = 0
        val transport = PrivateServerTransport(MutableStateFlow(config), RelayHttp { _, method, _, _ ->
            if (method == "POST") throw RelayHttpFailure(401)
            "{\"messages\":[]}".toByteArray()
        }, { mailbox }, { mailbox }, { true }, clock = { now }, onConnectionRecovered = { recovered++ })
        transport.start(backgroundScope); runCurrent()
        assertEquals(1, recovered)
        transport.send(destination, byteArrayOf(1))
        assertEquals(PrivateServerState.AUTHENTICATION_FAILED, transport.status.value.state)
        advanceTimeBy(10_000); runCurrent()
        assertEquals(2, recovered)
    }

    @Test fun disableAndConfigChangeResetAuthenticatedReachability() = runTest {
        var recovered = 0
        val state = MutableStateFlow<PrivateServerConfig?>(config)
        val transport = PrivateServerTransport(state, RelayHttp { _, _, _, _ -> "{\"messages\":[]}".toByteArray() },
            { mailbox }, { mailbox }, { true }, clock = { now }, onConnectionRecovered = { recovered++ })
        transport.start(backgroundScope); runCurrent()
        assertEquals(1, recovered)
        state.value = config.copy(enabled = false); runCurrent()
        assertEquals(PrivateServerState.DISCONNECTED, transport.status.value.state)
        state.value = config; runCurrent()
        assertEquals(2, recovered)
        state.value = config.copy(serverId = "d".repeat(64)); runCurrent()
        assertEquals(3, recovered)
    }

    @Test fun expiredScreenUnlockDoesNotStopPollingReceivingOrQueuedSends() = runTest {
        var backgroundAt = 0L
        var polls = 0
        var received = 0
        var acks = 0
        val payload = byteArrayOf(7, 8, 9)
        val transport = adapter(MutableStateFlow(config), RelayHttp { _, method, path, _ ->
            when {
                path == "/v1/ack" -> { acks++; "{}".toByteArray() }
                method == "GET" -> {
                    polls++
                    PrivateRelayProtocol.json.encodeToString(RelayBatch(
                        if (backgroundAt > 0) listOf(message(payload)) else emptyList())).toByteArray()
                }
                else -> "{}".toByteArray()
            }
        }, receive = { assertArrayEquals(payload, it); received++; true })
        transport.start(backgroundScope); runCurrent()
        assertEquals(PrivateServerState.CONNECTED, transport.status.value.state)
        backgroundAt = 1L
        advanceTimeBy(60_001); runCurrent()
        assertFalse(com.torxone.app.profile.AppUnlockPolicy.isAuthorized(true, backgroundAt, 30_000, testScheduler.currentTime))
        assertTrue(polls > 1)
        assertTrue(received > 0)
        assertEquals(received, acks)
        assertEquals(PrivateServerState.CONNECTED, transport.status.value.state)
        assertTrue(transport.prepareRoute(destination))
        assertTrue(transport.send(destination, payload) is TransportResult.Accepted)
    }

    @Test fun slowOnionProbeCanWarmCircuitWithoutExtendingForegroundSendDeadline() = runTest {
        val onion = config.copy(endpoint = "https://" + "a".repeat(56) + ".onion")
        val transport = PrivateServerTransport(MutableStateFlow(onion), RelayHttp { _, method, _, _ ->
            kotlinx.coroutines.delay(20_000)
            if (method == "GET") "{\"messages\":[]}".toByteArray() else "{}".toByteArray()
        }, { mailbox }, { mailbox }, { true }, clock = { now })
        transport.start(backgroundScope); runCurrent()
        advanceTimeBy(20_001); runCurrent()
        assertEquals(PrivateServerState.CONNECTED, transport.status.value.state)
        val before = testScheduler.currentTime
        assertTrue(transport.send(destination, byteArrayOf(1)) is TransportResult.Failed)
        assertEquals(18_000, testScheduler.currentTime - before)
        assertEquals("Server connection timed out; retrying automatically", transport.status.value.failure)
    }


    @Test fun slowOnionMailboxDoesNotBlockOutgoingSubmission() = runTest {
        val onion = config.copy(endpoint = "https://" + "a".repeat(56) + ".onion")
        val mailboxGate = CompletableDeferred<Unit>()
        var posted: ByteArray? = null
        val transport = adapter(MutableStateFlow(onion), RelayHttp { _, method, _, body ->
            if (method == "GET") { mailboxGate.await(); "{\"messages\":[]}".toByteArray() }
            else { posted = body; "{}".toByteArray() }
        })
        val poll = backgroundScope.async { transport.pollOnce(onion) }
        runCurrent()
        val send = backgroundScope.async { transport.send(destination, byteArrayOf(1, 2)) }
        runCurrent()
        assertTrue("Submission waited behind the mailbox connection", send.isCompleted)
        assertTrue(send.await() is TransportResult.Accepted)
        assertNotNull(posted)
        assertFalse(poll.isCompleted)
        mailboxGate.complete(Unit); runCurrent()
        assertTrue(poll.isCompleted)
    }

    @Test fun outgoingBacklogCannotBlockMailboxCommitAndAcknowledgment() = runTest {
        val sendGate = CompletableDeferred<Unit>()
        var active = 0; var maximum = 0; var acks = 0; var received = 0
        val transport = adapter(MutableStateFlow(config), RelayHttp { _, method, path, _ ->
            when {
                method == "GET" -> PrivateRelayProtocol.json.encodeToString(RelayBatch(listOf(message(byteArrayOf(7))))).toByteArray()
                path == "/v1/ack" -> { acks++; "{}".toByteArray() }
                else -> {
                    active++; maximum = maxOf(maximum, active)
                    try { sendGate.await(); "{}".toByteArray() } finally { active-- }
                }
            }
        }, receive = { received++; true })
        val sends = List(8) { backgroundScope.async { transport.send(destination, byteArrayOf(it.toByte())) } }
        runCurrent()
        val poll = backgroundScope.async { transport.pollOnce(config) }
        runCurrent()
        assertTrue("Outgoing backlog blocked incoming mailbox commit", poll.isCompleted)
        assertEquals(1, received); assertEquals(1, acks)
        assertEquals(4, maximum)
        sendGate.complete(Unit); runCurrent()
        sends.forEach { assertTrue(it.await() is TransportResult.Accepted) }
        assertTrue(maximum <= 4)
    }

    @Test fun routerTimeoutCancelsOnlyItsOwnSubmissionNotMailboxOrOtherSends() = runTest {
        val mailboxGate = CompletableDeferred<Unit>()
        var gets = 0; var globalAborts = 0
        val runningHttp = mutableSetOf<Job>()
        val transport = PrivateServerTransport(MutableStateFlow(config), RelayHttp { _, method, _, _ ->
            val owner = currentCoroutineContext().job
            runningHttp += owner
            try {
                if (method == "GET") {
                    if (gets++ > 0) mailboxGate.await()
                    "{\"messages\":[]}".toByteArray()
                } else awaitCancellation()
            } finally { runningHttp -= owner }
        }, { mailbox }, { mailbox }, { true }, abort = {
            globalAborts++
            runningHttp.toList().forEach { it.cancel() }
        }, clock = { now })
        transport.start(backgroundScope); runCurrent()
        val initialAborts = globalAborts
        val mailboxPoll = backgroundScope.async { transport.pollOnce(config) }
        runCurrent()
        val otherSend = backgroundScope.async { transport.send(destination.copy(relationshipId = "other"), byteArrayOf(2)) }
        runCurrent()
        val router = TransportRouter(fallbackAttemptMs = 1_000).apply {
            preferPrivateServer = true; registerTransport(transport)
        }
        val send = backgroundScope.async { router.send(destination, byteArrayOf(1)) }
        runCurrent(); advanceTimeBy(1_001); runCurrent()
        assertTrue(send.await() is TransportResult.Failed)
        assertEquals("One router timeout globally aborted unrelated relay requests", initialAborts, globalAborts)
        assertTrue(mailboxPoll.isActive)
        assertTrue(otherSend.isActive)
        otherSend.cancel()
        mailboxGate.complete(Unit); runCurrent()
        assertTrue(mailboxPoll.isCompleted)
    }


    @Test fun agentEphemeralTrafficUsesLiveTransportAndNeverConsumesPrivateMailboxCapacity() = runTest {
        var relayPosts = 0
        val relay = adapter(MutableStateFlow(config), RelayHttp { _, method, _, _ ->
            if (method == "GET") "{\"messages\":[]}".toByteArray()
            else { relayPosts++; "{}".toByteArray() }
        })
        relay.start(backgroundScope); runCurrent()
        var routed: TransportDestination? = null
        var received: ByteArray? = null
        val tor = object : Transport, AddressableTransport {
            override val type = TransportType.TOR
            override fun availability() = MutableStateFlow<TransportAvailability>(TransportAvailability.Available)
            override fun canRoute(destination: TransportDestination) = true
            override suspend fun send(destination: TransportDestination, payload: ByteArray): TransportResult {
                routed = destination; received = payload; return TransportResult.Accepted(type)
            }
        }
        val router = TransportRouter().apply { preferPrivateServer = true; registerTransport(relay); registerTransport(tor) }
        val store = com.torxone.app.agent.EndToEndPipelineTest.InMemoryOutboxStore()
        val agent = com.torxone.app.agent.TorXAgent(router, store,
            coroutineDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
        try {
            val cipher = byteArrayOf(1, 2, 3)
            val item = com.torxone.app.agent.DeliveryItem(logicalMessageId = "ephemeral-test",
                conversationId = "conversation", connectionId = "connection", queueAddress = "queue",
                ciphertext = cipher, queueAuthenticator = ByteArray(32) { 7 }, relationshipId = "relationship")
            assertEquals(TransportResult.Accepted(TransportType.TOR), agent.sendEphemeral(item))
            assertTrue(routed!!.ephemeral)
            assertArrayEquals(cipher, com.torxone.app.protocol.ProtocolCodec.decodeTransportEnvelope(received!!).opaqueCiphertext)
            assertTrue(store.items.isEmpty())
            assertEquals(0, relayPosts)
            assertFalse(relay.prepareRoute(routed!!))
            assertTrue(relay.send(routed!!, received!!) is TransportResult.Failed)
            assertEquals(0, relayPosts)
            // Non-sequenced durable controls still need the authenticated mailbox.
            assertTrue(relay.send(destination, byteArrayOf(4)) is TransportResult.Accepted)
            assertEquals(1, relayPosts)
        } finally { agent.stop() }
    }

    @Test fun connectionErrorsExposeSafeDiagnosticCategories() = runTest {
        for ((error, expected) in listOf(
            java.net.SocketTimeoutException("private details") to "timed out",
            javax.net.ssl.SSLHandshakeException("private details") to "TLS verification failed",
            java.net.UnknownHostException("private details") to "could not be resolved",
            IllegalStateException("Tor is not ready") to "Tor is not ready"
        )) {
            val transport = adapter(MutableStateFlow(config), RelayHttp { _, _, _, _ -> throw error })
            transport.send(destination, byteArrayOf(1))
            assertTrue(transport.status.value.failure.orEmpty().contains(expected))
            assertFalse(transport.status.value.failure.orEmpty().contains("private details"))
        }
    }

}
