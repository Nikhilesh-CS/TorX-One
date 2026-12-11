package com.torxone.app.ui.appearance

import androidx.compose.ui.graphics.Color
import com.torxone.app.data.entity.ConversationAppearanceEntity
import com.torxone.app.themes.SharedThemeChange
import com.torxone.app.themes.SharedThemePolicy
import com.torxone.app.ui.theme.TorXAccent
import com.torxone.app.ui.theme.TorXTypographyScale
import com.torxone.app.ui.theme.torXBrandColorScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatAppearanceOverhaulTest {

    @Test
    fun allEightCuratedLooksProduceCoordinatedDistinctLightAndDarkPalettes() {
        assertEquals(8, ChatAppearance.curatedLooks.size)
        val lightPalettes = mutableMapOf<String, ChatPalette>()
        val darkPalettes = mutableMapOf<String, ChatPalette>()

        for (look in ChatAppearance.curatedLooks) {
            val cfg = ChatAppearance().withStartingLook(look)
            assertEquals(look, cfg.preset)
            assertEquals(ChatAppearance.defaultStyleForPreset(look), cfg.style)
            val light = ChatPalette.resolve(cfg, torXBrandColorScheme(false))
            val dark = ChatPalette.resolve(cfg, torXBrandColorScheme(true))
            lightPalettes[look] = light
            darkPalettes[look] = dark

            // Light and dark modes must differ structurally rather than naively matching.
            assertNotEquals(light.wallpaper, dark.wallpaper)
            assertNotEquals(light.incoming.surface, dark.incoming.surface)
            assertNotEquals(light.outgoing.surface, light.incoming.surface)
            assertNotEquals(dark.outgoing.surface, dark.incoming.surface)
        }

        // AMOLED dark look must keep true black background.
        assertEquals(Color.Black, darkPalettes.getValue("AMOLED").wallpaper)
        assertNotEquals(darkPalettes.getValue("AMOLED").wallpaper, darkPalettes.getValue("MINIMAL").wallpaper)
        assertNotEquals(lightPalettes.getValue("OCEAN").outgoing.surface, lightPalettes.getValue("SUNSET").outgoing.surface)
        assertNotEquals(lightPalettes.getValue("PAPER").wallpaper, lightPalettes.getValue("MINIMAL").wallpaper)
    }

    @Test
    fun styleAndPresetAreIndependentlyCombinable() {
        val oceanMinimal = ChatAppearance().withStartingLook("OCEAN").copy(style = "MINIMAL").normalized()
        assertEquals("OCEAN", oceanMinimal.preset)
        assertEquals("MINIMAL", oceanMinimal.style)
        assertFalse(oceanMinimal.isDepth)

        val sunsetDepth = ChatAppearance().withStartingLook("SUNSET").copy(style = "DEPTH").normalized()
        assertEquals("SUNSET", sunsetDepth.preset)
        assertEquals("DEPTH", sunsetDepth.style)
        assertTrue(sunsetDepth.isDepth)

        val pMinimal = ChatPalette.resolve(oceanMinimal, torXBrandColorScheme(false))
        val pDepth = ChatPalette.resolve(oceanMinimal.copy(style = "DEPTH"), torXBrandColorScheme(false))
        assertFalse(pMinimal.isDepth)
        assertTrue(pDepth.isDepth)
    }

    @Test
    fun dynamicColorsDoNotOverwriteExplicitChatLookOrCustomPalette() {
        val dynamicPurpleScheme = torXBrandColorScheme(false).copy(
            primary = Color(0xFF8E24AA),
            primaryContainer = Color(0xFFE1BEE7),
            background = Color(0xFFFAF2FF)
        )

        // Default uncustomized appearance follows app theme / dynamic colors.
        val defaultAppPalette = ChatPalette.resolve(ChatAppearance(), dynamicPurpleScheme)
        assertEquals(Color(0xFFFAF2FF), defaultAppPalette.wallpaper)

        // Explicit look retains its coordinated Ocean palette rather than turning purple.
        val oceanPalette = ChatPalette.resolve(ChatAppearance().withStartingLook("OCEAN"), dynamicPurpleScheme)
        val oceanAgainstBrand = ChatPalette.resolve(ChatAppearance().withStartingLook("OCEAN"), torXBrandColorScheme(false))
        assertEquals(oceanAgainstBrand.wallpaper, oceanPalette.wallpaper)
        assertEquals(oceanAgainstBrand.outgoing.surface, oceanPalette.outgoing.surface)
        assertNotEquals(Color(0xFFE1BEE7), oceanPalette.outgoing.surface)
    }

    @Test
    fun contrastHoldsAcrossAllLooksSurfaceStylesWallpapersAndCustomBubbles() {
        val wallTypes = listOf("NONE", "SOLID", "GRADIENT", "PATTERN", "WARM", "COOL")
        for (dark in listOf(false, true)) {
            val baseScheme = torXBrandColorScheme(dark)
            for (preset in ChatAppearance.presets) {
                for (surfaceStyle in ChatAppearance.surfaceStyles) {
                    for (wall in wallTypes) {
                        val tint = if (wall in setOf("SOLID", "GRADIENT", "PATTERN")) "#131D28" else null
                        val cfg = ChatAppearance(
                            preset = preset,
                            style = ChatAppearance.defaultStyleForPreset(preset),
                            wallpaperType = wall,
                            wallpaperTintHex = tint,
                            surfaceStyle = surfaceStyle,
                            bubbleGradient = surfaceStyle == "ELEVATED",
                            incomingBubbleHex = if (wall == "SOLID") "#FFFFFF" else null,
                            outgoingBubbleHex = if (wall == "SOLID") "#114861" else null
                        )
                        val p = ChatPalette.resolve(cfg, baseScheme)
                        val msg = "$preset dark=$dark surface=$surfaceStyle wall=$wall"
                        assertTrue("$msg frameText/header", contrastRatio(p.frameText, p.header) >= 4.5f)
                        assertTrue("$msg frameText/composer", contrastRatio(p.frameText, p.composer) >= 4.5f)
                        assertTrue("$msg frameMeta/header", contrastRatio(p.frameMetadata, p.header) >= 4.5f)
                        assertTrue("$msg frameMeta/composer", contrastRatio(p.frameMetadata, p.composer) >= 4.5f)
                        assertTrue("$msg accent/composer", contrastRatio(p.accent, p.composer) >= 3.0f)
                        assertTrue("$msg onAccent/accent", contrastRatio(p.onAccent, p.accent) >= 4.5f)
                        assertTrue("$msg dateChip", contrastRatio(p.dateChipText, p.dateChipBackground) >= 4.5f)
                        assertTrue("$msg highlight", contrastRatio(p.onHighlightContainer, p.highlightContainer) >= 4.5f)
                        assertTrue("$msg reaction", contrastRatio(p.onReaction, p.reactionContainer) >= 4.5f)
                        assertTrue("$msg reactionSel", contrastRatio(p.onReactionSelected, p.reactionSelectedContainer) >= 4.5f)

                        for (b in listOf(p.incoming, p.outgoing)) {
                            assertTrue("$msg bubbleText", contrastRatio(b.text, b.surface) >= 4.5f)
                            assertTrue("$msg bubbleMeta", contrastRatio(b.metadata, b.surface) >= 4.5f)
                            assertTrue("$msg bubbleAccent", contrastRatio(b.accent, b.surface) >= 3.0f)
                            assertTrue("$msg quoteText", contrastRatio(b.quoteText, b.quote) >= 4.5f)
                            assertTrue("$msg quoteMeta", contrastRatio(b.quoteMetadata, b.quote) >= 4.5f)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun wallpaperAccentAnalysisHandlesBrightDarkMonochromeAndCompetingColorsDeterministically() {
        val empty = WallpaperAccent.analyze(IntArray(0))
        assertTrue(empty.isMonochrome)
        assertEquals(TorXAccent.GRAPHITE, empty.primaryAccent)

        val bright = WallpaperAccent.analyze(IntArray(64) { 0xFFF7F7F7.toInt() })
        assertTrue(bright.isMonochrome)
        assertTrue(bright.recommendedDim >= 0.30f)

        val night = WallpaperAccent.analyze(IntArray(64) { 0xFF101214.toInt() })
        assertTrue(night.isMonochrome)
        assertTrue(night.recommendedDim <= 0.16f)

        // Competing colors: 70% Ocean, 25% Rose, 5% Emerald
        val mixed = IntArray(100) { idx ->
            when {
                idx < 70 -> TorXAccent.OCEAN.lightArgb.toInt()
                idx < 95 -> TorXAccent.ROSE.lightArgb.toInt()
                else -> TorXAccent.EMERALD.lightArgb.toInt()
            }
        }
        val firstRun = WallpaperAccent.analyze(mixed)
        val secondRun = WallpaperAccent.analyze(mixed)
        assertEquals(firstRun, secondRun)
        assertFalse(firstRun.isMonochrome)
        assertEquals(TorXAccent.OCEAN, firstRun.primaryAccent)
        assertTrue(TorXAccent.ROSE in firstRun.candidates)
    }

    @Test
    fun normalizationSanitizesInvalidValuesAndPreservesSharedWireCompatibility() {
        val dirty = ChatAppearance(
            preset = "UNKNOWN",
            style = "WILD",
            wallpaperType = "GALAXY",
            wallpaperTintHex = "not-a-hex",
            patternStyle = "ZIGZAG",
            dim = Float.NaN,
            blur = 99f,
            bubbleStyle = "HEXAGON",
            bubbleCornerRadiusDp = 120,
            incomingBubbleHex = "#abc123",
            outgoingBubbleHex = "#12",
            surfaceStyle = "NEON",
            motionMode = "HYPER",
            parallaxStrength = -5f,
            photoZoom = 0.1f,
            photoPanX = Float.POSITIVE_INFINITY,
            photoPanY = -9f,
            photoAccentId = "OCEAN",
            fontScaleOverride = "GIANT"
        ).normalized()

        assertEquals("GRAPHITE", dirty.preset)
        assertEquals("MINIMAL", dirty.style)
        assertEquals("NONE", dirty.wallpaperType)
        assertNull(dirty.wallpaperTintHex)
        assertEquals("AUTO", dirty.patternStyle)
        assertEquals(0.2f, dirty.dim, 0.001f)
        assertEquals(24f, dirty.blur, 0.001f)
        assertEquals("SOFT", dirty.bubbleStyle)
        assertEquals(24, dirty.bubbleCornerRadiusDp)
        assertEquals("#ABC123", dirty.incomingBubbleHex)
        assertNull(dirty.outgoingBubbleHex)
        assertEquals("TONAL", dirty.surfaceStyle)
        assertEquals("STANDARD", dirty.motionMode)
        assertEquals(0f, dirty.parallaxStrength, 0.001f)
        assertEquals(1f, dirty.photoZoom, 0.001f)
        assertEquals(0f, dirty.photoPanX, 0.001f)
        assertEquals(-1f, dirty.photoPanY, 0.001f)
        assertNull(dirty.photoAccentId)
        assertNull(dirty.fontScaleOverride)

        // All 8 curated looks encode and decode cleanly under SharedThemePolicy.
        for (look in ChatAppearance.curatedLooks) {
            val change = SharedThemeChange(
                revision = 1,
                appearance = ChatAppearance().withStartingLook(look).copy(
                    bubbleStyle = "SHARP",
                    bubbleCornerRadiusDp = 8,
                    bubbleGradient = true,
                    surfaceStyle = "ELEVATED",
                    patternStyle = "DOTS",
                    fontScaleOverride = "LARGE"
                )
            )
            val wire = SharedThemePolicy.encode(change)
            assertEquals(change, SharedThemePolicy.decode(wire))
        }
    }

    @Test
    fun legacyRecordsAndStateRestorationDecodeSafely() {
        val legacyOcean = ConversationAppearanceEntity("conv-1", theme = "OCEAN", wallpaper = "COOL", bubbleStyle = "SQUARE")
        assertTrue(ChatAppearance.legacyOverrides(legacyOcean))
        val mapped = ChatAppearance.fromLegacy(legacyOcean)
        assertEquals("OCEAN", mapped.preset)
        assertEquals("MINIMAL", mapped.style)
        assertEquals("COOL", mapped.wallpaperType)
        assertEquals("COMPACT", mapped.bubbleStyle)

        val savedDraft = ChatAppearance().withStartingLook("AURORA").copy(
            style = "MINIMAL",
            bubbleStyle = "PILL",
            bubbleCornerRadiusDp = 22,
            bubbleGradient = true,
            wallpaperType = "SOLID",
            wallpaperTintHex = "#131D28",
            fontScaleOverride = TorXTypographyScale.storageValue("LARGE")
        )
        val encoded = AppearanceCodec.encode(savedDraft)
        assertEquals(savedDraft, AppearanceCodec.decode(encoded))
    }
}
