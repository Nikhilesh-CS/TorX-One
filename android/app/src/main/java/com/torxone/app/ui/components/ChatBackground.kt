package com.torxone.app.ui.components

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.torxone.app.ui.appearance.ChatAppearance
import com.torxone.app.ui.appearance.ChatPalette
import com.torxone.app.ui.appearance.WallpaperAssetStorage
import com.torxone.app.ui.appearance.rememberDepthMotion
import com.torxone.app.ui.appearance.wallpaperCrop
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun ChatBackground(
    config: ChatAppearance,
    palette: ChatPalette,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val storage = remember(context) { WallpaperAssetStorage(context) }
    val normalized = remember(config) { config.normalized() }
    val depth = normalized.isDepth
    val motion = rememberDepthMotion(normalized)
    val density = LocalDensity.current

    var decodedBitmap by remember(normalized.wallpaperType, normalized.wallpaperAssetId) {
        mutableStateOf<Bitmap?>(null)
    }

    androidx.compose.runtime.LaunchedEffect(normalized.wallpaperType, normalized.wallpaperAssetId) {
        if (normalized.wallpaperType == "PHOTO" && normalized.wallpaperAssetId != null) {
            val loaded = try {
                withContext(Dispatchers.IO) { storage.decode(normalized.wallpaperAssetId, maxDimension = 1600) }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                null
            }
            decodedBitmap = loaded
        } else {
            decodedBitmap = null
        }
    }

    DisposableEffect(decodedBitmap) {
        val current = decodedBitmap
        onDispose {
            // Compose ImageBitmap releases when GC runs; do not recycle early if still drawn.
            @Suppress("UNUSED_EXPRESSION")
            current
        }
    }

    val useGradient = normalized.wallpaperType in setOf("GRADIENT", "WARM", "COOL") ||
        (depth && normalized.wallpaperType != "SOLID")
    val baseBrush = remember(palette.wallpaper, palette.wallpaperSecondary, useGradient) {
        if (useGradient) {
            Brush.verticalGradient(listOf(palette.wallpaper, palette.wallpaperSecondary))
        } else {
            Brush.verticalGradient(listOf(palette.wallpaper, palette.wallpaper))
        }
    }

    val resolvedPattern = when {
        normalized.patternStyle == "NONE" -> "NONE"
        normalized.patternStyle != "AUTO" -> normalized.patternStyle
        normalized.wallpaperType == "PATTERN" -> "TOPO"
        depth -> "TOPO"
        else -> "NONE"
    }

    BoxWithConstraints(
        modifier = modifier
            .background(baseBrush)
    ) {
        val vwPx = with(density) { maxWidth.toPx().coerceAtLeast(1f) }
        val vhPx = with(density) { maxHeight.toPx().coerceAtLeast(1f) }
        val bitmap = decodedBitmap

        if (normalized.wallpaperType == "PHOTO" && bitmap != null && bitmap.width > 0 && bitmap.height > 0) {
            val crop = normalized.wallpaperCrop()
            val placement = crop.placement(bitmap.width, bitmap.height, vwPx, vhPx)
            val parallaxShift = if (!motion.reduced.value && depth) {
                val maxPanPx = with(density) { 10.dp.toPx() } * normalized.parallaxStrength
                Offset(motion.offset.value.x * maxPanPx, motion.offset.value.y * maxPanPx)
            } else {
                Offset.Zero
            }
            val blurModifier = if (normalized.blur > 0.5f && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val radiusPx = with(density) { normalized.blur.coerceIn(0f, 24f).dp.toPx() }
                Modifier.graphicsLayer {
                    renderEffect = android.graphics.RenderEffect.createBlurEffect(
                        radiusPx,
                        radiusPx,
                        android.graphics.Shader.TileMode.CLAMP
                    ).asComposeRenderEffect()
                }
            } else {
                Modifier
            }
            val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
            Image(
                bitmap = imageBitmap,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier
                    .offset {
                        IntOffset(
                            (placement.x + parallaxShift.x).roundToInt(),
                            (placement.y + parallaxShift.y).roundToInt()
                        )
                    }
                    .requiredSize(
                        width = with(density) { placement.width.toDp() },
                        height = with(density) { placement.height.toDp() }
                    )
                    .then(blurModifier)
            )
            // Pre-API 31 blur tonal mist fallback + configurable dim scrim keeps text readable.
            val preApi31MistAlpha = if (normalized.blur > 0.5f && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                (normalized.blur / 24f * 0.28f).coerceIn(0f, 0.28f)
            } else 0f
            if (normalized.dim > 0.005f || preApi31MistAlpha > 0f) {
                Canvas(Modifier.fillMaxSize()) {
                    if (normalized.dim > 0.005f) {
                        drawRect(Color.Black.copy(alpha = normalized.dim.coerceIn(0f, 0.75f)))
                    }
                    if (preApi31MistAlpha > 0f) {
                        drawRect(palette.wallpaper.copy(alpha = preApi31MistAlpha))
                    }
                }
            }
        }

        // Depth radial glow + deterministic geometric vector patterns (no animation required).
        if (depth || resolvedPattern != "NONE") {
            val parallax = if (!motion.reduced.value && depth) {
                val maxShift = with(density) { 12.dp.toPx() } * normalized.parallaxStrength
                Offset(motion.offset.value.x * maxShift, motion.offset.value.y * maxShift)
            } else Offset.Zero

            val glowCenterFraction = if (depth) 0.34f else 0.5f
            val ink = palette.patternInk
            val glowColor = palette.accent.copy(alpha = if (depth) 0.09f else 0.04f)
            Canvas(Modifier.fillMaxSize()) {
                if (depth) {
                    val glowCenter = Offset(
                        x = size.width * 0.5f + parallax.x * 0.5f,
                        y = size.height * glowCenterFraction + parallax.y * 0.5f
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(glowColor, Color.Transparent),
                            center = glowCenter,
                            radius = maxOf(size.width, size.height) * 0.65f
                        ),
                        center = glowCenter,
                        radius = maxOf(size.width, size.height) * 0.65f
                    )
                }

                when (resolvedPattern) {
                    "TOPO" -> drawTopoPattern(ink, parallax)
                    "DOTS" -> drawDotsPattern(ink, parallax * 0.6f)
                    "GRID" -> drawGridPattern(ink, parallax * 0.6f)
                    "WAVES" -> drawWavesPattern(ink, parallax * 0.7f)
                }

                if (depth) {
                    // Top & bottom subtle recess vignette so header and composer float cleanly above wallpaper.
                    drawRect(
                        brush = Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.07f),
                            0.14f to Color.Transparent,
                            0.86f to Color.Transparent,
                            1f to Color.Black.copy(alpha = 0.08f)
                        )
                    )
                }
            }
        }
    }
}

private fun DrawScope.drawTopoPattern(ink: Color, shift: Offset) {
    val stroke = Stroke(width = 1.1.dp.toPx())
    val c1 = Offset(size.width * 0.82f + shift.x, size.height * 0.22f + shift.y)
    for (i in 1..4) {
        drawCircle(color = ink, radius = size.minDimension * (0.18f + i * 0.11f), center = c1, style = stroke)
    }
    val c2 = Offset(size.width * 0.16f - shift.x * 0.7f, size.height * 0.78f - shift.y * 0.7f)
    for (i in 1..3) {
        drawCircle(color = ink, radius = size.minDimension * (0.14f + i * 0.12f), center = c2, style = stroke)
    }
}

private fun DrawScope.drawDotsPattern(ink: Color, shift: Offset) {
    val spacing = 22.dp.toPx()
    val radius = 1.4.dp.toPx()
    val offX = ((shift.x % spacing) + spacing) % spacing
    val offY = ((shift.y % spacing) + spacing) % spacing
    var y = offY - spacing
    var row = 0
    while (y <= size.height + spacing) {
        var x = offX - spacing + if (row % 2 == 1) spacing * 0.5f else 0f
        while (x <= size.width + spacing) {
            drawCircle(color = ink, radius = radius, center = Offset(x, y))
            x += spacing
        }
        y += spacing
        row++
    }
}

private fun DrawScope.drawGridPattern(ink: Color, shift: Offset) {
    val spacing = 28.dp.toPx()
    val strokeWidth = 0.8.dp.toPx()
    val offX = ((shift.x % spacing) + spacing) % spacing
    val offY = ((shift.y % spacing) + spacing) % spacing
    var x = offX
    while (x <= size.width) {
        drawLine(ink, Offset(x, 0f), Offset(x, size.height), strokeWidth = strokeWidth)
        x += spacing
    }
    var y = offY
    while (y <= size.height) {
        drawLine(ink, Offset(0f, y), Offset(size.width, y), strokeWidth = strokeWidth)
        y += spacing
    }
}

private fun DrawScope.drawWavesPattern(ink: Color, shift: Offset) {
    val stepY = 44.dp.toPx()
    val amp = 10.dp.toPx()
    val stroke = Stroke(width = 1.1.dp.toPx())
    val path = Path()
    var baseY = stepY * 0.6f + (shift.y % stepY)
    var index = 0
    while (baseY < size.height + stepY) {
        path.reset()
        var x = 0f
        val phase = index * 0.9f + shift.x * 0.02f
        path.moveTo(0f, baseY + sin(phase) * amp)
        val seg = maxOf(size.width / 12f, 16f)
        while (x <= size.width + seg) {
            val angle = phase + (x / size.width.coerceAtLeast(1f)) * 6.283f
            path.lineTo(x, baseY + sin(angle) * amp)
            x += seg
        }
        drawPath(path, color = ink, style = stroke)
        baseY += stepY
        index++
    }
}
