package com.torxone.app.transport.privateServer

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString

/** Config contains public trust anchors only. Existing identity private keys never leave their repository. */
class PrivateServerPreferences(private val context: Context) {
    private val prefs = EncryptedSharedPreferences.create(context, "torx_private_server",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
    private val mutable = MutableStateFlow(read())
    val config = mutable.asStateFlow()
    private fun read(): PrivateServerConfig? = runCatching {
        PrivateRelayProtocol.initialConfiguration(prefs.getString("config", null)) {
            context.assets.open("torx-server.json").bufferedReader().use { it.readText() }
        }
    }.getOrNull()
    @Synchronized fun save(config: PrivateServerConfig) {
        config.validated()
        check(prefs.edit().putString("config", PrivateRelayProtocol.json.encodeToString(config)).commit()) { "Configuration was not saved" }
        mutable.value = config
    }
    fun import(text: String) {
        require(text.length <= 4096) { "Configuration is too large" }
        // Import can never silently enable routing, even if a supplied file says enabled=true.
        save(PrivateRelayProtocol.json.decodeFromString<PrivateServerConfig>(text).validated().copy(enabled = false))
    }
    var lastSuccess: Long
        get() = prefs.getLong("last_success", 0)
        set(value) { prefs.edit().putLong("last_success", value).apply() }
}
