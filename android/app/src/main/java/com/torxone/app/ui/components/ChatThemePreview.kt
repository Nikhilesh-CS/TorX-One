package com.torxone.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.torxone.app.agent.DeliveryStatus
import com.torxone.app.chat.MessageUiModel
import com.torxone.app.chat.QuotedMessageUiModel
import com.torxone.app.chat.ReactionSummaryUiModel
import com.torxone.app.chat.VoiceRecordingState
import com.torxone.app.data.entity.MessageDirection
import com.torxone.app.ui.appearance.ChatAppearance
import com.torxone.app.ui.appearance.ChatBubblePalette
import com.torxone.app.ui.appearance.ChatPalette
import com.torxone.app.ui.appearance.chatBubbleShape
import com.torxone.app.ui.appearance.readableOn
import com.torxone.app.ui.appearance.rememberChatPalette
import com.torxone.app.ui.theme.onlineStatus

internal enum class PreviewScenarioState(val label: String) {
    CONVERSATION("Normal"),
    SELECTED("Selected"),
    REPLY_BANNER("Reply"),
    EDIT_BANNER("Edit")
}

private val SyntheticReplyTarget = MessageUiModel(
    logicalMessageId = "preview-1",
    conversationId = "preview",
    senderId = "aria",
    body = "Want a calmer space to read?",
    direction = MessageDirection.INCOMING,
    status = DeliveryStatus.READ,
    createdAt = 0L,
    senderDisplayName = "Aria Rivera"
)

private val SyntheticEditTarget = MessageUiModel(
    logicalMessageId = "preview-4",
    conversationId = "preview",
    senderId = "me",
    body = "Custom colors stay offline on your device.",
    direction = MessageDirection.OUTGOING,
    status = DeliveryStatus.DELIVERED,
    createdAt = 0L
)

@Composable
fun ChatThemePreview(
    config: ChatAppearance,
    modifier: Modifier = Modifier
) {
    ChatThemePreview(
        config = config,
        modifier = modifier,
        scenarioState = PreviewScenarioState.CONVERSATION,
        cropOverlay = null
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatThemePreview(
    config: ChatAppearance,
    modifier: Modifier = Modifier,
    scenarioState: PreviewScenarioState = PreviewScenarioState.CONVERSATION,
    scrollEnabled: Boolean = true,
    compactViewport: Boolean = false,
    cropOverlay: (@Composable BoxScope.(viewportAspect: Float) -> Unit)? = null
) {
    val normalized = remember(config) { config.normalized() }
    val palette = rememberChatPalette(normalized)
    val framed = normalized.isDepth
    var userReactedThumb by remember { mutableStateOf(true) }

    val cornerShape = RoundedCornerShape(22.dp)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = if (compactViewport) 280.dp else 360.dp)
            .clip(cornerShape),
        shape = cornerShape,
        color = palette.wallpaper,
        tonalElevation = if (framed) 2.dp else 0.dp,
        border = BorderStroke(1.dp, palette.divider.copy(alpha = if (framed) 0.7f else 0.45f))
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // 1. Shared Header Chrome
            ChatHeaderSurface(
                palette = palette,
                surfaceStyle = normalized.surfaceStyle,
                framed = framed
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = null,
                        tint = palette.frameText,
                        modifier = Modifier
                            .padding(horizontal = 4.dp)
                            .size(20.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Box(Modifier.weight(1f)) {
                        ChatHeaderIdentityContent(
                            name = "Aria Rivera",
                            subtitle = "online",
                            subtitleColor = readableOn(
                                MaterialTheme.colorScheme.onlineStatus,
                                palette.header,
                                4.5f
                            ),
                            avatarName = "Aria Rivera",
                            avatarSize = 36.dp
                        )
                    }
                    Icon(
                        Icons.Default.Call,
                        contentDescription = null,
                        tint = palette.frameText,
                        modifier = Modifier
                            .padding(horizontal = 6.dp)
                            .size(18.dp)
                    )
                    Icon(
                        Icons.Default.Videocam,
                        contentDescription = null,
                        tint = palette.frameText,
                        modifier = Modifier
                            .padding(horizontal = 6.dp)
                            .size(18.dp)
                    )
                    Icon(
                        Icons.Default.MoreVert,
                        contentDescription = null,
                        tint = palette.frameText,
                        modifier = Modifier
                            .padding(start = 4.dp, end = 4.dp)
                            .size(18.dp)
                    )
                }
            }

            // 2. Wallpaper + Sample Timeline (uses identical ChatBackground + ChatBubbleSurface primitives)
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(
                        min = if (compactViewport) 175.dp else 240.dp,
                        max = if (compactViewport) 230.dp else 380.dp
                    )
            ) {
                val aspect = if (maxHeight.value > 0f) (maxWidth.value / maxHeight.value) else (16f / 10f)
                val maxBubbleWidth = minOf(maxWidth * 0.80f, 360.dp)

                ChatBackground(normalized, palette, Modifier.matchParentSize())

                if (cropOverlay != null) {
                    cropOverlay(aspect)
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState(), enabled = scrollEnabled)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ChatDateSeparator("Today", palette)

                    // Incoming short greeting (always preserved for accessibility & baseline tests)
                    PreviewBubbleItem(
                        body = "A quiet place to talk.",
                        time = "10:14",
                        isOutgoing = false,
                        startsGroup = true,
                        endsGroup = true,
                        highlighted = false,
                        appearance = normalized,
                        palette = palette,
                        maxBubbleWidth = maxBubbleWidth
                    )

                    // Outgoing reply + read receipt + reaction pill
                    PreviewBubbleItem(
                        body = "Make it feel like you.",
                        time = "10:15",
                        isOutgoing = true,
                        startsGroup = true,
                        endsGroup = true,
                        highlighted = scenarioState == PreviewScenarioState.SELECTED,
                        quoted = QuotedMessageUiModel(
                            messageId = "preview-0",
                            senderName = "Aria Rivera",
                            previewText = "Want a calmer space to read?"
                        ),
                        deliveryStatus = DeliveryStatus.READ,
                        reactions = listOf(
                            ReactionSummaryUiModel(
                                emoji = "👍",
                                count = if (userReactedThumb) 2 else 1,
                                userReacted = userReactedThumb
                            )
                        ),
                        onToggleReaction = { userReactedThumb = !userReactedThumb },
                        appearance = normalized,
                        palette = palette,
                        maxBubbleWidth = maxBubbleWidth
                    )

                    // Incoming media attachment preview + edited marker
                    PreviewBubbleItem(
                        body = "Evening light across the ridge.",
                        time = "10:16",
                        isOutgoing = false,
                        startsGroup = true,
                        endsGroup = false,
                        highlighted = false,
                        mediaPreviewTitle = "Harbor_Light.jpg • 420 KB",
                        isEdited = true,
                        appearance = normalized,
                        palette = palette,
                        maxBubbleWidth = maxBubbleWidth
                    )

                    // Long outgoing message showing wrapping & metadata readability
                    PreviewBubbleItem(
                        body = "Your palette stays private on this device and renders identically in previews and real chats, whether Motion or Light/Dark mode changes.",
                        time = "10:17",
                        isOutgoing = true,
                        startsGroup = true,
                        endsGroup = true,
                        highlighted = false,
                        deliveryStatus = DeliveryStatus.DELIVERED,
                        appearance = normalized,
                        palette = palette,
                        maxBubbleWidth = maxBubbleWidth
                    )

                    // Deleted message tombstone contrast check
                    PreviewDeletedTombstoneItem(
                        appearance = normalized,
                        palette = palette,
                        maxBubbleWidth = maxBubbleWidth
                    )
                }
            }

            // 3. Real Composer Chrome (previewOnly prevents focus/keyboard popup while sharing exact layout)
            ChatMessageComposer(
                text = if (scenarioState == PreviewScenarioState.EDIT_BANNER) "Custom colors stay offline on your device." else "",
                replyingTo = if (scenarioState == PreviewScenarioState.REPLY_BANNER) SyntheticReplyTarget else null,
                editingMessage = if (scenarioState == PreviewScenarioState.EDIT_BANNER) SyntheticEditTarget else null,
                voiceRecording = VoiceRecordingState(),
                contactName = "Aria Rivera",
                onTextChange = {},
                onCancelReply = {},
                onCancelEdit = {},
                onSend = {},
                onAttachClick = {},
                onMicClick = {},
                onCancelRecording = {},
                onSendRecording = {},
                showVoiceNote = true,
                isSending = false,
                onCameraClick = {},
                chatPalette = palette,
                framed = framed,
                surfaceStyle = normalized.surfaceStyle,
                previewOnly = true,
                containerColor = palette.composer
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PreviewBubbleItem(
    body: String,
    time: String,
    isOutgoing: Boolean,
    startsGroup: Boolean,
    endsGroup: Boolean,
    highlighted: Boolean,
    appearance: ChatAppearance,
    palette: ChatPalette,
    maxBubbleWidth: Dp,
    quoted: QuotedMessageUiModel? = null,
    mediaPreviewTitle: String? = null,
    isEdited: Boolean = false,
    deliveryStatus: DeliveryStatus? = null,
    reactions: List<ReactionSummaryUiModel> = emptyList(),
    onToggleReaction: () -> Unit = {}
) {
    val baseColors: ChatBubblePalette = palette.bubble(isOutgoing)
    val surfaceColor = if (highlighted) palette.highlightContainer else baseColors.surface
    val colors = if (highlighted) {
        ChatPalette.bubbleColors(surfaceColor, baseColors.accent, MaterialTheme.colorScheme, appearance.bubbleGradient)
    } else baseColors
    val errorTint = readableOn(palette.error, surfaceColor, 3f)

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isOutgoing) Alignment.End else Alignment.Start
    ) {
        ChatBubbleSurface(
            shape = chatBubbleShape(
                style = appearance.bubbleStyle,
                customCornerDp = appearance.bubbleCornerRadiusDp,
                isOutgoing = isOutgoing,
                startsGroup = startsGroup,
                endsGroup = endsGroup
            ),
            backgroundColor = surfaceColor,
            secondaryColor = colors.surfaceSecondary,
            useGradient = appearance.bubbleGradient,
            contentColor = colors.text,
            highlighted = highlighted,
            depth = appearance.isDepth,
            dividerColor = palette.divider,
            modifier = Modifier.widthIn(max = maxBubbleWidth)
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                if (quoted != null) {
                    ChatQuotedBubble(quoted = quoted, colors = colors)
                    Spacer(Modifier.height(4.dp))
                }
                if (mediaPreviewTitle != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(78.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                Brush.linearGradient(
                                    listOf(
                                        colors.quote,
                                        colors.accent.copy(alpha = 0.25f)
                                    )
                                )
                            )
                            .padding(8.dp),
                        contentAlignment = Alignment.BottomStart
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Surface(shape = CircleShape, color = colors.surface.copy(alpha = 0.85f)) {
                                Icon(
                                    Icons.Default.Image,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier
                                        .padding(4.dp)
                                        .size(16.dp)
                                )
                            }
                            Text(
                                text = mediaPreviewTitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.text,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                }
                Text(
                    text = body,
                    style = scaledChatBodyStyle(MaterialTheme.typography.bodyLarge, appearance.fontScaleOverride),
                    color = colors.text
                )
                Spacer(Modifier.height(2.dp))
                Row(
                    modifier = Modifier.align(Alignment.End),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isEdited) {
                        Text(
                            text = "(edited)",
                            style = MaterialTheme.typography.labelSmall.copy(fontStyle = FontStyle.Italic),
                            color = colors.metadata
                        )
                    }
                    Text(
                        text = time,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.metadata
                    )
                    if (isOutgoing && deliveryStatus != null) {
                        ChatDeliveryStatusIcon(
                            status = deliveryStatus,
                            metadata = colors.metadata,
                            accent = colors.accent,
                            error = errorTint
                        )
                    }
                }
            }
        }
        if (reactions.isNotEmpty()) {
            FlowRow(
                modifier = Modifier
                    .widthIn(max = maxBubbleWidth)
                    .offset(y = (-6).dp)
                    .padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                reactions.forEach { reaction ->
                    ChatReactionPill(
                        reaction = reaction,
                        palette = palette,
                        compactSize = true,
                        onClick = onToggleReaction
                    )
                }
            }
        }
    }
}

@Composable
private fun PreviewDeletedTombstoneItem(
    appearance: ChatAppearance,
    palette: ChatPalette,
    maxBubbleWidth: Dp
) {
    val colors = palette.incoming
    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.Start) {
        ChatBubbleSurface(
            shape = chatBubbleShape(
                style = appearance.bubbleStyle,
                customCornerDp = appearance.bubbleCornerRadiusDp,
                isOutgoing = false,
                startsGroup = false,
                endsGroup = true
            ),
            backgroundColor = colors.surface,
            secondaryColor = colors.surfaceSecondary,
            useGradient = false,
            contentColor = colors.metadata,
            highlighted = false,
            depth = appearance.isDepth,
            dividerColor = palette.divider,
            modifier = Modifier.widthIn(max = maxBubbleWidth)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    Icons.Default.Block,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                    tint = colors.metadata
                )
                Text(
                    text = "This message was deleted",
                    style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic),
                    color = colors.metadata
                )
            }
        }
    }
}
