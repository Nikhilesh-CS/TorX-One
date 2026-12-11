package com.torxone.app.ui.appearance

import com.torxone.app.ui.theme.TorXAccent
import com.torxone.app.ui.theme.torXBrandColorScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPaletteTest {
    @Test fun depthIsFramedWithOrWithoutMotion() {
        for (dark in listOf(false, true)) {
            val colors = torXBrandColorScheme(dark)
            val depth = ChatAppearance(preset = "DEPTH")
            val palette = ChatPalette.resolve(depth, colors)
            assertNotEquals(palette.header, palette.wallpaper)
            assertNotEquals(palette.composer, palette.wallpaper)
            assertNotEquals(palette.incoming.surface, palette.outgoing.surface)
            assertEquals(palette, ChatPalette.resolve(depth.copy(motionMode = "REDUCED"), colors))
        }
    }

    @Test fun frameBubblesAndStatusHaveReadableContrastForEachAccentInBothModes() {
        for (dark in listOf(false, true)) for (accent in TorXAccent.entries) {
            val colors = torXBrandColorScheme(dark, accent)
            val photo = ChatAppearance(preset = "DEPTH", wallpaperType = "PHOTO", photoAccentId = accent.name)
            val palette = ChatPalette.resolve(photo, colors)
            assertTrue(contrastRatio(palette.frameText, palette.header) >= 4.5f)
            assertTrue(contrastRatio(palette.frameMetadata, palette.composer) >= 4.5f)
            assertTrue(contrastRatio(palette.accent, palette.composer) >= 3f)
            assertTrue(contrastRatio(palette.onAccent, palette.accent) >= 4.5f)
            for (bubble in listOf(palette.incoming, palette.outgoing)) {
                assertTrue(contrastRatio(bubble.text, bubble.surface) >= 4.5f)
                assertTrue(contrastRatio(bubble.metadata, bubble.surface) >= 4.5f)
                assertTrue(contrastRatio(bubble.accent, bubble.surface) >= 3f)
                assertTrue(contrastRatio(bubble.quoteText, bubble.quote) >= 4.5f)
                assertTrue(contrastRatio(bubble.quoteMetadata, bubble.quote) >= 4.5f)
            }
        }
    }

    @Test fun oppositeCropsSampleOppositePhotoTones() {
        fun sample(pan: Float): TorXAccent {
            val bounds = WallpaperCrop(2f, pan, 0f).samplingBounds(80, 40, 1f)
            val pixels = (bounds.left until bounds.right).map { x ->
                if (x < 40) TorXAccent.ROSE.lightArgb.toInt() else TorXAccent.OCEAN.lightArgb.toInt()
            }
            return WallpaperAccent.choose(pixels.toIntArray())
        }
        assertEquals(TorXAccent.ROSE, sample(1f))
        assertEquals(TorXAccent.OCEAN, sample(-1f))
        assertEquals(TorXAccent.GRAPHITE, WallpaperAccent.choose(intArrayOf(0xffaaaaaa.toInt(), 0xff000000.toInt())))
    }
}
