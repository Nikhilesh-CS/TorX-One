package com.torxone.app.transport.privateServer

import com.torxone.app.identity.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.encodeToString
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.Base64

class PrivateRelayInteropTest {
    private class TestIdentity(seed: Byte, val beforeSign: suspend () -> Unit = {}) : IdentityRepository {
        val key = ByteArray(32) { seed }
        val identity = TorXIdentity(signingPublicKey = Ed25519PrivateKeyParameters(key, 0).generatePublicKey().encoded,
            signingPrivateKey = key, encryptionPublicKey = ByteArray(32), encryptionPrivateKey = ByteArray(32), displayName = "Disposable test identity")
        override val identityState = MutableStateFlow<IdentityState>(IdentityState.Ready(identity))
        override suspend fun createIdentity(displayName: String) = identity
        override suspend fun loadIdentity() = identity
        override suspend fun sign(data: ByteArray): ByteArray { beforeSign(); return IdentityCrypto.signEd25519(key, data) }
        override suspend fun createContactInvite(): ContactInviteV1 = error("Not used")
        override suspend fun getPendingInviteEphemeralPrivateKey(inviteId: String): ByteArray? = null
    }

    @Test fun disableWhileSigningCancelsBeforeConnectionExists() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val http = PrivateRelayHttp(TestIdentity(1) { started.complete(Unit); gate.await() }, { 0 })
        val config = PrivateServerConfig("https://localhost:1", "a".repeat(64), "b".repeat(64), true)
        val request = async { http.request(config, "GET", "/v1/health", byteArrayOf()) }
        started.await()
        http.cancelAll()
        gate.complete(Unit)
        assertTrue(runCatching { request.await() }.exceptionOrNull() is CancellationException)
    }

    /** Opt-in local integration: never contacts a real service without explicit environment configuration. */
    @Test fun kotlinClientTalksToGoRelayUsingExistingEd25519Identity() = runBlocking {
        val endpoint = System.getenv("TORX_RELAY_TEST_ENDPOINT")
        val pin = System.getenv("TORX_RELAY_TEST_PIN")
        assumeTrue("Disposable local Go fixture not configured", endpoint != null && pin != null)
        require(endpoint == "https://localhost:18444")
        val config = PrivateServerConfig(endpoint, "a".repeat(64), pin, true)
        val sender = TestIdentity(1); val receiver = TestIdentity(2)
        val a = PrivateRelayHttp(sender, { 0 }); val b = PrivateRelayHttp(receiver, { 0 })
        val fixture: Process? = System.getenv("TORX_RELAY_TEST_BINARY")?.let { binary ->
            val fixtureConfig = requireNotNull(System.getenv("TORX_RELAY_TEST_CONFIG"))
            ProcessBuilder(binary, "-config", fixtureConfig)
                .redirectOutput(java.io.File.createTempFile("torx-relay-test-", ".log").apply { deleteOnExit() })
                .redirectErrorStream(true).start()
        }
        try {
        if (fixture != null) withTimeout(10_000) {
            while (true) {
                try { a.request(config, "GET", "/v1/health", byteArrayOf()); break }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { check(fixture.isAlive) { "Disposable relay did not start" }; delay(100) }
            }
        }
        val payload = ("opaque-fixture-" + java.util.UUID.randomUUID()).toByteArray()
        val message = RelayMessage(PrivateRelayProtocol.digest(payload), PrivateRelayProtocol.mailbox(receiver.identity.signingPublicKey),
            System.currentTimeMillis() / 1000 + 86_400, Base64.getEncoder().encodeToString(payload))
        suspend fun post(value: RelayMessage) = a.request(config, "POST", "/v1/messages", PrivateRelayProtocol.json.encodeToString(value).toByteArray())
        post(message)
        post(message.copy(expiresAt = message.expiresAt + 30))
        val batch = PrivateRelayProtocol.json.decodeFromString<RelayBatch>(b.request(config, "GET", "/v1/messages", byteArrayOf()).toString(Charsets.UTF_8))
        assertArrayEquals(payload, PrivateRelayProtocol.decode(batch.messages.single { it.id == message.id }, message.recipient, System.currentTimeMillis() / 1000))
        b.request(config, "POST", "/v1/ack", PrivateRelayProtocol.json.encodeToString(RelayAck(listOf(message.id))).toByteArray())
        post(message.copy(expiresAt = message.expiresAt + 60))
        val after = PrivateRelayProtocol.json.decodeFromString<RelayBatch>(b.request(config, "GET", "/v1/messages", byteArrayOf()).toString(Charsets.UTF_8))
        assertTrue(after.messages.none { it.id == message.id })
        assertTrue(runCatching { a.request(config.copy(certificateSha256 = "0".repeat(64)), "GET", "/v1/health", byteArrayOf()) }.isFailure)
        val wrongDomain = runCatching { a.request(config.copy(serverId = "b".repeat(64)), "GET", "/v1/health", byteArrayOf()) }.exceptionOrNull()
        assertTrue(wrongDomain is RelayHttpFailure && wrongDomain.code == 401)
        } finally {
            fixture?.destroy()
            if (fixture != null && !fixture.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) fixture.destroyForcibly()
        }
    }
}
