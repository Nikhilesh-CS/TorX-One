package com.torxone.app.transport.privateServer

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.torxone.app.TorXOneApplication
import com.torxone.app.ui.theme.TorXOneTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Base64
import java.util.Date

/** Internal settings entry; opening it never bypasses the existing app lock. */
class PrivateServerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val app = application as TorXOneApplication

        val prefs = runCatching { app.privateServerPreferences }.getOrNull()
        val transport = runCatching { app.privateServerTransport }.getOrNull()
        if (prefs == null || transport == null) { finish(); return }
        lifecycleScope.launch {
            if (app.settingsRepository.isAppLockedNow()) { finish(); return@launch }
            setContent {
                val themeMode by app.settingsRepository.themeMode.collectAsState(initial = "SYSTEM")
                val themeSource by app.settingsRepository.themeSource.collectAsState(initial = "TORX")
                val accentId by app.settingsRepository.accentId.collectAsState(initial = "SAGE")
                val fontSize by app.settingsRepository.fontSize.collectAsState(initial = "MEDIUM")
                val dark = when (themeMode) {
                    "DARK" -> true
                    "LIGHT" -> false
                    else -> isSystemInDarkTheme()
                }
                TorXOneTheme(
                    darkTheme = dark,
                    dynamicColor = themeSource == "SYSTEM",
                    accentId = accentId,
                    fontSize = fontSize
                ) {
                    PrivateServerSettings(app, prefs, transport) { finish() }
                }
            }
        }
    }
    override fun onResume() {
        super.onResume()
        lifecycleScope.launch {
            if ((application as TorXOneApplication).settingsRepository.isAppLockedNow()) finish()
        }
    }
}

@Composable
private fun PrivateServerSettings(app: TorXOneApplication, prefs: PrivateServerPreferences, transport: PrivateServerTransport, back: () -> Unit) {
    val config by prefs.config.collectAsState()
    val status by transport.status.collectAsState()
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var publicKey by remember { mutableStateOf("") }
    var enableConsent by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        publicKey = app.identityRepository.loadIdentity()?.signingPublicKey?.let { Base64.getEncoder().encodeToString(it) }.orEmpty()
    }
    fun saveEnabled(enabled: Boolean) {
        scope.launch {
        if (app.settingsRepository.isAppLockedNow()) { back(); return@launch }
        try {
            config?.let { prefs.save(it.copy(enabled = enabled)) }
            if (!enabled) transport.configurationChanged()
            app.agent.triggerImmediateRetry()
        } catch (_: Exception) { error = "Could not save private server setting" }
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    app.contentResolver.openInputStream(uri)?.use { input ->
                        val bytes = ByteArray(4097)
                        var size = 0
                        while (size < bytes.size) { val n = input.read(bytes, size, bytes.size - size); if (n < 0) break; size += n }
                        require(size <= 4096)
                        bytes.copyOf(size).toString(Charsets.UTF_8)
                    } ?: error("Cannot open configuration")
                }
                if (app.settingsRepository.isAppLockedNow()) { back(); return@launch }
                prefs.import(text)
                transport.configurationChanged()
                error = null
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = "Import failed. Check the server address, ID and certificate fingerprint." }
        }
    }
    if (enableConsent) AlertDialog(onDismissRequest = { enableConsent = false }, title = { Text("Enable private server?") },
        text = { Text("Your server is tried first when connected. Tor and other available transports are used when it is unavailable. The operator can see identity keys, communication metadata and, for direct connections, your network address. Verify the server ID and certificate fingerprint with your administrator. Messages remain end-to-end encrypted.") },
        confirmButton = { TextButton(onClick = { enableConsent = false; saveEnabled(true) }) { Text("Enable") } },
        dismissButton = { TextButton(onClick = { enableConsent = false }) { Text("Cancel") } })
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = back) { Text("Back") }
        Text("Private server", style = MaterialTheme.typography.headlineSmall)
        Text("Your server is the preferred route when connected. If it goes offline, Tor and other available transports are tried automatically. Encryption and contact identities stay the same.")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Use message server", Modifier.weight(1f))
            Switch(checked = config?.enabled == true, enabled = config != null, onCheckedChange = { if (it) enableConsent = true else saveEnabled(false) })
        }
        Text("Status: ${if (config?.enabled != true) "Disconnected" else status.state.name.lowercase().replace('_', ' ')}")
        Text("Last successful connection: " + if (status.lastSuccess == 0L) "Never" else DateFormat.getDateTimeInstance().format(Date(status.lastSuccess)))
        status.failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        config?.let { c ->
            SelectionContainer { Text("Server: ${c.endpoint}\nServer ID: ${c.serverId}\nCertificate SHA-256: ${c.certificateSha256}") }
            Text(if (c.onion) "Uses embedded Tor; no direct connection fallback." else "Uses the device network. Connect the external WireGuard app first if this is a VPN address.")
        }
        Button(onClick = { importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }) { Text("Import server configuration") }
        Text("Import is always disabled initially. Obtain this file and verify its fingerprint through a trusted channel. It contains no private key.")
        Text("Your public enrollment key", style = MaterialTheme.typography.titleMedium)
        SelectionContainer { Text(publicKey.ifBlank { "Identity unavailable" }) }
        Text("This server supports automatic identity registration; no key copying is needed. Pair contacts through the existing Tor or Nearby flow first. Server storage is not recipient delivery; the normal chat receipts remain authoritative.")
        Text("Local messaging requires a working local connection. A nationwide outage still needs an independent physical communication path.")
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}
