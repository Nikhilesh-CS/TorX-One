package com.torxone.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.torxone.app.chat.QuotedMessageUiModel
import com.torxone.app.chat.ReactionSummaryUiModel
import com.torxone.app.ui.appearance.ChatBubblePalette
import com.torxone.app.ui.appearance.ChatPalette

/**
 * Shared header surface wrapper used by both live ChatScreen and realistic ChatThemePreview
 * so Depth, Minimal, Elevated, and Glass frame styles resolve identically.
 */
@Composable
internal fun ChatHeaderSurface(
    palette: ChatPalette,
    surfaceStyle: String,
    framed: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val headerScheme = palette.frameScheme(MaterialTheme.colorScheme, palette.header)
    MaterialTheme(colorScheme = headerScheme) {
        Surface(
            modifier = modifier.fillMaxWidth(),
            color = palette.header,
            contentColor = palette.frameText,
            tonalElevation = if (surfaceStyle == "ELEVATED") 3.dp else 0.dp,
            shadowElevation = if (surfaceStyle == "ELEVATED") 4.dp else 0.dp
        ) {
            Column {
                content()
                if (framed || surfaceStyle == "ELEVATED") {
                    HorizontalDivider(color = palette.divider)
                }
            }
        }
    }
}

@Composable
internal fun ChatHeaderIdentityContent(
    name: String,
    subtitle: String,
    subtitleColor: Color,
    modifier: Modifier = Modifier,
    avatarName: String = name,
    avatarHash: String? = null,
    avatarSize: Dp = 48.dp,
    previewAvatarOnClick: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    val rowModifier = modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(8.dp))
        .let { if (onClick != null) it.clickable(onClick = onClick) else it }
        .padding(vertical = 4.dp)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = rowModifier
    ) {
        ProfileAvatar(
            name = avatarName,
            avatar = avatarHash,
            modifier = Modifier.size(avatarSize),
            previewOnClick = previewAvatarOnClick
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column {
            Text(
                text = name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = subtitleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun ChatDateSeparator(
    label: String,
    palette: ChatPalette,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = palette.dateChipBackground,
            contentColor = palette.dateChipText,
            tonalElevation = if (palette.isDepth) 1.dp else 0.dp,
            border = if (palette.isDepth) BorderStroke(0.5.dp, palette.divider.copy(alpha = 0.6f)) else null
        ) {
            Text(
                text = label,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                style = MaterialTheme.typography.labelMedium,
                color = palette.dateChipText
            )
        }
    }
}

@Composable
internal fun ChatUnreadSeparator(
    unreadCount: Int,
    palette: ChatPalette,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        HorizontalDivider(Modifier.weight(1f), color = palette.divider)
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = palette.dateChipBackground,
            contentColor = palette.dateChipText
        ) {
            Text(
                text = "$unreadCount unread messages",
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                style = MaterialTheme.typography.labelMedium,
                color = palette.dateChipText
            )
        }
        HorizontalDivider(Modifier.weight(1f), color = palette.divider)
    }
}

@Composable
internal fun ChatThemeChangeNotice(
    text: String,
    palette: ChatPalette,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = palette.dateChipBackground.copy(alpha = 0.85f),
            contentColor = palette.dateChipText
        ) {
            Text(
                text = text,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelMedium,
                color = palette.dateChipText,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
internal fun ChatQuotedBubble(
    quoted: QuotedMessageUiModel,
    colors: ChatBubblePalette,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    val surfaceModifier = modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(8.dp))
        .let { if (onClick != null) it.clickable(onClick = onClick) else it }

    Surface(
        modifier = surfaceModifier,
        color = colors.quote,
        contentColor = colors.quoteText
    ) {
        Row(modifier = Modifier.padding(6.dp)) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(34.dp)
                    .background(colors.quoteAccent, RoundedCornerShape(2.dp))
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column {
                Text(
                    text = quoted.senderName,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = colors.quoteText
                )
                Text(
                    text = quoted.previewText,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = colors.quoteMetadata
                )
            }
        }
    }
}

@Composable
internal fun ChatReactionPill(
    reaction: ReactionSummaryUiModel,
    palette: ChatPalette,
    compactSize: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    val container = if (reaction.userReacted) palette.reactionSelectedContainer else palette.reactionContainer
    val textColor = if (reaction.userReacted) palette.onReactionSelected else palette.onReaction
    val sizeModifier = if (compactSize) {
        Modifier.sizeIn(minWidth = 34.dp, minHeight = 26.dp)
    } else {
        Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = container,
        tonalElevation = if (palette.isDepth) 2.dp else 0.dp,
        border = if (palette.isDepth || reaction.userReacted) {
            BorderStroke(
                0.75.dp,
                if (reaction.userReacted) palette.accent.copy(alpha = 0.55f) else palette.divider.copy(alpha = 0.55f)
            )
        } else null,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .then(sizeModifier)
            .semantics {
                contentDescription = "${reaction.emoji}, ${reaction.count} reactions"
                stateDescription = if (reaction.userReacted) "Your reaction; tap to remove" else "Tap to react"
            }
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(text = reaction.emoji, fontSize = 12.sp)
            if (reaction.count > 1) {
                Text(
                    text = reaction.count.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = textColor
                )
            }
        }
    }
}

/**
 * Shared bubble container supporting solid/gradient fills, Depth subtle elevation & border,
 * highlight color transitions, and exact corner shapes across preview and live chat.
 */
@Composable
internal fun ChatBubbleSurface(
    shape: Shape,
    backgroundColor: Color,
    secondaryColor: Color,
    useGradient: Boolean,
    contentColor: Color,
    highlighted: Boolean,
    depth: Boolean,
    dividerColor: Color,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val drawGradient = useGradient && !highlighted && secondaryColor != backgroundColor
    val surfaceColor = if (drawGradient) Color.Transparent else backgroundColor
    val bgModifier = if (drawGradient) {
        Modifier.background(Brush.verticalGradient(listOf(backgroundColor, secondaryColor)), shape)
    } else {
        Modifier
    }

    Surface(
        modifier = modifier.then(bgModifier),
        shape = shape,
        color = surfaceColor,
        contentColor = contentColor,
        tonalElevation = if (depth && !highlighted) 1.dp else 0.dp,
        shadowElevation = if (depth && !highlighted) 1.dp else 0.dp,
        border = if (depth && !highlighted) BorderStroke(0.6.dp, dividerColor.copy(alpha = 0.35f)) else null
    ) {
        content()
    }
}

internal fun scaledChatBodyStyle(base: TextStyle, overrideScale: String?): TextStyle {
    val factor = when (overrideScale) {
        "SMALL" -> 0.88f
        "LARGE" -> 1.14f
        "EXTRA_LARGE" -> 1.28f
        else -> 1f
    }
    return if (factor == 1f) base else base.copy(
        fontSize = (base.fontSize.value * factor).sp,
        lineHeight = (base.lineHeight.value * factor).sp
    )
}
