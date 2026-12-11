package com.torxone.app.ui.components

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.torxone.app.ui.appearance.ChatAppearance
import com.torxone.app.ui.appearance.ChatPalette
import com.torxone.app.ui.appearance.ColorSwatch
import com.torxone.app.ui.appearance.WallpaperAccentAnalysis
import com.torxone.app.ui.appearance.readableOn
import com.torxone.app.ui.theme.TorXAccent
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatAppearanceCustomizeSection(
    draft: ChatAppearance,
    darkTheme: Boolean,
    systemMotionReduced: Boolean,
    photoAnalysis: WallpaperAccentAnalysis?,
    onDraftChange: (ChatAppearance) -> Unit,
    onChoosePhoto: () -> Unit,
    onToggleCropAdjust: () -> Unit,
    adjustingCrop: Boolean,
    onRemovePhoto: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 1. Background & Wallpaper
            SectionHeader(
                title = "Background",
                showReset = draft.wallpaperType != "NONE" || draft.wallpaperTintHex != null || draft.patternStyle != "AUTO",
                onReset = {
                    if (draft.wallpaperType == "PHOTO") {
                        onRemovePhoto()
                    } else {
                        onDraftChange(
                            draft.copy(
                                wallpaperType = "NONE",
                                wallpaperTintHex = null,
                                patternStyle = "AUTO"
                            )
                        )
                    }
                }
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf(
                    "NONE" to "Theme default",
                    "SOLID" to "Solid",
                    "GRADIENT" to "Gradient",
                    "PATTERN" to "Pattern",
                    "WARM" to "Warm glow",
                    "COOL" to "Cool tint",
                    "PHOTO" to "Photo"
                ).forEach { (value, label) ->
                    FilterChip(
                        selected = draft.wallpaperType == value,
                        onClick = {
                            if (value == "PHOTO" && draft.wallpaperAssetId == null) {
                                onChoosePhoto()
                            } else {
                                onDraftChange(
                                    draft.copy(
                                        wallpaperType = value,
                                        wallpaperAssetId = if (value == "PHOTO") draft.wallpaperAssetId else null,
                                        photoAccentId = if (value == "PHOTO") draft.photoAccentId else null
                                    )
                                )
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                        label = { Text(label) }
                    )
                }
            }

            if (draft.wallpaperType in setOf("SOLID", "GRADIENT", "PATTERN")) {
                Text("Background color", style = MaterialTheme.typography.labelLarge)
                SwatchRow(
                    swatches = ChatPalette.solidWallpapers,
                    selectedHex = draft.wallpaperTintHex,
                    onSelectHex = { hex ->
                        onDraftChange(draft.copy(wallpaperTintHex = hex))
                    }
                )
            }

            // Pattern selector (available on both Depth and Minimal)
            Text("Pattern", style = MaterialTheme.typography.labelLarge)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf(
                    "AUTO" to "Auto",
                    "TOPO" to "Contours",
                    "DOTS" to "Dots",
                    "GRID" to "Grid",
                    "WAVES" to "Waves",
                    "NONE" to "Off"
                ).forEach { (value, label) ->
                    FilterChip(
                        selected = draft.patternStyle == value,
                        onClick = { onDraftChange(draft.copy(patternStyle = value)) },
                        modifier = Modifier.heightIn(min = 48.dp),
                        label = { Text(label) }
                    )
                }
            }

            if (draft.wallpaperType == "PHOTO") {
                PhotoWallpaperControls(
                    draft = draft,
                    darkTheme = darkTheme,
                    photoAnalysis = photoAnalysis,
                    adjustingCrop = adjustingCrop,
                    onDraftChange = onDraftChange,
                    onChoosePhoto = onChoosePhoto,
                    onToggleCropAdjust = onToggleCropAdjust,
                    onRemovePhoto = onRemovePhoto
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            // 2. Bubbles & Corners
            SectionHeader(
                title = "Messages & bubbles",
                showReset = draft.bubbleStyle != "SOFT" ||
                    draft.bubbleCornerRadiusDp != null ||
                    draft.incomingBubbleHex != null ||
                    draft.outgoingBubbleHex != null ||
                    draft.bubbleGradient,
                onReset = {
                    onDraftChange(
                        draft.copy(
                            bubbleStyle = "SOFT",
                            bubbleCornerRadiusDp = null,
                            incomingBubbleHex = null,
                            outgoingBubbleHex = null,
                            bubbleGradient = false
                        )
                    )
                }
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf(
                    "SOFT" to "Soft",
                    "COMPACT" to "Compact",
                    "SHARP" to "Angular",
                    "PILL" to "Rounded"
                ).forEach { (value, label) ->
                    FilterChip(
                        selected = draft.bubbleStyle == value,
                        onClick = { onDraftChange(draft.copy(bubbleStyle = value, bubbleCornerRadiusDp = null)) },
                        modifier = Modifier.heightIn(min = 48.dp),
                        label = { Text(label) }
                    )
                }
            }

            val effectiveRadius = draft.bubbleCornerRadiusDp ?: when (draft.bubbleStyle) {
                "SHARP" -> 6
                "COMPACT" -> 12
                "PILL" -> 24
                else -> 18
            }
            Column {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Corner roundness", style = MaterialTheme.typography.bodyMedium)
                    Text("${effectiveRadius} dp", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Slider(
                    value = effectiveRadius.toFloat(),
                    onValueChange = { onDraftChange(draft.copy(bubbleCornerRadiusDp = it.roundToInt().coerceIn(4, 24))) },
                    valueRange = 4f..24f
                )
            }

            Text("My messages", style = MaterialTheme.typography.labelLarge)
            SwatchRow(
                swatches = ChatPalette.bubbleSwatches,
                selectedHex = draft.outgoingBubbleHex,
                onSelectHex = { hex -> onDraftChange(draft.copy(outgoingBubbleHex = hex)) }
            )

            Text("Incoming messages", style = MaterialTheme.typography.labelLarge)
            SwatchRow(
                swatches = ChatPalette.bubbleSwatches,
                selectedHex = draft.incomingBubbleHex,
                onSelectHex = { hex -> onDraftChange(draft.copy(incomingBubbleHex = hex)) }
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Subtle bubble gradient", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Adds a gentle tonal shift inside message bubbles.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = draft.bubbleGradient,
                    onCheckedChange = { onDraftChange(draft.copy(bubbleGradient = it)) }
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            // 3. Header, Composer & Depth Motion
            SectionHeader(
                title = "Header & composer surface",
                showReset = draft.surfaceStyle != "TONAL" || draft.motionMode != "STANDARD",
                onReset = {
                    onDraftChange(draft.copy(surfaceStyle = "TONAL", motionMode = "STANDARD", parallaxStrength = 0.3f))
                }
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf(
                    "TONAL" to "Balanced",
                    "ELEVATED" to "Elevated",
                    "GLASS" to "Frosted"
                ).forEach { (value, label) ->
                    FilterChip(
                        selected = draft.surfaceStyle == value,
                        onClick = { onDraftChange(draft.copy(surfaceStyle = value)) },
                        modifier = Modifier.heightIn(min = 48.dp),
                        label = { Text(label) }
                    )
                }
            }

            if (draft.isDepth) {
                Text("Subtle motion", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf("FULL" to "Full", "STANDARD" to "Standard", "REDUCED" to "Reduced").forEach { (value, label) ->
                        FilterChip(
                            selected = draft.motionMode == value,
                            onClick = { onDraftChange(draft.copy(motionMode = value)) },
                            modifier = Modifier.heightIn(min = 48.dp),
                            label = { Text(label) }
                        )
                    }
                }
                if (systemMotionReduced) {
                    Text(
                        "System animations are turned off; Depth uses static layering.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else if (draft.motionMode != "REDUCED") {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Depth motion intensity", style = MaterialTheme.typography.bodyMedium)
                        Text("${(draft.parallaxStrength * 100).roundToInt()}%", style = MaterialTheme.typography.labelMedium)
                    }
                    Slider(
                        value = draft.parallaxStrength,
                        onValueChange = { onDraftChange(draft.copy(parallaxStrength = it)) },
                        valueRange = 0f..1f
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            // 4. Accent Color & Chat Text Size
            SectionHeader(
                title = "Accent & text size",
                showReset = draft.accentId != null || draft.fontScaleOverride != null,
                onReset = {
                    onDraftChange(draft.copy(accentId = null, fontScaleOverride = null))
                }
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                FilterChip(
                    selected = draft.accentId == null && draft.photoAccentId == null,
                    onClick = { onDraftChange(draft.copy(accentId = null, photoAccentId = null)) },
                    modifier = Modifier.heightIn(min = 48.dp),
                    label = { Text("Theme accent") }
                )
                TorXAccent.entries.forEach { accent ->
                    val argb = if (darkTheme) accent.darkArgb else accent.lightArgb
                    FilterChip(
                        selected = draft.effectiveAccentId == accent.name,
                        onClick = {
                            onDraftChange(
                                draft.copy(
                                    accentId = accent.name,
                                    photoAccentId = null
                                )
                            )
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                        label = { Text(accent.label) },
                        leadingIcon = {
                            Box(
                                Modifier
                                    .size(16.dp)
                                    .background(Color(argb), CircleShape)
                                    .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                            )
                        }
                    )
                }
            }

            Text("Chat message text size", style = MaterialTheme.typography.labelLarge)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                val options = listOf<Pair<String?, String>>(
                    null to "App default",
                    "SMALL" to "Small",
                    "MEDIUM" to "Medium",
                    "LARGE" to "Large",
                    "EXTRA_LARGE" to "Extra large"
                )
                options.forEach { (value, label) ->
                    FilterChip(
                        selected = draft.fontScaleOverride == value,
                        onClick = { onDraftChange(draft.copy(fontScaleOverride = value)) },
                        modifier = Modifier.heightIn(min = 48.dp),
                        label = { Text(label) }
                    )
                }
            }

            OutlinedButton(
                onClick = { onDraftChange(draft.withoutCustomOverrides()) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Clear custom tweaks")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PhotoWallpaperControls(
    draft: ChatAppearance,
    darkTheme: Boolean,
    photoAnalysis: WallpaperAccentAnalysis?,
    adjustingCrop: Boolean,
    onDraftChange: (ChatAppearance) -> Unit,
    onChoosePhoto: () -> Unit,
    onToggleCropAdjust: () -> Unit,
    onRemovePhoto: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onToggleCropAdjust,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) {
                    Text(if (adjustingCrop) "Lock crop" else "Reposition photo")
                }
                OutlinedButton(
                    onClick = onChoosePhoto,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                ) {
                    Text("Replace photo")
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = { onDraftChange(draft.copy(photoZoom = 1f, photoPanX = 0f, photoPanY = 0f)) }
                ) {
                    Text("Reset crop (${String.format(java.util.Locale.getDefault(), "%.1fx", draft.photoZoom)})")
                }
                TextButton(onClick = onRemovePhoto) {
                    Text("Remove photo", color = MaterialTheme.colorScheme.error)
                }
            }

            if (photoAnalysis != null) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Colors matched from visible photo crop", style = MaterialTheme.typography.labelLarge)
                    Text(
                        if (photoAnalysis.isMonochrome) {
                            "Low-color photo detected — neutral graphite suggested for readable contrast."
                        } else {
                            "Suggested locally on device. Choose a tone or keep your current accent."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                    photoAnalysis.candidates.forEachIndexed { idx, accent ->
                            val argb = if (darkTheme) accent.darkArgb else accent.lightArgb
                            val label = if (idx == 0) "${accent.label} (Suggested)" else accent.label
                            FilterChip(
                                selected = draft.effectiveAccentId == accent.name,
                                onClick = { onDraftChange(draft.copy(accentId = null, photoAccentId = accent.name)) },
                                modifier = Modifier.heightIn(min = 48.dp),
                                label = { Text(label) },
                                leadingIcon = {
                                    Box(
                                        Modifier
                                            .size(16.dp)
                                            .background(Color(argb), CircleShape)
                                            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                                    )
                                }
                            )
                        }
                        FilterChip(
                            selected = draft.photoAccentId == null,
                            onClick = { onDraftChange(draft.copy(photoAccentId = null)) },
                            modifier = Modifier.heightIn(min = 48.dp),
                            label = { Text("Keep existing accent") }
                        )
                    }
                }
            }

            Column {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Backdrop dimming", style = MaterialTheme.typography.bodyMedium)
                    Text("${(draft.dim * 100).roundToInt()}%", style = MaterialTheme.typography.labelMedium)
                }
                Slider(
                    value = draft.dim,
                    onValueChange = { onDraftChange(draft.copy(dim = it)) },
                    valueRange = 0f..0.75f
                )
            }
            Column {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Backdrop softness", style = MaterialTheme.typography.bodyMedium)
                    Text("${((draft.blur / 24f) * 100).roundToInt()}%", style = MaterialTheme.typography.labelMedium)
                }
                Slider(
                    value = draft.blur.coerceIn(0f, 24f),
                    onValueChange = { onDraftChange(draft.copy(blur = it)) },
                    valueRange = 0f..24f
                )
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && draft.blur > 0.5f) {
                    Text(
                        "Uses a soft tonal wash on this Android version to keep chat text readable.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(
    title: String,
    showReset: Boolean,
    onReset: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        if (showReset) {
            TextButton(
                onClick = onReset,
                modifier = Modifier
                    .heightIn(min = 40.dp)
                    .semantics { contentDescription = "Reset $title" }
            ) {
                Text("Reset section")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SwatchRow(
    swatches: List<ColorSwatch>,
    selectedHex: String?,
    onSelectHex: (String?) -> Unit
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FilterChip(
            selected = selectedHex == null,
            onClick = { onSelectHex(null) },
            modifier = Modifier.heightIn(min = 48.dp),
            label = { Text("Default") }
        )
        swatches.forEach { swatch ->
            val color = ChatPalette.parseHexColor(swatch.hex) ?: return@forEach
            val isSelected = selectedHex.equals(swatch.hex, ignoreCase = true)
            Surface(
                onClick = { onSelectHex(swatch.hex) },
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .semantics {
                        role = Role.RadioButton
                        selected = isSelected
                        contentDescription = swatch.label
                    },
                shape = CircleShape,
                color = color,
                border = BorderStroke(
                    width = if (isSelected) 3.dp else 1.dp,
                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                )
            ) {
                if (isSelected) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Default.Check,
                            contentDescription = null,
                            tint = readableOn(Color.White, color, 4.5f),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}
