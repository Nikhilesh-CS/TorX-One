package com.torxone.app.transport.privateServer

import com.torxone.app.identity.IdentityRepository
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class RelayHttpFailure(val code: Int) : Exception("Private server rejected request")

fun interface RelayHttp {
    suspend fun request(config: PrivateServerConfig, method: String, path: String, body: ByteArray): ByteArray
}

/** Exact certificate pin plus platform hostname verification. Redirects and proxy downgrade are forbidden. */
class PrivateRelayHttp(private val identity: IdentityRepository, private val socksPort: () -> Int, private val authorized: suspend (PrivateServerConfig) -> Boolean = { true }) : RelayHttp {
    private val active = ConcurrentHashMap.newKeySet<HttpsURLConnection>()
    private val pending = ConcurrentHashMap.newKeySet<Job>()
    fun cancelAll() { pending.forEach { it.cancel() }; active.forEach { it.disconnect() } }

    override suspend fun request(config: PrivateServerConfig, method: String, path: String, body: ByteArray): ByteArray {
        return coroutineScope {
            val owner = currentCoroutineContext().job
            pending.add(owner)
            try { perform(config, method, path, body) } finally { pending.remove(owner) }
        }
    }

    private suspend fun perform(config: PrivateServerConfig, method: String, path: String, body: ByteArray): ByteArray {
        config.validated()
        check(authorized(config))
        val local = identity.loadIdentity() ?: throw IllegalStateException("Identity unavailable")
        val time = (System.currentTimeMillis() / 1000).toString()
        val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val signature = identity.sign(PrivateRelayProtocol.canonical(config.serverId, method, path, time, nonce, body))
        currentCoroutineContext().ensureActive()
        check(authorized(config))
        val proxy = if (config.onion) {
            val port = socksPort()
            check(port in 1..65535) { "Tor is not ready" }
            Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))
        } else Proxy.NO_PROXY
        val connection = URL(config.endpoint + path).openConnection(proxy) as HttpsURLConnection
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException("Client trust unsupported")
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                if (chain.isEmpty() || PrivateRelayProtocol.digest(chain[0].encoded) != config.certificateSha256)
                    throw CertificateException("Server certificate pin mismatch")
                chain[0].checkValidity()
            }
        }
        connection.sslSocketFactory = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }.socketFactory
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = if (config.onion) 45_000 else 8_000
        connection.readTimeout = 8_000
        connection.requestMethod = method
        connection.setRequestProperty("X-TorX-Key", Base64.getEncoder().encodeToString(local.signingPublicKey))
        connection.setRequestProperty("X-TorX-Time", time)
        connection.setRequestProperty("X-TorX-Nonce", nonce)
        connection.setRequestProperty("X-TorX-Signature", Base64.getEncoder().encodeToString(signature))
        connection.setRequestProperty("Accept", "application/json")
        return coroutineScope {
            suspendCancellableCoroutine { continuation ->
                active.add(connection)
                continuation.invokeOnCancellation { connection.disconnect() }
                launch(Dispatchers.IO) {
                    try {
                        if (!continuation.isActive) return@launch
                        check(authorized(config))
                        ensureActive()
                        if (method == "POST") {
                            connection.doOutput = true
                            connection.setRequestProperty("Content-Type", "application/json")
                            connection.setFixedLengthStreamingMode(body.size)
                            connection.outputStream.use { it.write(body) }
                        }
                        val code = connection.responseCode
                        if (code !in 200..299) throw RelayHttpFailure(code)
                        require(connection.contentLengthLong <= PrivateRelayProtocol.MAX_RESPONSE)
                        val bytes = connection.inputStream.use { input ->
                            val output = ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                require(output.size() + count <= PrivateRelayProtocol.MAX_RESPONSE)
                                output.write(buffer, 0, count)
                            }
                            output.toByteArray()
                        }
                        if (continuation.isActive) continuation.resume(bytes)
                    } catch (error: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(error)
                    } finally { active.remove(connection); connection.disconnect() }
                }
            }
        }
    }
}
