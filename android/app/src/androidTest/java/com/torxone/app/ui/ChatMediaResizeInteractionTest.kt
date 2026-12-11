package com.torxone.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.torxone.app.agent.DeliveryStatus
import com.torxone.app.chat.MediaUiModel
import com.torxone.app.chat.MessageUiModel
import com.torxone.app.data.entity.MessageDirection
import com.torxone.app.media.MediaType
import com.torxone.app.ui.components.LocalChatThumbnailReader
import com.torxone.app.ui.screens.ChatScreen
import com.torxone.app.ui.theme.TorXOneTheme
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatMediaResizeInteractionTest {
    @get:Rule val compose = createAndroidComposeRule<UiTestActivity>()
    private fun text(i: Int) = MessageUiModel("item-$i", "isolated", "peer", "body-$i",
        MessageDirection.INCOMING, DeliveryStatus.DELIVERED, 1_790_000_000_000L + i)
    private fun photo(i: Int) = text(i).copy(body = null, media = MediaUiModel("photo-$i", MediaType.IMAGE,
        "test-photo-$i", "image/png", 100))
    private fun portrait(): ByteArray {
        val bitmap = Bitmap.createBitmap(60, 240, Bitmap.Config.ARGB_8888)
        return try { ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output); output.toByteArray()
        } } finally { bitmap.recycle() }
    }
    private fun awaitNewest(body: String) = compose.waitUntil(10_000) {
        runCatching { compose.onNodeWithText(body).assertIsDisplayed()
            compose.onNodeWithContentDescription("Scroll to latest").assertDoesNotExist(); true }.getOrDefault(false)
    }

    @Test fun decodedPortraitsKeepTheNewestMessageAnchored() {
        val thumbnails = MutableStateFlow<ByteArray?>(null)
        val messages = (0..7).map(::photo) + text(8)
        compose.setContent { TorXOneTheme {
            CompositionLocalProvider(LocalChatThumbnailReader provides { _: String -> thumbnails }) {
                ChatScreen("Test peer", messages, "")
            }
        } }
        awaitNewest("body-8")
        thumbnails.value = portrait()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithContentDescription("test-photo-7", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        awaitNewest("body-8")
    }

    @Test fun lateMediaMetadataDoesNotLeaveTheChatAtAnOlderPosition() {
        val messages = mutableStateOf((0..7).map(::text) + text(8))
        compose.setContent { TorXOneTheme { ChatScreen("Test peer", messages.value, "") } }
        awaitNewest("body-8")
        compose.runOnIdle { messages.value = (0..7).map(::photo) + text(8) }
        compose.waitForIdle()
        awaitNewest("body-8")
    }

    @Test fun aUserReadingOlderHistoryIsNotPulledBackByNewContent() {
        val messages = mutableStateOf((0..39).map(::text))
        compose.setContent { TorXOneTheme { ChatScreen("Test peer", messages.value, "") } }
        awaitNewest("body-39")
        compose.onNode(hasScrollToIndexAction()).performTouchInput { swipeDown() }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithContentDescription("Scroll to latest").fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle { messages.value = messages.value + text(40) }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Scroll to latest").assertIsDisplayed()
        check(runCatching { compose.onNodeWithText("body-40").assertIsDisplayed() }.isFailure)
        compose.onNodeWithContentDescription("Scroll to latest").performClick()
        awaitNewest("body-40")
    }

    @Test fun oversizedLastMessageDoesNotSpinWhenViewportShrinks() {
        val chatHeight = mutableStateOf(600.dp)
        val longTail = (1..24).joinToString("\n") { "Line $it of a very tall trailing message" }
        val messages = (0..5).map(::text) + text(6).copy(body = longTail)
        compose.setContent { TorXOneTheme {
            Box(Modifier.height(chatHeight.value)) { ChatScreen("Test peer", messages, "") }
        } }
        compose.waitForIdle()
        compose.runOnIdle { chatHeight.value = 180.dp }
        compose.waitForIdle()
        compose.onNodeWithText("Line 24 of a very tall trailing message", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Scroll to latest").assertDoesNotExist()
    }
}
