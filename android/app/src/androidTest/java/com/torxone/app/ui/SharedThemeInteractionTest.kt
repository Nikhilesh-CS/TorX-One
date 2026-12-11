package com.torxone.app.ui

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.torxone.app.agent.DeliveryStatus
import com.torxone.app.chat.MessageUiModel
import com.torxone.app.data.entity.MessageDirection
import com.torxone.app.ui.appearance.*
import com.torxone.app.ui.components.ChatAppearanceSheet
import com.torxone.app.ui.screens.ChatScreen
import com.torxone.app.ui.theme.TorXOneTheme
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SharedThemeInteractionTest {
    @get:Rule val compose = createAndroidComposeRule<UiTestActivity>()
    @Test fun sharedApplyUsesSyncCallbackAndDoesNotAlterPersonalDefault() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "shared-theme-${UUID.randomUUID()}.preferences_pb")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = ChatAppearanceRepository(context, PreferenceDataStoreFactory.create(scope = scope, produceFile = { file }))
        var selected: ChatAppearance? = null; var dismissed = false
        try {
            compose.setContent { TorXOneTheme { ChatAppearanceSheet(repository, conversationId = "synthetic", onSharedSave = { selected = it }, onDismiss = { dismissed = true }) } }
            compose.waitUntil(5_000) { compose.onAllNodesWithText("Depth").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Depth").performScrollTo().performClick()
            compose.onNodeWithText("Share with contact…").performScrollTo().performClick()
            assertNull(selected)
            compose.onNodeWithText("Apply for both").performClick()
            compose.waitUntil(5_000) { dismissed }
            assertEquals("DEPTH", selected?.preset)
            assertEquals("GRAPHITE", runBlocking { repository.observeDefault().first().preset })
            assertTrue(runBlocking { repository.observeConversation("synthetic", kotlinx.coroutines.flow.flowOf(null)).first().inheritsDefault })
        } finally { scope.cancel(); file.delete() }
    }
    @Test fun applySavesLocallyEvenWhenSharingIsAvailable() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "local-theme-${UUID.randomUUID()}.preferences_pb")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = ChatAppearanceRepository(context, PreferenceDataStoreFactory.create(scope = scope, produceFile = { file }))
        val existing = kotlinx.coroutines.flow.flowOf(ResolvedChatAppearance(ChatAppearance(preset = "OCEAN"), false))
        var shared = false
        var dismissed = false
        try {
            compose.setContent { TorXOneTheme {
                ChatAppearanceSheet(repository, conversationId = "synthetic", sharedCurrent = existing,
                    onSharedSave = { shared = true }, onDismiss = { dismissed = true })
            } }
            compose.waitUntil(5_000) { compose.onAllNodesWithText("Depth").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Depth").performScrollTo().performClick()
            compose.onNodeWithText("Apply").performClick()
            compose.waitUntil(5_000) { dismissed }
            assertFalse(shared)
            val result = runBlocking { repository.observeConversation("synthetic", kotlinx.coroutines.flow.flowOf(null), existing).first() }
            assertEquals("DEPTH", result.config.preset)
        } finally { scope.cancel(); file.delete() }
    }
    @Test fun authenticatedThemeChangeHasAnInChatNotice() {
        val message = MessageUiModel("theme-event", "synthetic", "peer", "Chat theme changed", MessageDirection.INCOMING,
            DeliveryStatus.DELIVERED, System.currentTimeMillis(), isThemeChange = true)
        compose.setContent { TorXOneTheme { ChatScreen("Alice", listOf(message), "") } }
        compose.onNodeWithText("Alice changed the chat theme").assertIsDisplayed()
        compose.onNodeWithText("Alice changed the chat theme").assertHasNoClickAction()
    }
}
