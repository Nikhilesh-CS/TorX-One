package com.torxone.app.themes

import com.torxone.app.ui.appearance.ChatAppearance
import com.torxone.app.media.*
import com.torxone.app.protocol.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class SharedThemePolicyTest {
    private val asset = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"
    private fun change(revision: Long = 1) = SharedThemeChange(revision = revision, appearance = ChatAppearance(preset = "OCEAN"))
    private fun old(revision: Long, author: String, event: String = "old") = SharedChatThemeEntity("chat", revision, author, event,
        SharedThemePolicy.encode(change(revision)).toString(Charsets.UTF_8), null, null, null, 1)
    @Test fun simultaneousEditsConvergeInEitherArrivalOrderAndReplayDoesNotWin() {
        val alice = old(3, "alice", "a"); val bob = old(3, "bob", "b")
        assertTrue(SharedThemePolicy.wins(3, "bob", "b", alice))
        assertFalse(SharedThemePolicy.wins(3, "alice", "a", bob))
        assertFalse(SharedThemePolicy.wins(3, "bob", "b", bob))
        assertFalse(SharedThemePolicy.wins(2, "z", "z", bob))
        assertTrue(SharedThemePolicy.wins(4, "alice", "a2", bob))
    }
    @Test fun sharedThemeRoundTripNeverTransmitsADeviceLocalAssetId() {
        assertEquals(change(), SharedThemePolicy.decode(SharedThemePolicy.encode(change())))
        val local = change().copy(appearance = ChatAppearance(wallpaperType = "PHOTO", wallpaperAssetId = "a".repeat(32)), wallpaperMessageId = asset, wallpaperSha256 = "b".repeat(64))
        assertTrue(runCatching { SharedThemePolicy.encode(local) }.isFailure)
        val wire = local.copy(appearance = local.appearance.copy(wallpaperAssetId = null))
        assertEquals(wire, SharedThemePolicy.decode(SharedThemePolicy.encode(wire)))
    }
    @Test fun invalidConfigAndUnboundPhotosAreRejected() {
        listOf(change(0), change(Long.MAX_VALUE), change().copy(version = 2),
            change().copy(appearance = ChatAppearance(preset = "INVALID")),
            change().copy(appearance = ChatAppearance(blur = Float.NaN)),
            change().copy(appearance = ChatAppearance(wallpaperType = "PHOTO")),
            change().copy(wallpaperMessageId = asset, wallpaperSha256 = "a".repeat(64))).forEach {
            assertTrue(runCatching { SharedThemePolicy.encode(it) }.isFailure)
        }
        assertTrue(runCatching { SharedThemePolicy.decode(ByteArray(8193)) }.isFailure)
    }
    private fun descriptor(purpose: String? = null) = MediaDescriptor(asset, MediaType.IMAGE, "image/jpeg", "wallpaper.jpg", 100,
        "b".repeat(64), Base64.getEncoder().encodeToString(ByteArray(32)), 1, 16384, purpose = purpose)
    @Test fun wallpaperUsesBoundedPurposeExtensionAndLegacyDescriptorsRemainUnextended() {
        val legacy = MediaProtocolCodec.encodeDescriptor(descriptor())
        assertNull(MediaProtocolCodec.decodeDescriptor(legacy).purpose)
        val extension = MediaProtocolCodec.encodeDescriptor(descriptor(SharedThemePolicy.WALLPAPER_PURPOSE))
        assertArrayEquals(legacy, extension.copyOf(legacy.size))
        assertEquals(SharedThemePolicy.WALLPAPER_PURPOSE, MediaProtocolCodec.decodeDescriptor(extension).purpose)
        assertTrue(runCatching { MediaProtocolCodec.encodeDescriptor(descriptor("OTHER")) }.isFailure)
        assertTrue(runCatching { MediaProtocolCodec.encodeDescriptor(descriptor(SharedThemePolicy.WALLPAPER_PURPOSE).copy(type = MediaType.VIDEO)) }.isFailure)
    }
    @Test fun themeEventsAreSequencedAndCapabilityAdvertised() {
        assertTrue(MessageType.CHAT_THEME.requiresApplicationSequence())
        assertTrue(PeerFeature.CHAT_THEME_V1 in PeerCapabilitiesCodec.supported)
    }
    @Test fun wallpaperRetryBackoffIsBounded() {
        assertEquals(5_000L, SharedWallpaperRetryPolicy.delayMs(1))
        assertTrue(SharedWallpaperRetryPolicy.delayMs(5) > SharedWallpaperRetryPolicy.delayMs(1))
        assertEquals(300_000L, SharedWallpaperRetryPolicy.delayMs(Int.MAX_VALUE))
    }

}
