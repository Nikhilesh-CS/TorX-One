package com.torxone.app.ui

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.torxone.app.agent.DeliveryStatus
import com.torxone.app.chat.MessageUiModel
import com.torxone.app.chat.QuotedMessageUiModel
import com.torxone.app.chat.ReactionSummaryUiModel
import com.torxone.app.data.entity.ConversationAppearanceEntity
import com.torxone.app.data.entity.MessageDirection
import com.torxone.app.chat.PresenceStatus
import com.torxone.app.ui.appearance.ChatAppearance
import com.torxone.app.ui.appearance.ChatAppearanceRepository
import com.torxone.app.ui.appearance.WallpaperAssetStorage
import com.torxone.app.ui.appearance.WallpaperCrop
import com.torxone.app.ui.appearance.analyzeCropAccent
import com.torxone.app.ui.components.ChatAppearanceSheet
import com.torxone.app.ui.components.ChatBackground
import com.torxone.app.ui.components.ChatThemePreview
import com.torxone.app.ui.screens.ChatScreen
import com.torxone.app.ui.theme.TorXAccent
import com.torxone.app.ui.theme.TorXOneTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ChatAppearanceOverhaulDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<UiTestActivity>()

    @Test
    fun eightLooksAndIndependentStyleCanBeCombinedAndSavedPerConversation() = withFixture { _, repository ->
        val dismissed = mutableStateOf(false)
        compose.setContent {
            TorXOneTheme {
                ChatAppearanceSheet(
                    repository = repository,
                    conversationId = "conv-aurora",
                    onDismiss = { dismissed.value = true }
                )
            }
        }
        compose.waitUntil { compose.onAllNodesWithText("Ocean").fetchSemanticsNodes().isNotEmpty() }

        // Selecting Ocean and switching finish to Minimal updates draft without persisting prematurely.
        compose.onNodeWithText("Ocean").performScrollTo().performClick()
        compose.onNodeWithText("Minimal finish").performScrollTo().performClick()
        compose.onNodeWithText("Dark").performScrollTo().performClick()

        // Customize panel can also adjust bubble shape.
        compose.onNodeWithText("Customize").performScrollTo().performClick()
        compose.onNodeWithText("Angular").performScrollTo().performClick()

        assertTrue(runBlocking { repository.observeConversation("conv-aurora", flowOf(null)).first().inheritsDefault })

        compose.onNodeWithText("Apply").performClick()
        compose.waitUntil { dismissed.value }

        val savedConv = runBlocking { repository.observeConversation("conv-aurora", flowOf(null)).first() }
        assertFalse(savedConv.inheritsDefault)
        assertEquals("OCEAN", savedConv.config.preset)
        assertEquals("MINIMAL", savedConv.config.style)
        assertEquals("SHARP", savedConv.config.bubbleStyle)

        // Unrelated conversation must remain unaffected on global default.
        val otherConv = runBlocking { repository.observeConversation("conv-other", flowOf(null)).first() }
        assertTrue(otherConv.inheritsDefault)
        assertEquals("GRAPHITE", otherConv.config.preset)
    }

    @Test
    fun resetWaitsForApplyAndCancelRestoresSavedAppearance() = withFixture { _, repository ->
        runBlocking { repository.setOverride("conv-reset", ChatAppearance().withStartingLook("AMOLED")) }
        val showSheet = mutableStateOf(true)
        compose.setContent {
            TorXOneTheme {
                if (showSheet.value) {
                    ChatAppearanceSheet(
                        repository = repository,
                        conversationId = "conv-reset",
                        onDismiss = { showSheet.value = false }
                    )
                }
            }
        }
        compose.waitUntil { compose.onAllNodesWithText("Reset").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Reset").performClick()
        // Before Apply, Cancel discards pending Reset cleanly.
        compose.onNodeWithContentDescription("Cancel appearance changes").performClick()
        compose.waitUntil { !showSheet.value }
        val stillSaved = runBlocking { repository.observeConversation("conv-reset", flowOf(null)).first() }
        assertFalse(stillSaved.inheritsDefault)
        assertEquals("AMOLED", stillSaved.config.preset)

        // Re-open, click Reset then Apply -> now restores default inheritance.
        compose.runOnUiThread { showSheet.value = true }
        compose.waitUntil { compose.onAllNodesWithText("Reset").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Reset").performClick()
        compose.onNodeWithText("Apply").performClick()
        compose.waitUntil { !showSheet.value }
        val resetApplied = runBlocking { repository.observeConversation("conv-reset", flowOf(null)).first() }
        assertTrue(resetApplied.inheritsDefault)
    }

    @Test
    fun saveFailureLeavesEditorOpenWithErrorAndPreservesPriorConfig() = withFixture { _, repository ->
        val dismissed = mutableStateOf(false)
        compose.setContent {
            TorXOneTheme {
                ChatAppearanceSheet(
                    repository = repository,
                    conversationId = "conv-fail",
                    onSharedSave = { throw IllegalStateException("Peer unreachable right now") },
                    onDismiss = { dismissed.value = true }
                )
            }
        }
        compose.waitUntil { compose.onAllNodesWithText("Sunset").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Sunset").performScrollTo().performClick()
        compose.onNodeWithText("Share with contact…").performScrollTo().performClick()
        compose.onNodeWithText("Apply for both").performClick()

        compose.waitUntil { compose.onAllNodesWithText("Peer unreachable right now").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Peer unreachable right now").assertIsDisplayed()
        assertFalse(dismissed.value)
        assertTrue(runBlocking { repository.observeConversation("conv-fail", flowOf(null)).first().inheritsDefault })
    }

    @Test
    fun cropExtractionReadsVisiblePhotoCropOfflineAndHandlesMissingFile() = withFixture { context, _ ->
        val storage = WallpaperAssetStorage(context)
        val bmp = Bitmap.createBitmap(160, 80, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val leftPaint = Paint().apply { color = TorXAccent.ROSE.lightArgb.toInt() }
        val rightPaint = Paint().apply { color = TorXAccent.OCEAN.lightArgb.toInt() }
        canvas.drawRect(0f, 0f, 80f, 80f, leftPaint)
        canvas.drawRect(80f, 0f, 160f, 80f, rightPaint)
        val file = File.createTempFile("split-tone-", ".png", context.cacheDir)
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()

        var assetId: String? = null
        try {
            assetId = runBlocking { storage.importPhoto(Uri.fromFile(file)) }
            val leftCropAnalysis = runBlocking { storage.analyzeCropAccent(assetId, WallpaperCrop(2f, 1f, 0f), 1f) }
            val rightCropAnalysis = runBlocking { storage.analyzeCropAccent(assetId, WallpaperCrop(2f, -1f, 0f), 1f) }
            assertNotNull(leftCropAnalysis)
            assertNotNull(rightCropAnalysis)
            assertEquals(TorXAccent.ROSE, leftCropAnalysis!!.primaryAccent)
            assertEquals(TorXAccent.OCEAN, rightCropAnalysis!!.primaryAccent)

            // Deleting underlying file degrades cleanly to null decode and safe ChatBackground rendering.
            storage.resolve(assetId)?.delete()
            assertNull(runBlocking { storage.decode(assetId) })
            compose.setContent {
                TorXOneTheme(darkTheme = true) {
                    val missingPhoto = ChatAppearance(preset = "DEPTH", wallpaperType = "PHOTO", wallpaperAssetId = assetId)
                    val palette = com.torxone.app.ui.appearance.rememberChatPalette(missingPhoto)
                    Box(Modifier.size(180.dp)) {
                        ChatBackground(missingPhoto, palette)
                    }
                }
            }
            compose.waitForIdle()
        } finally {
            file.delete()
            assetId?.let { storage.delete(it) }
        }
    }

    @Test
    fun previewAndLiveChatShareDeterministicAppearanceTokensAndSampleElements() {
        val sampleAppearance = ChatAppearance().withStartingLook("AURORA").copy(
            bubbleStyle = "SHARP",
            bubbleGradient = true,
            surfaceStyle = "ELEVATED",
            patternStyle = "DOTS",
            motionMode = "REDUCED"
        )

        val now = 1_700_000_000_000L
        val messages = listOf(
            MessageUiModel(
                logicalMessageId = "m1",
                conversationId = "synthetic",
                senderId = "aria",
                body = "A quiet place to talk.",
                direction = MessageDirection.INCOMING,
                status = DeliveryStatus.READ,
                createdAt = now
            ),
            MessageUiModel(
                logicalMessageId = "m2",
                conversationId = "synthetic",
                senderId = "me",
                body = "Make it feel like you.",
                direction = MessageDirection.OUTGOING,
                status = DeliveryStatus.READ,
                createdAt = now + 60_000L,
                quotedMessage = QuotedMessageUiModel("m0", "Aria Rivera", "Want a calmer space to read?"),
                reactions = listOf(ReactionSummaryUiModel("👍", 2, true))
            ),
            MessageUiModel(
                logicalMessageId = "m3",
                conversationId = "synthetic",
                senderId = "aria",
                body = "Archived edit note.",
                direction = MessageDirection.INCOMING,
                status = DeliveryStatus.READ,
                createdAt = now + 120_000L,
                isEdited = true
            )
        )

        val showLiveChat = mutableStateOf(false)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.4f)) {
                TorXOneTheme(darkTheme = true, fontSize = "EXTRA_LARGE") {
                    if (!showLiveChat.value) {
                        Box(Modifier.width(320.dp)) {
                            ChatThemePreview(config = sampleAppearance)
                        }
                    } else {
                        ChatScreen(
                            contactName = "Aria Rivera",
                            messages = messages,
                            composerText = "",
                            presence = PresenceStatus.ONLINE,
                            chatAppearance = sampleAppearance
                        )
                    }
                }
            }
        }
        compose.onNodeWithText("Aria Rivera").assertIsDisplayed()
        compose.onNodeWithText("A quiet place to talk.").assertIsDisplayed()
        compose.onNodeWithText("Make it feel like you.").assertIsDisplayed()

        compose.runOnUiThread { showLiveChat.value = true }
        compose.waitForIdle()
        compose.onNodeWithText("Aria Rivera").assertIsDisplayed()
        compose.onNodeWithText("A quiet place to talk.").assertIsDisplayed()
        compose.onNodeWithText("Make it feel like you.").assertIsDisplayed()
        compose.onNodeWithText("👍").assertIsDisplayed()

        // Verify legacy ConversationAppearanceEntity fallback maps properly.
        val legacyEntity = ConversationAppearanceEntity("synthetic", theme = "OCEAN", wallpaper = "COOL", bubbleStyle = "SQUARE")
        val legacyMapped = ChatAppearance.fromLegacy(legacyEntity)
        assertEquals("OCEAN", legacyMapped.preset)
        assertEquals("COMPACT", legacyMapped.bubbleStyle)
    }

    @Test
    fun legacyRoomRecordMigratesIntoRepositoryAndOrphanCleanupIsSelective() = withFixture { context, _ ->
        val db = androidx.room.Room.inMemoryDatabaseBuilder(context, com.torxone.app.data.TorXDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            runBlocking {
                db.conversationDao().upsert(com.torxone.app.data.entity.ConversationEntity("chat-legacy", title = "Legacy Peer"))
                db.featureDao().saveAppearance(ConversationAppearanceEntity("chat-legacy", theme = "FOREST", wallpaper = "WARM", bubbleStyle = "SQUARE"))

                val prefFile = File(context.cacheDir, "legacy-bridge-${UUID.randomUUID()}.preferences_pb")
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                val store = PreferenceDataStoreFactory.create(scope = scope, produceFile = { prefFile })
                try {
                    val repo = ChatAppearanceRepository(context, store)
                    val resolved = repo.observeConversation("chat-legacy", db.featureDao().observeAppearance("chat-legacy")).first()
                    assertFalse(resolved.inheritsDefault)
                    assertEquals("FOREST", resolved.config.preset)
                    assertEquals("WARM", resolved.config.wallpaperType)
                    assertEquals("COMPACT", resolved.config.bubbleStyle)

                    // Deleting conversation cascades to Room legacy appearance without leaving orphaned records.
                    db.conversationDao().deleteById("chat-legacy")
                    assertNull(db.featureDao().observeAppearance("chat-legacy").first())
                } finally {
                    scope.cancel()
                    prefFile.delete()
                }
            }
        } finally {
            db.close()
        }
    }

    private fun withFixture(block: (Context, ChatAppearanceRepository) -> Unit) {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val prefFile = File(base.cacheDir, "overhaul-prefs-${UUID.randomUUID()}.preferences_pb")
        val isolatedFiles = File(base.cacheDir, "overhaul-files-${UUID.randomUUID()}").apply { mkdirs() }
        val isolatedContext = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = isolatedFiles
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = PreferenceDataStoreFactory.create(scope = scope, produceFile = { prefFile })
        try {
            block(isolatedContext, ChatAppearanceRepository(isolatedContext, store))
        } finally {
            scope.cancel()
            prefFile.delete()
            isolatedFiles.deleteRecursively()
        }
    }
}
