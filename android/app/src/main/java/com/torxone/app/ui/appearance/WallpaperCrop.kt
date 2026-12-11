package com.torxone.app.ui.appearance

import androidx.compose.ui.graphics.Color
import com.torxone.app.ui.theme.TorXAccent
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal data class WallpaperCrop(val zoom: Float = 1f, val panX: Float = 0f, val panY: Float = 0f) {
    fun placement(
        imageWidth: Int,
        imageHeight: Int,
        viewportWidth: Float,
        viewportHeight: Float
    ): WallpaperPlacement {
        val safeW = imageWidth.coerceAtLeast(1).toFloat()
        val safeH = imageHeight.coerceAtLeast(1).toFloat()
        val safeVw = viewportWidth.coerceAtLeast(1f)
        val safeVh = viewportHeight.coerceAtLeast(1f)
        val baseScale = max(safeVw / safeW, safeVh / safeH)
        val scale = baseScale * (zoom.takeIf { it.isFinite() }?.coerceIn(1f, 4f) ?: 1f)
        val renderedW = safeW * scale
        val renderedH = safeH * scale
        val slackX = ((renderedW - safeVw) / 2f).coerceAtLeast(0f)
        val slackY = ((renderedH - safeVh) / 2f).coerceAtLeast(0f)
        val px = panX.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
        val py = panY.takeIf { it.isFinite() }?.coerceIn(-1f, 1f) ?: 0f
        val x = (safeVw - renderedW) / 2f + px * slackX
        val y = (safeVh - renderedH) / 2f + py * slackY
        return WallpaperPlacement(x, y, renderedW, renderedH, scale)
    }

    fun samplingBounds(imageWidth: Int, imageHeight: Int, aspectRatio: Float): WallpaperSampleBounds {
        val safeW = imageWidth.coerceAtLeast(1)
        val safeH = imageHeight.coerceAtLeast(1)
        val vw = aspectRatio.takeIf { it.isFinite() }?.coerceIn(0.25f, 4f)?.times(100f) ?: (9f / 16f * 100f)
        val vh = 100f
        val p = placement(safeW, safeH, vw, vh)
        val left = ((-p.x) / p.scale).toInt().coerceIn(0, safeW - 1)
        val top = ((-p.y) / p.scale).toInt().coerceIn(0, safeH - 1)
        val right = ((vw - p.x) / p.scale).toInt().coerceIn(left + 1, safeW)
        val bottom = ((vh - p.y) / p.scale).toInt().coerceIn(top + 1, safeH)
        return WallpaperSampleBounds(left, top, right, bottom)
    }
}

internal data class WallpaperPlacement(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val scale: Float
)

internal data class WallpaperSampleBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
)

internal fun ChatAppearance.wallpaperCrop() = WallpaperCrop(photoZoom, photoPanX, photoPanY)

internal data class WallpaperAccentAnalysis(
    val primaryAccent: TorXAccent,
    val candidates: List<TorXAccent>,
    val averageLightness: Float,
    val isMonochrome: Boolean,
    val recommendedDim: Float
)

internal object WallpaperAccent {
    private data class Tone(val hue: Float, val chroma: Float, val lightness: Float)

    private val chromaticAccents = TorXAccent.entries.filter { it != TorXAccent.GRAPHITE }
    private val accentTones: Map<TorXAccent, Tone> = chromaticAccents.associateWith { tone(Color(it.lightArgb)) }

    fun choose(pixels: IntArray): TorXAccent = analyze(pixels).primaryAccent

    fun analyze(pixels: IntArray): WallpaperAccentAnalysis {
        if (pixels.isEmpty()) {
            return WallpaperAccentAnalysis(TorXAccent.GRAPHITE, listOf(TorXAccent.GRAPHITE), 0.5f, true, 0.2f)
        }
        val votes = mutableMapOf<TorXAccent, Float>()
        val stride = max(1, pixels.size / 8192)
        var validCount = 0
        var lightnessSum = 0f
        var chromaticWeight = 0f

        var i = 0
        while (i < pixels.size) {
            val argb = pixels[i]
            i += stride
            val alpha = (argb ushr 24) and 0xFF
            if (alpha < 96) continue
            val t = tone(Color(argb))
            validCount++
            lightnessSum += t.lightness

            if (t.chroma < 0.14f || t.lightness < 0.08f || t.lightness > 0.94f) continue
            val toneComfort = (1f - abs(t.lightness - 0.50f) * 0.95f).coerceIn(0.25f, 1f)
            val chromaStrength = t.chroma.coerceIn(0.14f, 0.92f)
            val pixelWeight = toneComfort * chromaStrength
            chromaticWeight += pixelWeight

            var bestAccent: TorXAccent? = null
            var bestDist = 42f
            for ((accent, target) in accentTones) {
                val rawDiff = abs(t.hue - target.hue)
                val hueDist = min(rawDiff, 360f - rawDiff)
                if (hueDist <= bestDist) {
                    bestDist = hueDist
                    bestAccent = accent
                }
            }
            if (bestAccent != null) {
                val affinity = 1f - (bestDist / 42f)
                val score = pixelWeight * (0.4f + 0.6f * affinity)
                votes[bestAccent] = (votes[bestAccent] ?: 0f) + score
            }
        }

        val avgLight = if (validCount > 0) (lightnessSum / validCount).coerceIn(0f, 1f) else 0.5f
        val isMono = validCount == 0 || chromaticWeight < validCount * 0.03f || votes.isEmpty()
        val ranked = if (isMono) {
            listOf(TorXAccent.GRAPHITE)
        } else {
            val top = votes.maxOf { it.value }
            votes.entries
                .filter { it.value >= top * 0.10f }
                .sortedByDescending { it.value }
                .map { it.key }
                .take(3)
                .ifEmpty { listOf(TorXAccent.GRAPHITE) }
        }

        val recDim = when {
            avgLight > 0.72f -> 0.34f
            avgLight > 0.48f -> 0.24f
            avgLight < 0.24f -> 0.14f
            else -> 0.20f
        }

        return WallpaperAccentAnalysis(
            primaryAccent = ranked.first(),
            candidates = ranked,
            averageLightness = avgLight,
            isMonochrome = isMono,
            recommendedDim = recDim
        )
    }

    private fun tone(color: Color): Tone {
        val r = color.red
        val g = color.green
        val b = color.blue
        val maxChannel = max(r, max(g, b))
        val minChannel = min(r, min(g, b))
        val lightness = (maxChannel + minChannel) / 2f
        val delta = maxChannel - minChannel
        val chroma = if (delta < 1e-5f) 0f else delta / (1f - abs(2f * lightness - 1f)).coerceAtLeast(1e-5f)
        val hue = if (delta < 1e-5f) 0f else {
            val raw = when (maxChannel) {
                r -> ((g - b) / delta) % 6f
                g -> ((b - r) / delta) + 2f
                else -> ((r - g) / delta) + 4f
            } * 60f
            if (raw < 0f) raw + 360f else raw
        }
        return Tone(hue = hue, chroma = chroma.coerceIn(0f, 1f), lightness = lightness.coerceIn(0f, 1f))
    }
}
