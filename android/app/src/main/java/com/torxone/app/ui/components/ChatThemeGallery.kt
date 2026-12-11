package com.torxone.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.torxone.app.ui.appearance.ChatAppearance
import com.torxone.app.ui.appearance.ChatPalette
import com.torxone.app.ui.appearance.chatBubbleShape

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatThemeGallery(
    selectedPreset: String,
    selectedStyle: String,
    onSelectLook: (String) -> Unit,
    onSelectStyle: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = "Themes",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            ChatAppearance.curatedLooks.forEach { look ->
                val lookConfig = remember(look) { ChatAppearance().withStartingLook(look) }
                val lookPalette = remember(lookConfig, colorScheme) { ChatPalette.resolve(lookConfig, colorScheme) }
                val isSelected = selectedPreset == look
                val displayName = ChatAppearance.lookDisplayName(look)
                val subtitle = ChatAppearance.lookSubtitle(look)
                PresetMiniCard(
                    name = displayName,
                    subtitle = subtitle,
                    palette = lookPalette,
                    isDepth = lookConfig.isDepth,
                    selected = isSelected,
                    onClick = { onSelectLook(look) }
                )
            }
        }

        Spacer(Modifier.height(2.dp))
        Text(
            text = "Chat style",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            listOf(
                "DEPTH" to "Depth finish",
                "MINIMAL" to "Minimal finish"
            ).forEach { (value, label) ->
                FilterChip(
                    selected = selectedStyle == value,
                    onClick = { onSelectStyle(value) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics {
                            stateDescription = if (selectedStyle == value) "Selected" else "Not selected"
                        },
                    label = { Text(label) }
                )
            }
        }
        Text(
            text = if (selectedStyle == "DEPTH") {
                "Layered depth surfaces with a recessed wallpaper frame."
            } else {
                "Clean, calm surfaces with lighter visual contrast."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun PresetMiniCard(
    name: String,
    subtitle: String,
    palette: ChatPalette,
    isDepth: Boolean,
    selected: Boolean,
    onClick: () -> Unit
) {
    val cardShape = RoundedCornerShape(16.dp)
    val borderColor = if (selected) palette.accent else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
    val borderWidth = if (selected) 2.2.dp else 1.dp

    Surface(
        onClick = onClick,
        modifier = Modifier
            .width(108.dp)
            .semantics {
                role = Role.RadioButton
                this.selected = selected
                stateDescription = "$subtitle, ${if (selected) "Selected" else "Not selected"}"
            },
        shape = cardShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(borderWidth, borderColor),
        tonalElevation = if (selected) 3.dp else 1.dp
    ) {
        Column(modifier = Modifier.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            // Mini conversation swatch preview
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(74.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(
                        if (isDepth) {
                            Brush.verticalGradient(listOf(palette.wallpaper, palette.wallpaperSecondary))
                        } else {
                            Brush.verticalGradient(listOf(palette.wallpaper, palette.wallpaper))
                        }
                    )
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    // Mini header bar
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(12.dp)
                            .background(palette.header)
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                        horizontalAlignment = Alignment.Start
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.68f)
                                .height(13.dp)
                                .background(
                                    palette.incoming.surface,
                                    chatBubbleShape("SOFT", 6, isOutgoing = false, startsGroup = true, endsGroup = true)
                                )
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.End)
                                .fillMaxWidth(0.72f)
                                .height(15.dp)
                                .background(
                                    palette.outgoing.surface,
                                    chatBubbleShape("SOFT", 6, isOutgoing = true, startsGroup = true, endsGroup = true)
                                )
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.End)
                                .fillMaxWidth(0.45f)
                                .height(11.dp)
                                .background(
                                    palette.accent.copy(alpha = 0.85f),
                                    chatBubbleShape("SOFT", 5, isOutgoing = true, startsGroup = false, endsGroup = true)
                                )
                        )
                    }
                }
                if (selected) {
                    Surface(
                        shape = CircleShape,
                        color = palette.accent,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(4.dp)
                            .size(18.dp)
                    ) {
                        Icon(
                            Icons.Default.Check,
                            contentDescription = null,
                            tint = palette.onAccent,
                            modifier = Modifier.padding(2.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = name,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}
