package com.torxone.app.transport.privateServer

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI
import java.security.MessageDigest
import java.util.Base64

@Serializable
data class PrivateServerConfig(
    val endpoint: String,
    val serverId: String,
    val certificateSha256: String,
    val enabled: Boolean = false
) {
    fun validated(): PrivateServerConfig {
        require(endpoint.length <= 512)
        val uri = URI(endpoint)
        require(uri.scheme == "https" && !uri.host.isNullOrBlank()) { "Use an HTTPS server address" }
        require(uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null && uri.rawPath.isNullOrEmpty()) {
            "Use only https://host:port with no path, credentials or query"
        }
        require(uri.port == -1 || uri.port in 1..65535)
        require(PrivateRelayProtocol.isDigest(serverId) && PrivateRelayProtocol.isDigest(certificateSha256)) {
            "Server ID and certificate pin must be 64 lowercase hexadecimal characters"
        }
        if (uri.host.endsWith(".onion", ignoreCase = true))
            require(uri.host.matches(Regex("[a-z2-7]{56}\\.onion"))) { "Use a v3 onion address" }
        return this
    }
    val onion: Boolean get() = URI(endpoint).host.endsWith(".onion")
}

@Serializable data class RelayMessage(val id: String, val recipient: String, val expiresAt: Long, val payload: String)
@Serializable data class RelayBatch(val messages: List<RelayMessage>)
@Serializable data class RelayAck(val ids: List<String>)

object PrivateRelayProtocol {
    // Migrate only this operator's retired bundled route, preserving explicit opt-outs.
    // Custom servers and malformed saved preferences must never switch operators.
    fun initialConfiguration(savedText: String?, bundledText: () -> String): PrivateServerConfig {
        if (savedText == null) return json.decodeFromString<PrivateServerConfig>(bundledText()).validated()
        val saved = json.decodeFromString<PrivateServerConfig>(savedText).validated()
        val legacyDefault = saved.endpoint == "https://snl45l5cxcegtyl5igopykgmup6eljtlu5x5mmvzxrjucb2z3rij5mad.onion" &&
            saved.serverId == "b7be4e3f439e24a242f946ac2e2993ca800ac8b917779bc6d9c33f0d96c165b9" &&
            saved.certificateSha256 == "0b25576004b9535c98b4d8c02a10e1497b393028f2be91345c75e97ee5ae100f"
        if (!legacyDefault) return saved
        val release = json.decodeFromString<PrivateServerConfig>(bundledText()).validated()
        require(release.serverId == saved.serverId && !release.onion) { "Invalid default server migration" }
        return release.copy(enabled = saved.enabled)
    }
    const val MAX_PAYLOAD = 64 * 1024
    const val MAX_RESPONSE = 16 * (MAX_PAYLOAD * 4 / 3 + 1024) + 1024
    val json = Json { ignoreUnknownKeys = false; encodeDefaults = true }
    fun isDigest(value: String) = value.matches(Regex("[0-9a-f]{64}"))
    fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    fun mailbox(publicKey: ByteArray): String { require(publicKey.size == 32); return digest(publicKey) }
    fun canonical(serverId: String, method: String, path: String, time: String, nonce: String, body: ByteArray): ByteArray {
        require(isDigest(serverId) && method in setOf("GET", "POST"))
        require(path in setOf("/v1/health", "/v1/messages", "/v1/ack"))
        require(time.matches(Regex("[0-9]{1,12}")) && nonce.matches(Regex("[0-9a-f]{32}")))
        return "TORX-RELAY-V1\n$serverId\n$method\n$path\n$time\n$nonce\n${digest(body)}".toByteArray(Charsets.UTF_8)
    }
    fun decode(message: RelayMessage, mailbox: String, nowSeconds: Long): ByteArray {
        require(message.recipient == mailbox && isDigest(message.id))
        require(message.expiresAt > nowSeconds && message.payload.length <= (MAX_PAYLOAD + 2) / 3 * 4)
        val bytes = Base64.getDecoder().decode(message.payload)
        require(bytes.isNotEmpty() && bytes.size <= MAX_PAYLOAD && digest(bytes) == message.id)
        return bytes
    }
}
