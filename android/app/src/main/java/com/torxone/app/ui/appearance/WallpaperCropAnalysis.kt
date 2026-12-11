package com.torxone.app.ui.appearance

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Computes multi-candidate accent extraction and luminance analysis strictly from the
 * currently visible cropped region of an already imported private wallpaper asset.
 * Never touches the network or logs user photo identifiers/URIs.
 */
internal suspend fun WallpaperAssetStorage.analyzeCropAccent(
    assetId: String,
    crop: WallpaperCrop,
    viewportAspect: Float
): WallpaperAccentAnalysis? = withContext(Dispatchers.IO) {
    val bitmap = decode(assetId, maxDimension = 240) ?: return@withContext null
    try {
        val bounds = crop.samplingBounds(bitmap.width, bitmap.height, viewportAspect)
        val w = (bounds.right - bounds.left).coerceAtLeast(1)
        val h = (bounds.bottom - bounds.top).coerceAtLeast(1)
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, bounds.left, bounds.top, w, h)
        WallpaperAccent.analyze(pixels)
    } finally {
        bitmap.recycle()
    }
}
