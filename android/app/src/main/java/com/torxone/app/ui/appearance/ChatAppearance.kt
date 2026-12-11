package com.torxone.app.ui.appearance

import com.torxone.app.data.entity.ConversationAppearanceEntity
import com.torxone.app.ui.theme.TorXAccent
import com.torxone.app.ui.theme.TorXTypographyScale
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class ChatAppearance(
    val version: Int = 1,
    val preset: String = "GRAPHITE",
    val style: String = defaultStyleForPreset(preset),
    val accentId: String? = null,
    val wallpaperType: String = "NONE",
    val wallpaperAssetId: String? = null,
    val wallpaperTintHex: String? = null,
    val patternStyle: String = "AUTO",
    val dim: Float = 0.2f,
    val blur: Float = 0f,
    val bubbleStyle: String = "SOFT",
    val bubbleCornerRadiusDp: Int? = null,
    val incomingBubbleHex: String? = null,
    val outgoingBubbleHex: String? = null,
    val bubbleGradient: Boolean = false,
    val surfaceStyle: String = "TONAL",
    val motionMode: String = "STANDARD",
    val parallaxStrength: Float = 0.3f,
    val photoZoom: Float = 1f,
    val photoPanX: Float = 0f,
    val photoPanY: Float = 0f,
    val photoAccentId: String? = null,
    val fontScaleOverride: String? = null
) {
    val isDepth: Boolean get() = style == "DEPTH"

    /**
     * When true, chat chrome follows the app-level palette (Material You Dynamic Colors
     * on API 31+ if enabled, or TorX Brand fallback). Any explicitly selected look,
     * accent, photo accent, or custom bubble tint prevents dynamic colors from overwriting
     * the user's manual chat palette choice.
     */
    val usesAppColors: Boolean
        get() = preset == "GRAPHITE" &&
            accentId == null &&
            photoAccentId == null &&
            incomingBubbleHex == null &&
            outgoingBubbleHex == null &&
            wallpaperTintHex == null

    val effectiveAccentId: String?
        get() = accentId ?: photoAccentId?.takeIf { wallpaperType == "PHOTO" }

    fun normalized(): ChatAppearance {
        val safePreset = preset.takeIf { it in presets } ?: "GRAPHITE"
        val safeStyle = style.takeIf { it in styles } ?: defaultStyleForPreset(safePreset)
        val safeWallpaper = wallpaperType.takeIf { it in wallpapers } ?: "NONE"
        val safeAsset = wallpaperAssetId?.takeIf {
            safeWallpaper == "PHOTO" && it.matches(assetPattern)
        }
        val effectiveWallpaper = if (safeWallpaper == "PHOTO" && safeAsset == null && wallpaperAssetId != null) "NONE" else safeWallpaper
        val safePattern = patternStyle.takeIf { it in patterns } ?: "AUTO"
        val safeSurface = surfaceStyle.takeIf { it in surfaceStyles } ?: "TONAL"
        val safeBubbleStyle = bubbleStyle.takeIf { it in bubbles } ?: "SOFT"
        val safeFontScale = fontScaleOverride
            ?.takeIf { it in fontScales }
            ?.let { TorXTypographyScale.storageValue(it) }
        return copy(
            version = 1,
            preset = safePreset,
            style = safeStyle,
            accentId = accentId?.takeIf { id -> TorXAccent.entries.any { it.name == id } },
            wallpaperType = effectiveWallpaper,
            wallpaperAssetId = safeAsset,
            wallpaperTintHex = sanitizeHex(wallpaperTintHex),
            patternStyle = safePattern,
            dim = (if (dim.isFinite()) dim else 0.2f).coerceIn(0f, 0.75f),
            blur = (if (blur.isFinite()) blur else 0f).coerceIn(0f, 24f),
            bubbleStyle = safeBubbleStyle,
            bubbleCornerRadiusDp = bubbleCornerRadiusDp?.coerceIn(4, 24),
            incomingBubbleHex = sanitizeHex(incomingBubbleHex),
            outgoingBubbleHex = sanitizeHex(outgoingBubbleHex),
            bubbleGradient = bubbleGradient,
            surfaceStyle = safeSurface,
            motionMode = motionMode.takeIf { it in motions } ?: "STANDARD",
            parallaxStrength = (if (parallaxStrength.isFinite()) parallaxStrength else 0.3f).coerceIn(0f, 1f),
            photoZoom = (if (photoZoom.isFinite()) photoZoom else 1f).coerceIn(1f, 4f),
            photoPanX = (if (photoPanX.isFinite()) photoPanX else 0f).coerceIn(-1f, 1f),
            photoPanY = (if (photoPanY.isFinite()) photoPanY else 0f).coerceIn(-1f, 1f),
            photoAccentId = photoAccentId?.takeIf { id -> effectiveWallpaper == "PHOTO" && TorXAccent.entries.any { it.name == id } },
            fontScaleOverride = safeFontScale
        )
    }

    /** Switch starting preset look while keeping independent photo/font choices intact when compatible. */
    fun withStartingLook(lookPreset: String): ChatAppearance {
        val target = lookPreset.takeIf { it in presets } ?: "DEPTH"
        return copy(
            preset = target,
            style = defaultStyleForPreset(target),
            accentId = null,
            wallpaperType = if (wallpaperType == "PHOTO" && wallpaperAssetId != null) "PHOTO" else "NONE",
            wallpaperTintHex = null,
            patternStyle = "AUTO",
            incomingBubbleHex = null,
            outgoingBubbleHex = null
        ).normalized()
    }

    /** Clear advanced overrides back to the active preset look. */
    fun withoutCustomOverrides(): ChatAppearance = ChatAppearance(
        preset = preset,
        style = style
    ).normalized()

    companion object {
        /** Eight curated starting looks exposed in the primary theme gallery. */
        val curatedLooks = listOf("DEPTH", "MINIMAL", "AMOLED", "OCEAN", "AURORA", "FOREST", "SUNSET", "PAPER")
        val presets = curatedLooks + listOf("GRAPHITE", "SAGE", "VIOLET")
        val styles = listOf("DEPTH", "MINIMAL")
        val wallpapers = listOf("NONE", "SOLID", "GRADIENT", "PATTERN", "WARM", "COOL", "PHOTO")
        val patterns = listOf("AUTO", "TOPO", "DOTS", "GRID", "WAVES", "NONE")
        val bubbles = listOf("SOFT", "COMPACT", "SHARP", "PILL")
        val surfaceStyles = listOf("TONAL", "ELEVATED", "GLASS")
        val motions = listOf("FULL", "STANDARD", "REDUCED")
        val fontScales = listOf("SMALL", "MEDIUM", "LARGE", "EXTRA_LARGE")
        val assetPattern = Regex("[0-9a-f]{32}")

        private val hexPattern = Regex("^#[0-9A-Fa-f]{6}$")

        fun sanitizeHex(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val candidate = raw.trim().let { if (it.startsWith("#")) it else "#$it" }
            return if (candidate.matches(hexPattern)) candidate.uppercase() else null
        }

        fun defaultStyleForPreset(preset: String): String = when (preset) {
            "DEPTH", "AMOLED", "OCEAN", "AURORA", "FOREST" -> "DEPTH"
            else -> "MINIMAL"
        }

        fun lookDisplayName(preset: String): String = when (preset) {
            "AMOLED" -> "AMOLED"
            "GRAPHITE" -> "Default"
            else -> preset.lowercase().replaceFirstChar { it.titlecase() }
        }

        fun lookSubtitle(preset: String): String = when (preset) {
            "DEPTH" -> "Layered emerald depth"
            "MINIMAL" -> "Clean & distraction-free"
            "AMOLED" -> "True black contrast"
            "OCEAN" -> "Deep blue & sea teal"
            "AURORA" -> "Violet & glacial cyan"
            "FOREST" -> "Botanical canopy green"
            "SUNSET" -> "Warm coral & amber"
            "PAPER" -> "Warm linen & ink"
            "SAGE" -> "Soft sage neutral"
            "VIOLET" -> "Muted plum"
            else -> "Follows app theme"
        }

        fun legacyOverrides(legacy: ConversationAppearanceEntity?): Boolean = legacy != null && (
            legacy.theme != "SYSTEM" ||
                (!legacy.wallpaper.isNullOrBlank() && legacy.wallpaper != "NONE") ||
                legacy.bubbleStyle != "ROUNDED"
            )

        fun fromLegacy(legacy: ConversationAppearanceEntity?): ChatAppearance {
            if (legacy == null) return ChatAppearance()
            val mappedPreset = when (legacy.theme) {
                "OCEAN" -> "OCEAN"
                "FOREST" -> "FOREST"
                else -> "GRAPHITE"
            }
            val mappedAccent = when (legacy.theme) {
                "OCEAN" -> "OCEAN"
                "FOREST" -> "EMERALD"
                else -> null
            }
            return ChatAppearance(
                preset = mappedPreset,
                style = "MINIMAL",
                accentId = mappedAccent,
                wallpaperType = when (legacy.wallpaper) {
                    "WARM" -> "WARM"
                    "COOL" -> "COOL"
                    else -> "NONE"
                },
                bubbleStyle = if (legacy.bubbleStyle == "SQUARE") "COMPACT" else "SOFT"
            ).normalized()
        }
    }
}

@Serializable
data class AppearanceRecord(
    val version: Int = 1,
    val inherit: Boolean = false,
    val preferLocal: Boolean = false,
    val config: ChatAppearance? = null
)

data class ResolvedChatAppearance(
    val config: ChatAppearance,
    val inheritsDefault: Boolean,
    val wallpaperRejected: Boolean = false
)

object AppearanceCodec {
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    fun encode(config: ChatAppearance): String = json.encodeToString(config.normalized())

    fun decode(raw: String?): ChatAppearance {
        val parsed = raw?.let { runCatching { json.decodeFromString<ChatAppearance>(it) }.getOrNull() }
        return if (parsed?.version == 1) parsed.normalized() else ChatAppearance()
    }

    fun canCleanGlobal(raw: String?): Boolean =
        raw == null || raw.let { runCatching { json.decodeFromString<ChatAppearance>(it) }.getOrNull() }?.version == 1

    fun encodeRecord(record: AppearanceRecord): String = json.encodeToString(record)

    fun record(raw: String?): AppearanceRecord? =
        raw?.let { runCatching { json.decodeFromString<AppearanceRecord>(it) }.getOrNull() }

    fun resolve(
        raw: String?,
        global: ChatAppearance,
        legacy: ConversationAppearanceEntity?,
        shared: ResolvedChatAppearance? = null
    ): ResolvedChatAppearance {
        val record = record(raw)
        if (shared != null && !(record?.version == 1 && record.preferLocal)) return shared
        if (raw != null) {
            return if (record?.version == 1 && !record.inherit && record.config != null && record.config.version == 1) {
                ResolvedChatAppearance(record.config.normalized(), false)
            } else {
                ResolvedChatAppearance(global, true)
            }
        }
        return if (ChatAppearance.legacyOverrides(legacy)) {
            ResolvedChatAppearance(ChatAppearance.fromLegacy(legacy), false)
        } else {
            ResolvedChatAppearance(global, true)
        }
    }
}
