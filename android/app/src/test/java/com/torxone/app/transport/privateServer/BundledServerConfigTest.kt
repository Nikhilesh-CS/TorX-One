package com.torxone.app.transport.privateServer

import java.io.File
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class BundledServerConfigTest {
    private fun bundled() = File("src/main/assets/torx-server.json").readText()
    @Test fun newInstallationAutomaticallyUsesReleaseTrustAnchors() {
        val config = PrivateRelayProtocol.initialConfiguration(null, ::bundled)
        assertTrue(config.enabled); assertFalse(config.onion)
        assertEquals("https://n-shadow.taild8329b.ts.net", config.endpoint)
        assertEquals("b7be4e3f439e24a242f946ac2e2993ca800ac8b917779bc6d9c33f0d96c165b9",config.serverId)
        assertTrue(PrivateRelayProtocol.isDigest(config.certificateSha256))
        assertNotEquals("0b25576004b9535c98b4d8c02a10e1497b393028f2be91345c75e97ee5ae100f", config.certificateSha256)
    }
    @Test fun savedOptOutAndCustomServerAreNeverOverwrittenByUpgrade() {
        val custom = PrivateServerConfig("https://example.org", "a".repeat(64), "b".repeat(64), false)
        assertEquals(custom, PrivateRelayProtocol.initialConfiguration(PrivateRelayProtocol.json.encodeToString(custom)) { error("must not read defaults") })
    }
    @Test fun corruptSavedConfigurationFailsClosedInsteadOfSwitchingServer() {
        assertTrue(runCatching { PrivateRelayProtocol.initialConfiguration("broken", ::bundled) }.isFailure)
    }
    @Test fun legacyOperatorDefaultMovesToDirectHttpsAndPreservesOptOut() {
        val legacy = PrivateServerConfig(
            "https://snl45l5cxcegtyl5igopykgmup6eljtlu5x5mmvzxrjucb2z3rij5mad.onion",
            "b7be4e3f439e24a242f946ac2e2993ca800ac8b917779bc6d9c33f0d96c165b9",
            "0b25576004b9535c98b4d8c02a10e1497b393028f2be91345c75e97ee5ae100f", true)
        val direct = legacy.copy(endpoint = "https://laptop.example.ts.net", certificateSha256 = "c".repeat(64))
        listOf(true, false).forEach { enabled ->
            val saved = PrivateRelayProtocol.json.encodeToString(legacy.copy(enabled = enabled))
            assertEquals(direct.copy(enabled = enabled), PrivateRelayProtocol.initialConfiguration(saved) {
                PrivateRelayProtocol.json.encodeToString(direct)
            })
        }
        listOf(legacy.copy(serverId = "a".repeat(64)), legacy.copy(certificateSha256 = "d".repeat(64))).forEach { custom ->
            assertEquals(custom, PrivateRelayProtocol.initialConfiguration(PrivateRelayProtocol.json.encodeToString(custom)) {
                error("Custom server must not be replaced")
            })
        }
        assertTrue(runCatching {
            PrivateRelayProtocol.initialConfiguration(PrivateRelayProtocol.json.encodeToString(legacy)) {
                PrivateRelayProtocol.json.encodeToString(direct.copy(serverId = "a".repeat(64)))
            }
        }.isFailure)
    }
}
