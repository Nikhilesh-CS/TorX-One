package com.torxone.app.ui.appearance

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import com.torxone.app.ui.theme.TorXAccent
import kotlin.math.max
import kotlin.math.min

data class ChatBubblePalette(
    val surface: Color,
    val text: Color,
    val metadata: Color,
    val accent: Color,
    val quote: Color,
    val quoteAccent: Color,
    val quoteText: Color,
    val quoteMetadata: Color,
    val surfaceSecondary: Color = surface
)

data class ColorSwatch(val hex: String, val label: String)

private data class PresetTokens(
    val wallpaper: Color,
    val wallpaperSecondary: Color,
    val patternInk: Color,
    val header: Color,
    val composer: Color,
    val input: Color,
    val accent: Color,
    val incomingBubble: Color,
    val outgoingBubble: Color,
    val highlightContainer: Color
)

data class ChatPalette(
    val wallpaper: Color,
    val header: Color,
    val composer: Color,
    val input: Color,
    val accent: Color,
    val onAccent: Color,
    val frameText: Color,
    val frameMetadata: Color,
    val divider: Color,
    val incoming: ChatBubblePalette,
    val outgoing: ChatBubblePalette,
    val wallpaperSecondary: Color = wallpaper,
    val patternInk: Color = accent.copy(alpha = 0.08f),
    val onWallpaper: Color = frameText,
    val dateChipBackground: Color = header,
    val dateChipText: Color = frameText,
    val highlightContainer: Color = outgoing.surface,
    val onHighlightContainer: Color = outgoing.text,
    val reactionContainer: Color = incoming.surface,
    val onReaction: Color = incoming.text,
    val reactionSelectedContainer: Color = outgoing.surface,
    val onReactionSelected: Color = outgoing.text,
    val error: Color = Color(0xFFB3261E),
    val isDepth: Boolean = false
) {
    fun bubble(outgoingMessage: Boolean): ChatBubblePalette = if (outgoingMessage) outgoing else incoming

    fun frameScheme(base: ColorScheme, surface: Color): ColorScheme = base.copy(
        surface = surface,
        surfaceContainerLow = surface,
        surfaceContainer = surface,
        surfaceContainerHigh = input,
        surfaceContainerHighest = input,
        surfaceVariant = input,
        onSurface = frameText,
        onSurfaceVariant = frameMetadata,
        primary = accent,
        onPrimary = onAccent,
        outlineVariant = divider
    )

    companion object {
        val solidWallpapers: List<ColorSwatch> = listOf(
            ColorSwatch("#DFE8E2", "Mist"),
            ColorSwatch("#F3ECE1", "Linen"),
            ColorSwatch("#DCE9F2", "Sky"),
            ColorSwatch("#F2DFDF", "Blush"),
            ColorSwatch("#141E1C", "Pine Night"),
            ColorSwatch("#131D28", "Slate Blue"),
            ColorSwatch("#1D1624", "Dusk Plum"),
            ColorSwatch("#0B0D0E", "Obsidian")
        )

        val bubbleSwatches: List<ColorSwatch> = listOf(
            ColorSwatch("#FFFFFF", "White"),
            ColorSwatch("#D2EFE0", "Mint"),
            ColorSwatch("#CCE7F5", "Glacier"),
            ColorSwatch("#DFD8FA", "Iris"),
            ColorSwatch("#F9D9CC", "Coral"),
            ColorSwatch("#EAE2CF", "Cream"),
            ColorSwatch("#1B2421", "Charcoal"),
            ColorSwatch("#154738", "Emerald"),
            ColorSwatch("#114861", "Deep Sea"),
            ColorSwatch("#33295E", "Indigo"),
            ColorSwatch("#5B2821", "Ember"),
            ColorSwatch("#3E3224", "Espresso")
        )

        fun parseHexColor(hex: String?): Color? {
            val clean = ChatAppearance.sanitizeHex(hex) ?: return null
            val rgb = clean.removePrefix("#").toLongOrNull(16) ?: return null
            return Color(0xFF000000L or rgb)
        }

        fun resolve(config: ChatAppearance, colors: ColorScheme): ChatPalette {
            val dark = colors.background.luminance() < 0.5f
            val normalized = config.normalized()
            val depth = normalized.isDepth
            val overrideAccent = normalized.effectiveAccentId?.let { id ->
                val spec = TorXAccent.resolve(id)
                Color(if (dark) spec.darkArgb else spec.lightArgb)
            }

            val base = resolveBaseTokens(normalized, colors, dark, depth, overrideAccent)

            val tintColor = parseHexColor(normalized.wallpaperTintHex)
            val wallpaperTop = when (normalized.wallpaperType) {
                "WARM" -> lerp(base.wallpaper, Color(0xFFC88845), if (dark) 0.14f else 0.16f)
                "COOL" -> lerp(base.wallpaper, Color(0xFF397A9C), if (dark) 0.15f else 0.16f)
                "SOLID" -> tintColor?.let { adaptSolidForMode(it, dark) } ?: base.wallpaper
                "GRADIENT" -> tintColor?.let { adaptSolidForMode(it, dark) } ?: base.wallpaper
                "PATTERN" -> tintColor?.let { adaptSolidForMode(it, dark) } ?: base.wallpaper
                else -> base.wallpaper
            }
            val wallpaperBottom = when (normalized.wallpaperType) {
                "WARM" -> lerp(wallpaperTop, Color(0xFFA96331), 0.18f)
                "COOL" -> lerp(wallpaperTop, Color(0xFF285978), 0.18f)
                "GRADIENT" -> tintColor?.let {
                    val adapted = adaptSolidForMode(it, dark)
                    lerp(adapted, base.accent, if (dark) 0.24f else 0.18f)
                } ?: base.wallpaperSecondary
                "SOLID" -> wallpaperTop
                else -> if (depth) base.wallpaperSecondary else wallpaperTop
            }
            val wallpaper = when {
                normalized.wallpaperType == "SOLID" || normalized.wallpaperType == "GRADIENT" || normalized.wallpaperType == "PATTERN" -> wallpaperTop
                depth && normalized.usesAppColors -> lerp(wallpaperTop, if (dark) Color.Black else Color(0xFF7D8E86), if (dark) 0.25f else 0.20f)
                else -> wallpaperTop
            }
            val patternInk = when {
                normalized.wallpaperType == "SOLID" || normalized.wallpaperType == "GRADIENT" || normalized.wallpaperType == "PATTERN" ->
                    lerp(wallpaper, base.accent, if (dark) 0.42f else 0.34f).copy(alpha = if (dark) 0.16f else 0.14f)
                else -> base.patternInk
            }

            val surfaceStep = when (normalized.surfaceStyle) {
                "ELEVATED" -> 0.10f
                else -> 0f
            }
            val rawHeader = if (surfaceStep > 0f) {
                lerp(base.header, if (dark) Color.White else Color.White, if (dark) 0.04f else 0.4f)
            } else base.header
            val rawComposer = if (surfaceStep > 0f) {
                lerp(base.composer, if (dark) Color.White else Color.White, if (dark) 0.04f else 0.4f)
            } else base.composer

            val header = if (normalized.surfaceStyle == "GLASS") rawHeader.copy(alpha = 0.88f) else rawHeader
            val composer = if (normalized.surfaceStyle == "GLASS") rawComposer.copy(alpha = 0.88f) else rawComposer

            // Contrast must be verified against the rendered opaque surface as well as raw header/composer tokens.
            val headerOpaque = header.compositeOver(wallpaper)
            val composerOpaque = composer.compositeOver(wallpaper)

            val accent = readableOnAll(base.accent, listOf(composerOpaque, composer, headerOpaque, header), 3f)
            val onAccent = readableOn(bestContrastInk(accent), accent, 4.5f)

            val frameTextSeed = if (contrastRatio(Color.White, headerOpaque) >= contrastRatio(Color.Black, headerOpaque)) Color(0xFFF3F6F4) else Color(0xFF141817)
            val frameText = readableOnAll(frameTextSeed, listOf(headerOpaque, header, composerOpaque, composer), 4.5f)
            val frameMetaSeed = lerp(frameText, headerOpaque, 0.25f)
            val frameMetadata = readableOnAll(frameMetaSeed, listOf(headerOpaque, header, composerOpaque, composer), 4.5f)

            val incomingBase = parseHexColor(normalized.incomingBubbleHex) ?: base.incomingBubble
            val outgoingBase = parseHexColor(normalized.outgoingBubbleHex) ?: base.outgoingBubble

            val incoming = bubbleColors(incomingBase, accent, colors, dark, gradient = normalized.bubbleGradient)
            val outgoing = bubbleColors(outgoingBase, accent, colors, dark, gradient = normalized.bubbleGradient)

            val highlight = if (normalized.effectiveAccentId != null || !normalized.usesAppColors) {
                lerp(outgoing.surface, accent, if (dark) 0.35f else 0.28f)
            } else {
                colors.tertiaryContainer
            }
            val onHighlight = readableOn(
                if (contrastRatio(Color.White, highlight) >= contrastRatio(Color.Black, highlight)) Color.White else Color(0xFF141817),
                highlight,
                4.5f
            )

            val wallpaperContrastTarget = if (normalized.wallpaperType == "PHOTO") {
                lerp(wallpaper, Color.Black, normalized.dim.coerceIn(0f, 0.75f))
            } else wallpaper
            val dateChipBg = if (normalized.wallpaperType == "PHOTO") {
                headerOpaque.copy(alpha = 0.92f)
            } else {
                lerp(headerOpaque, wallpaper, if (depth) 0.25f else 0.35f)
            }
            val dateChipBgOpaque = dateChipBg.compositeOver(wallpaperContrastTarget)
            val dateChipText = readableOnAll(
                frameText,
                listOf(dateChipBg, dateChipBgOpaque),
                4.5f
            )
            val onWallpaper = readableOn(
                if (contrastRatio(Color.White, wallpaperContrastTarget) >= contrastRatio(Color.Black, wallpaperContrastTarget)) Color(0xFFF3F6F4) else Color(0xFF161B19),
                wallpaperContrastTarget,
                4.5f
            )

            val reactionBg = lerp(incoming.surface, wallpaperOpaqueBase(wallpaper, dark), 0.08f)
            val onReaction = readableOn(incoming.text, reactionBg, 4.5f)
            val reactionSelBg = lerp(outgoing.surface, accent, if (dark) 0.26f else 0.20f)
            val onReactionSel = readableOn(outgoing.text, reactionSelBg, 4.5f)

            val errorColor = readableOnAll(
                colors.error,
                listOf(headerOpaque, composerOpaque, incoming.surface, outgoing.surface),
                3f
            )

            return ChatPalette(
                wallpaper = wallpaper,
                header = header,
                composer = composer,
                input = base.input,
                accent = accent,
                onAccent = onAccent,
                frameText = frameText,
                frameMetadata = frameMetadata,
                divider = lerp(frameMetadata, headerOpaque, if (depth) 0.70f else 0.80f),
                incoming = incoming,
                outgoing = outgoing,
                wallpaperSecondary = wallpaperBottom,
                patternInk = patternInk,
                onWallpaper = onWallpaper,
                dateChipBackground = dateChipBg,
                dateChipText = dateChipText,
                highlightContainer = highlight,
                onHighlightContainer = onHighlight,
                reactionContainer = reactionBg,
                onReaction = onReaction,
                reactionSelectedContainer = reactionSelBg,
                onReactionSelected = onReactionSel,
                error = errorColor,
                isDepth = depth
            )
        }

        private fun wallpaperOpaqueBase(wallpaper: Color, dark: Boolean): Color =
            if (dark) lerp(wallpaper, Color.Black, 0.2f) else lerp(wallpaper, Color.White, 0.2f)

        private fun adaptSolidForMode(raw: Color, dark: Boolean): Color {
            val lum = raw.luminance()
            return when {
                dark && lum > 0.48f -> lerp(raw, Color(0xFF121817), 0.62f)
                !dark && lum < 0.14f -> lerp(raw, Color(0xFFE7ECEA), 0.68f)
                else -> raw
            }
        }

        private fun resolveBaseTokens(
            config: ChatAppearance,
            colors: ColorScheme,
            dark: Boolean,
            depth: Boolean,
            overrideAccent: Color?
        ): PresetTokens {
            if (config.usesAppColors) {
                val frame = if (depth) colors.surfaceContainerLow else colors.surface
                val composer = if (depth) colors.surfaceContainerLow else colors.surfaceContainer
                val input = if (depth) colors.surfaceContainerHighest else colors.surfaceContainerHigh
                val hue = overrideAccent ?: colors.primary
                val incoming = if (depth) (if (dark) colors.surfaceContainerHigh else colors.surfaceContainerLowest)
                else colors.surfaceVariant
                val outgoing = if (depth || overrideAccent != null)
                    lerp(colors.surface, hue, if (depth) 0.23f else if (dark) 0.18f else 0.10f)
                else colors.primaryContainer
                return PresetTokens(
                    wallpaper = colors.background,
                    wallpaperSecondary = lerp(colors.background, hue, if (dark) 0.14f else 0.09f),
                    patternInk = hue.copy(alpha = if (dark) 0.08f else 0.06f),
                    header = frame,
                    composer = composer,
                    input = input,
                    accent = hue,
                    incomingBubble = incoming,
                    outgoingBubble = outgoing,
                    highlightContainer = colors.tertiaryContainer
                )
            }

            val spec = presetTokens(config.preset, dark)
            val activeAccent = overrideAccent ?: spec.accent
            val depthAdj = if (depth) 0.04f else 0f
            val finalWallpaper = if (depth && config.preset in setOf("MINIMAL", "SUNSET", "PAPER")) {
                lerp(spec.wallpaper, if (dark) Color.Black else activeAccent, if (dark) 0.18f else 0.09f)
            } else spec.wallpaper
            val finalHeader = if (!depth && config.preset in setOf("DEPTH", "AMOLED", "OCEAN", "AURORA", "FOREST")) {
                lerp(spec.header, finalWallpaper, 0.35f)
            } else spec.header
            val finalComposer = if (!depth && config.preset in setOf("DEPTH", "AMOLED", "OCEAN", "AURORA", "FOREST")) {
                lerp(spec.composer, finalWallpaper, 0.20f)
            } else spec.composer
            val outgoing = if (overrideAccent != null) {
                lerp(spec.incomingBubble, activeAccent, if (dark) 0.34f else 0.22f)
            } else {
                lerp(spec.outgoingBubble, activeAccent, depthAdj)
            }
            return spec.copy(
                wallpaper = finalWallpaper,
                wallpaperSecondary = lerp(finalWallpaper, spec.wallpaperSecondary, 0.85f),
                patternInk = activeAccent.copy(alpha = if (dark) 0.10f else 0.08f),
                header = finalHeader,
                composer = finalComposer,
                accent = activeAccent,
                outgoingBubble = outgoing
            )
        }

        private fun presetTokens(preset: String, dark: Boolean): PresetTokens = when (preset) {
            "DEPTH" -> if (dark) PresetTokens(
                wallpaper = Color(0xFF0C1412),
                wallpaperSecondary = Color(0xFF10201B),
                patternInk = Color(0x1A4CD4A4),
                header = Color(0xFF13201C),
                composer = Color(0xFF13201C),
                input = Color(0xFF1C2E28),
                accent = Color(0xFF4CD4A4),
                incomingBubble = Color(0xFF1A2824),
                outgoingBubble = Color(0xFF154738),
                highlightContainer = Color(0xFF225C49)
            ) else PresetTokens(
                wallpaper = Color(0xFFDFE8E2),
                wallpaperSecondary = Color(0xFFCFE0D6),
                patternInk = Color(0x160F7B58),
                header = Color(0xFFF3F7F4),
                composer = Color(0xFFF3F7F4),
                input = Color(0xFFE3ECE6),
                accent = Color(0xFF0F7B58),
                incomingBubble = Color(0xFFFFFFFF),
                outgoingBubble = Color(0xFFD2EFE0),
                highlightContainer = Color(0xFFB3DFCA)
            )

            "MINIMAL" -> if (dark) PresetTokens(
                wallpaper = Color(0xFF111312),
                wallpaperSecondary = Color(0xFF161918),
                patternInk = Color(0x0D8AA399),
                header = Color(0xFF171A19),
                composer = Color(0xFF171A19),
                input = Color(0xFF232725),
                accent = Color(0xFF7CD0A8),
                incomingBubble = Color(0xFF202422),
                outgoingBubble = Color(0xFF203D31),
                highlightContainer = Color(0xFF2B5041)
            ) else PresetTokens(
                wallpaper = Color(0xFFF6F7F6),
                wallpaperSecondary = Color(0xFFEDF1EE),
                patternInk = Color(0x0A2D6A4F),
                header = Color(0xFFFFFFFF),
                composer = Color(0xFFFFFFFF),
                input = Color(0xFFEFF2F0),
                accent = Color(0xFF2D6A4F),
                incomingBubble = Color(0xFFECEFED),
                outgoingBubble = Color(0xFFDDEBE4),
                highlightContainer = Color(0xFFC2DDD0)
            )

            "AMOLED" -> if (dark) PresetTokens(
                wallpaper = Color(0xFF000000),
                wallpaperSecondary = Color(0xFF050A09),
                patternInk = Color(0x1A42E3B4),
                header = Color(0xFF0B0E0D),
                composer = Color(0xFF0B0E0D),
                input = Color(0xFF161B19),
                accent = Color(0xFF42E3B4),
                incomingBubble = Color(0xFF141917),
                outgoingBubble = Color(0xFF0B3D32),
                highlightContainer = Color(0xFF145446)
            ) else PresetTokens(
                wallpaper = Color(0xFFF2F5F7),
                wallpaperSecondary = Color(0xFFE5ECF0),
                patternInk = Color(0x120D6E59),
                header = Color(0xFFFFFFFF),
                composer = Color(0xFFFFFFFF),
                input = Color(0xFFE6ECF0),
                accent = Color(0xFF0D6E59),
                incomingBubble = Color(0xFFFFFFFF),
                outgoingBubble = Color(0xFFD1ECE5),
                highlightContainer = Color(0xFFB1DDD1)
            )

            "OCEAN" -> if (dark) PresetTokens(
                wallpaper = Color(0xFF0A151E),
                wallpaperSecondary = Color(0xFF0E2130),
                patternInk = Color(0x1A5CC8F2),
                header = Color(0xFF10212E),
                composer = Color(0xFF10212E),
                input = Color(0xFF183042),
                accent = Color(0xFF5CC8F2),
                incomingBubble = Color(0xFF172B3B),
                outgoingBubble = Color(0xFF114861),
                highlightContainer = Color(0xFF1A6080)
            ) else PresetTokens(
                wallpaper = Color(0xFFDFECF2),
                wallpaperSecondary = Color(0xFFCDE1EC),
                patternInk = Color(0x160D698B),
                header = Color(0xFFF2F7FA),
                composer = Color(0xFFF2F7FA),
                input = Color(0xFFE0ECF2),
                accent = Color(0xFF0D698B),
                incomingBubble = Color(0xFFFFFFFF),
                outgoingBubble = Color(0xFFCCE7F5),
                highlightContainer = Color(0xFFAAD6EC)
            )

            "AURORA" -> if (dark) PresetTokens(
                wallpaper = Color(0xFF110F1D),
                wallpaperSecondary = Color(0xFF161B2E),
                patternInk = Color(0x1C8EE2F5),
                header = Color(0xFF181529),
                composer = Color(0xFF181529),
                input = Color(0xFF231F3A),
                accent = Color(0xFF9F90FF),
                incomingBubble = Color(0xFF211D36),
                outgoingBubble = Color(0xFF2E2759),
                highlightContainer = Color(0xFF3E3575)
            ) else PresetTokens(
                wallpaper = Color(0xFFE7E3F3),
                wallpaperSecondary = Color(0xFFD6ECEF),
                patternInk = Color(0x165E46B8),
                header = Color(0xFFF7F5FC),
                composer = Color(0xFFF7F5FC),
                input = Color(0xFFE9E4F5),
                accent = Color(0xFF5E46B8),
                incomingBubble = Color(0xFFFFFFFF),
                outgoingBubble = Color(0xFFDFD8FA),
                highlightContainer = Color(0xFFC9BDF5)
            )

            "FOREST" -> if (dark) PresetTokens(
                wallpaper = Color(0xFF0D150F),
                wallpaperSecondary = Color(0xFF122116),
                patternInk = Color(0x1A76CF8B),
                header = Color(0xFF132016),
                composer = Color(0xFF132016),
                input = Color(0xFF1C2E20),
                accent = Color(0xFF76CF8B),
                incomingBubble = Color(0xFF1B2A1E),
                outgoingBubble = Color(0xFF1D4728),
                highlightContainer = Color(0xFF285F36)
            ) else PresetTokens(
                wallpaper = Color(0xFFDEE7DC),
                wallpaperSecondary = Color(0xFFCDDDCA),
                patternInk = Color(0x162B6E3F),
                header = Color(0xFFF3F6F1),
                composer = Color(0xFFF3F6F1),
                input = Color(0xFFE1E9DF),
                accent = Color(0xFF2B6E3F),
                incomingBubble = Color(0xFFFFFFFF),
                outgoingBubble = Color(0xFFD2E7CE),
                highlightContainer = Color(0xFFB5D8AE)
            )

            "SUNSET" -> if (dark) PresetTokens(
                wallpaper = Color(0xFF1B1211),
                wallpaperSecondary = Color(0xFF281714),
                patternInk = Color(0x18FF9678),
                header = Color(0xFF221615),
                composer = Color(0xFF221615),
                input = Color(0xFF31201E),
                accent = Color(0xFFFF9678),
                incomingBubble = Color(0xFF2C1E1C),
                outgoingBubble = Color(0xFF5B2821),
                highlightContainer = Color(0xFF75352C)
            ) else PresetTokens(
                wallpaper = Color(0xFFF6E9E2),
                wallpaperSecondary = Color(0xFFEFD9CD),
                patternInk = Color(0x14B84B32),
                header = Color(0xFFFDF7F4),
                composer = Color(0xFFFDF7F4),
                input = Color(0xFFF1E3DC),
                accent = Color(0xFFB84B32),
                incomingBubble = Color(0xFFFFFFFF),
                outgoingBubble = Color(0xFFF9D9CC),
                highlightContainer = Color(0xFFF3BFAA)
            )

            "PAPER" -> if (dark) PresetTokens(
                wallpaper = Color(0xFF191612),
                wallpaperSecondary = Color(0xFF221D17),
                patternInk = Color(0x14D6B489),
                header = Color(0xFF201C17),
                composer = Color(0xFF201C17),
                input = Color(0xFF2C261F),
                accent = Color(0xFFD6B489),
                incomingBubble = Color(0xFF28221C),
                outgoingBubble = Color(0xFF423626),
                highlightContainer = Color(0xFF564733)
            ) else PresetTokens(
                wallpaper = Color(0xFFF4EFE6),
                wallpaperSecondary = Color(0xFFE9E1D2),
                patternInk = Color(0x126B5335),
                header = Color(0xFFFAF7F1),
                composer = Color(0xFFFAF7F1),
                input = Color(0xFFECE5D8),
                accent = Color(0xFF6B5335),
                incomingBubble = Color(0xFFFFFDF8),
                outgoingBubble = Color(0xFFE5DEC9),
                highlightContainer = Color(0xFFD4C9AC)
            )

            "SAGE" -> if (dark) PresetTokens(
                wallpaper = Color(0xFF101613),
                wallpaperSecondary = Color(0xFF141D18),
                patternInk = Color(0x147AD0A8),
                header = Color(0xFF151C18),
                composer = Color(0xFF151C18),
                input = Color(0xFF202A24),
                accent = Color(0xFF7AD0A8),
                incomingBubble = Color(0xFF1D2621),
                outgoingBubble = Color(0xFF1E4434),
                highlightContainer = Color(0xFF295945)
            ) else PresetTokens(
                wallpaper = Color(0xFFE9EFEA),
                wallpaperSecondary = Color(0xFFDCE6DF),
                patternInk = Color(0x123A725A),
                header = Color(0xFFF7FAF8),
                composer = Color(0xFFF7FAF8),
                input = Color(0xFFE5EDE7),
                accent = Color(0xFF3A725A),
                incomingBubble = Color(0xFFFFFFFF),
                outgoingBubble = Color(0xFFD7EAE0),
                highlightContainer = Color(0xFFBBD9C9)
            )

            "VIOLET" -> if (dark) PresetTokens(
                wallpaper = Color(0xFF14111B),
                wallpaperSecondary = Color(0xFF1B1626),
                patternInk = Color(0x16BA9EFF),
                header = Color(0xFF1A1623),
                composer = Color(0xFF1A1623),
                input = Color(0xFF262033),
                accent = Color(0xFFBA9EFF),
                incomingBubble = Color(0xFF221D2E),
                outgoingBubble = Color(0xFF372C57),
                highlightContainer = Color(0xFF493B72)
            ) else PresetTokens(
                wallpaper = Color(0xFFECE8F4),
                wallpaperSecondary = Color(0xFFE0DAEE),
                patternInk = Color(0x126B4BA8),
                header = Color(0xFFF9F7FD),
                composer = Color(0xFFF9F7FD),
                input = Color(0xFFE9E4F2),
                accent = Color(0xFF6B4BA8),
                incomingBubble = Color(0xFFFFFFFF),
                outgoingBubble = Color(0xFFE2D9F5),
                highlightContainer = Color(0xFFCCC0EC)
            )

            else -> presetTokens("MINIMAL", dark)
        }

        fun bubbleColors(
            surface: Color,
            accent: Color,
            colors: ColorScheme,
            gradient: Boolean = false
        ): ChatBubblePalette {
            val bubbleDark = contrastRatio(Color.White, surface) >= contrastRatio(Color.Black, surface)
            val baseText = if (bubbleDark) Color(0xFFF3F6F4) else Color(0xFF161918)
            val text = readableOn(baseText, surface, 4.5f)
            val metadata = readableOn(lerp(text, surface, 0.25f), surface, 4.5f)
            val quote = lerp(surface, if (bubbleDark) Color.White else Color.Black, if (bubbleDark) 0.08f else 0.05f)
            val quoteText = readableOn(text, quote, 4.5f)
            val quoteMetadata = readableOn(lerp(quoteText, quote, 0.25f), quote, 4.5f)
            val secondary = if (gradient) {
                lerp(surface, accent, if (bubbleDark) 0.16f else 0.11f)
            } else surface
            return ChatBubblePalette(
                surface = surface,
                text = text,
                metadata = metadata,
                accent = readableOn(accent, surface, 3f),
                quote = quote,
                quoteAccent = readableOn(accent, quote, 3f),
                quoteText = quoteText,
                quoteMetadata = quoteMetadata,
                surfaceSecondary = secondary
            )
        }

        private fun bubbleColors(
            surface: Color,
            accent: Color,
            colors: ColorScheme,
            dark: Boolean,
            gradient: Boolean
        ): ChatBubblePalette = bubbleColors(surface, accent, colors, gradient)
    }
}

@Composable
fun rememberChatPalette(config: ChatAppearance): ChatPalette {
    val colors = MaterialTheme.colorScheme
    return remember(config, colors) { ChatPalette.resolve(config, colors) }
}

fun contrastRatio(foreground: Color, background: Color): Float {
    val a = foreground.luminance()
    val b = background.luminance()
    return (max(a, b) + 0.05f) / (min(a, b) + 0.05f)
}

private fun bestContrastInk(background: Color): Color =
    if (contrastRatio(Color.White, background) >= contrastRatio(Color.Black, background)) Color.White else Color(0xFF0E1412)

fun readableOn(preferred: Color, background: Color, minContrast: Float = 4.5f): Color {
    if (contrastRatio(preferred, background) >= minContrast) return preferred
    val target = if (contrastRatio(Color.White, background) >= contrastRatio(Color.Black, background)) Color.White else Color.Black
    var best = target
    for (step in 1..24) {
        val candidate = lerp(preferred, target, step / 24f)
        if (contrastRatio(candidate, background) >= minContrast) { best = candidate; break }
    }
    return best
}

fun readableOnAll(preferred: Color, backgrounds: List<Color>, minContrast: Float = 4.5f): Color {
    if (backgrounds.all { contrastRatio(preferred, it) >= minContrast }) return preferred
    val whiteMin = backgrounds.minOf { contrastRatio(Color.White, it) }
    val blackMin = backgrounds.minOf { contrastRatio(Color.Black, it) }
    val target = if (whiteMin >= blackMin) Color.White else Color.Black
    for (step in 1..28) {
        val candidate = lerp(preferred, target, step / 28f)
        if (backgrounds.all { contrastRatio(candidate, it) >= minContrast }) return candidate
    }
    return target
}

fun chatBubbleShape(compact: Boolean, isOutgoing: Boolean, startsGroup: Boolean, endsGroup: Boolean): Shape =
    chatBubbleShape(
        style = if (compact) "COMPACT" else "SOFT",
        customCornerDp = null,
        isOutgoing = isOutgoing,
        startsGroup = startsGroup,
        endsGroup = endsGroup
    )

fun chatBubbleShape(
    style: String,
    customCornerDp: Int?,
    isOutgoing: Boolean,
    startsGroup: Boolean,
    endsGroup: Boolean
): Shape {
    val (defaultOuter, defaultInner, defaultTail) = when (style) {
        "SHARP" -> Triple(6, 3, 2)
        "COMPACT" -> Triple(12, 5, 4)
        "PILL" -> Triple(24, 10, 6)
        else -> Triple(18, 7, 4)
    }
    val outer = (customCornerDp ?: defaultOuter).dp
    val inner = (customCornerDp?.let { maxOf(2, (it * 0.42f).toInt()) } ?: defaultInner).dp
    val tail = (customCornerDp?.let { minOf(it, defaultTail) } ?: defaultTail).dp
    return if (isOutgoing) {
        RoundedCornerShape(
            topStart = outer,
            topEnd = if (startsGroup) outer else inner,
            bottomStart = outer,
            bottomEnd = if (endsGroup) tail else inner
        )
    } else {
        RoundedCornerShape(
            topStart = if (startsGroup) outer else inner,
            topEnd = outer,
            bottomStart = if (endsGroup) tail else inner,
            bottomEnd = outer
        )
    }
}
