package com.torxone.app.chat

import com.torxone.app.protocol.MessageType

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.torxone.app.agent.DeliveryStatus
import com.torxone.app.connection.ConnectionState
import com.torxone.app.data.entity.MediaEntity
import com.torxone.app.data.entity.MessageDirection
import com.torxone.app.data.entity.MessageEntity
import com.torxone.app.data.entity.ReactionEntity
import com.torxone.app.media.MediaService
import com.torxone.app.media.MediaStatus
import com.torxone.app.media.MediaType
import com.torxone.app.media.VoiceNoteHelper
import com.torxone.app.protocol.ReactionOperation
import android.util.Log
import com.torxone.app.media.VoiceNoteRecorder
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * State of active voice note recording in composer.
 */
data class VoiceRecordingState(
    val isRecording: Boolean = false,
    val elapsedDurationMs: Long = 0L,
    val amplitudeLevels: List<Float> = emptyList()
)

/**
 * Rich Chat UI State for presentation.
 */
data class ChatUiState(
    val title: String = "",
    val subtitle: String? = null,
    val participantCount: Int? = null,
    val isGroup: Boolean = false,
    val isParticipantActive: Boolean = true,
    val messages: List<MessageUiModel> = emptyList(),
    val composerText: String = "",
    val presence: PresenceStatus = PresenceStatus.UNKNOWN,
    val lastSeenAt: Long? = null,
    val isTyping: Boolean = false,
    val typingText: String? = null,
    val replyingTo: MessageUiModel? = null,
    val editingMessage: MessageUiModel? = null,
    val connectionState: ConnectionState = ConnectionState.ACTIVE,
    val isSending: Boolean = false,
    val voiceRecording: VoiceRecordingState = VoiceRecordingState(),
    val error: String? = null,
    val starredIds: Set<String> = emptySet(),
    val hasEarlierMessages: Boolean = false,
    val isLatestWindow: Boolean = true,
    val newerMessageCount: Int = 0,
    val avatarHash: String? = null
)

/**
 * ChatViewModel
 *
 * Responsibilities:
 * - Maps Room MessageEntity + ReactionEntity + MediaEntity -> MessageUiModel
 * - Manages typing debouncing (TYPING_START on first keystroke, TYPING_STOP after 2.5s pause)
 * - Observes pairwise presence and updates header status
 * - Manages reply, edit, delete (for me & for everyone)
 * - Handles emoji reaction toggling
 * - Dispatches batch read receipts when conversation is visible
 * - Manages Media sending (Images, Videos, Documents, Voice notes)
 * - Manages Voice recording session (live timer, waveform visualization)
 */
class ChatViewModel(
    private val conversationId: String,
    private val relationshipId: String,
    private val localIdentityId: String,
    private val recipientId: String,
    private val contactName: String,
    private val chatService: ChatService,
    private val presenceService: PresenceService? = null,
    private val mediaService: MediaService? = null,
    private val voiceNoteRecorder: VoiceNoteRecorder? = null,
    private val productivity: ChatProductivityService? = null,
    private val timeline: com.torxone.app.ui.timeline.ChatTimelineRepository? = null
) : ViewModel() {

    companion object {
        private const val TAG = "ChatViewModel"
    }

    private val _uiState = MutableStateFlow(ChatUiState(title = contactName))
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private val reactionMutex = Mutex()

    private var typingDebounceJob: Job? = null
    private var isTypingLocally = false
    private var recordingTimerJob: Job? = null
    private var draftJob: Job? = null
    private var draftChanged = false
    private var restoredReplyId: String? = null
    private var composerBeforeEdit: Pair<String, MessageUiModel?>? = null

    private var presentationClosed = false
    private val presentationJobs = mutableListOf<kotlinx.coroutines.Job>()
    private fun observeUi(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) =
        viewModelScope.launch {
            try { block() }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { _uiState.update { it.copy(error = "Couldn't load chat updates. Reopen this chat to try again.") } }
        }.also { presentationJobs += it }

    fun stopPresentation() {
        presentationClosed = true
        presentationJobs.forEach { it.cancel() }
        recordingTimerJob?.cancel()
        draftJob?.cancel()
        voiceNoteRecorder?.cancelRecording()
    }

    suspend fun awaitPendingActionsOnClose() {
        // A navigation event must not cancel an already accepted Send/Edit/React intent.
        viewModelScope.coroutineContext[kotlinx.coroutines.Job]?.children?.toList()?.forEach { it.join() }
    }

    init {
        productivity?.let { service ->
            observeUi {
                service.dao.draft(conversationId)?.let { draft ->
                    if (!draftChanged) {
                        restoredReplyId = draft.replyToMessageId
                        _uiState.update { it.copy(composerText = draft.text,
                            replyingTo = it.messages.find { message -> message.logicalMessageId == restoredReplyId }) }
                    }
                }
            }
            observeUi { service.dao.observeStars(conversationId).collect { ids ->
                _uiState.update { it.copy(starredIds = ids.toSet()) }
            } }
        }
        // 1. Observe messages, reactions, local hidden state, and media attachments
        observeUi {
            timeline?.initialize()
            val mediaFlow: Flow<List<MediaEntity>> = timeline?.media ?: mediaService?.observeMediaForConversation(conversationId)
                ?: flowOf(emptyList())
            val messageFlow = if (timeline != null) combine(timeline.messages, timeline.references) { rows, references -> rows to references }
                else chatService.observeMessages(conversationId).map { it to emptyList<MessageEntity>() }

            combine(
                messageFlow,
                timeline?.reactions ?: chatService.observeReactions(conversationId),
                if (timeline != null) flowOf(emptyList()) else chatService.observeHiddenMessageIds(conversationId),
                mediaFlow
            ) { messageData, reactionEntities, hiddenIds, mediaEntities ->
                val (msgEntities, referencedEntities) = messageData
                val hiddenSet = hiddenIds.toSet()
                val visibleEntities = msgEntities.filter { !hiddenSet.contains(it.logicalMessageId) }
                mapToUiModels(visibleEntities, reactionEntities, mediaEntities, referencedEntities)
            }.collect { uiModels ->
                _uiState.update { it.copy(messages = uiModels, replyingTo = it.replyingTo ?: uiModels.find { message -> message.logicalMessageId == restoredReplyId }) }

                // Automatically mark incoming messages read if conversation is open
                markConversationRead()
            }
        }

        timeline?.let { repository -> observeUi {
            repository.info.collect { window -> _uiState.update { it.copy(
                hasEarlierMessages = window.hasEarlier, isLatestWindow = window.isLatest,
                newerMessageCount = window.newerIncoming) } }
        } }

        // 2. Observe pairwise presence (Online / Offline / Typing)
        if (presenceService != null) {
            observeUi {
                presenceService.observePresence(relationshipId).collect { presence ->
                    _uiState.update {
                        it.copy(
                            presence = presence.status,
                            lastSeenAt = presence.lastSeenAt,
                            isTyping = presence.isTyping
                        )
                    }
                }
            }
        }
    }

    private fun mapToUiModels(
        entities: List<MessageEntity>,
        reactions: List<ReactionEntity>,
        mediaEntities: List<MediaEntity>,
        referencedEntities: List<MessageEntity> = emptyList()
    ): List<MessageUiModel> {
        val entityMap = (referencedEntities + entities).associateBy { it.logicalMessageId }
        val reactionsByMessage = reactions.groupBy { it.messageId }
        val mediaByMessage = mediaEntities.associateBy { it.messageId }

        return entities.map { entity ->
            val quoted = entity.replyToMessageId?.let { replyId ->
                val original = entityMap[replyId]
                val originalMedia = mediaByMessage[replyId]

                if (original != null) {
                    val preview = when {
                        original.deletedAt != null -> "This message was deleted"
                        originalMedia != null -> when (originalMedia.mediaType) {
                            "IMAGE" -> "📷 Photo"
                            "VIDEO" -> "🎥 Video"
                            "VOICE_NOTE" -> "🎤 Voice message"
                            "AUDIO" -> "🎵 Audio"
                            "DOCUMENT" -> "📄 ${originalMedia.fileName}"
                            else -> original.body ?: ""
                        }
                        else -> original.body ?: ""
                    }

                    QuotedMessageUiModel(
                        messageId = replyId,
                        senderName = if (original.direction == MessageDirection.OUTGOING) "You" else contactName,
                        previewText = preview
                    )
                } else {
                    QuotedMessageUiModel(
                        messageId = replyId,
                        senderName = "Unavailable",
                        previewText = "Original message unavailable",
                        isUnavailable = true
                    )
                }
            }

            val deliveryStatus = try {
                DeliveryStatus.valueOf(entity.status)
            } catch (_: Exception) {
                DeliveryStatus.QUEUED
            }

            val messageReactions = if (entity.deletedAt != null) {
                emptyList()
            } else {
                reactionsByMessage[entity.logicalMessageId].orEmpty()
            }
            val reactionSummaries = messageReactions
                .groupBy { it.emoji }
                .map { (emoji, list) ->
                    ReactionSummaryUiModel(
                        emoji = emoji,
                        count = list.size,
                        userReacted = list.any { it.senderId == localIdentityId }
                    )
                }
                .sortedByDescending { it.count }

            val mediaModel = mediaByMessage[entity.logicalMessageId]?.let { m ->
                MediaUiModel(
                    mediaId = m.mediaId,
                    type = try { MediaType.valueOf(m.mediaType) } catch (_: Exception) { MediaType.IMAGE },
                    fileName = m.fileName,
                    mimeType = m.mimeType,
                    fileSize = m.fileSize,
                    localPath = m.localPath,
                    thumbnailData = m.thumbnailData,
                    durationMs = m.durationMs,
                    waveformData = m.waveformData,
                    status = try { MediaStatus.valueOf(m.status) } catch (_: Exception) { MediaStatus.COMPLETE },
                    progress = m.transferProgress
                )
            }

            MessageUiModel(
                logicalMessageId = entity.logicalMessageId,
                conversationId = entity.conversationId,
                senderId = entity.senderId,
                body = entity.body,
                direction = entity.direction,
                status = deliveryStatus,
                createdAt = entity.createdAt,
                deliveredAt = entity.deliveredAt,
                readAt = entity.readAt,
                replyToMessageId = entity.replyToMessageId,
                quotedMessage = quoted,
                isEdited = entity.editedAt != null,
                editedAt = entity.editedAt,
                isDeleted = entity.deletedAt != null,
                expiresAt = entity.expiresAt,
                reactions = reactionSummaries,
                media = mediaModel,
                isThemeChange = entity.type == MessageType.CHAT_THEME.name
            )
        }
    }

    fun onComposerTextChanged(newText: String) {
        _uiState.update { it.copy(composerText = newText) }
        persistDraft()

        if (presenceService == null) return

        if (newText.isNotBlank()) {
            if (!isTypingLocally) {
                isTypingLocally = true
                viewModelScope.launch {
                    presenceService.sendTypingStart(relationshipId, conversationId)
                }
            }
            typingDebounceJob?.cancel()
            typingDebounceJob = viewModelScope.launch {
                delay(2500)
                if (isTypingLocally) {
                    isTypingLocally = false
                    presenceService.sendTypingStop(relationshipId, conversationId)
                }
            }
        } else {
            if (isTypingLocally) {
                isTypingLocally = false
                typingDebounceJob?.cancel()
                viewModelScope.launch {
                    presenceService.sendTypingStop(relationshipId, conversationId)
                }
            }
        }
    }

    fun onReply(message: MessageUiModel) {
        restoredReplyId = null
        _uiState.update { it.copy(replyingTo = message, editingMessage = null) }
        persistDraft()
    }

    fun cancelReply() {
        restoredReplyId = null
        _uiState.update { it.copy(replyingTo = null) }
        persistDraft()
    }

    fun startEditing(message: MessageUiModel) {
        if (message.direction == MessageDirection.OUTGOING && !message.isDeleted) {
            if (_uiState.value.editingMessage == null) {
                composerBeforeEdit = _uiState.value.composerText to _uiState.value.replyingTo
                persistDraft()
            }
            _uiState.update {
                it.copy(
                    editingMessage = message,
                    composerText = message.body ?: "",
                    replyingTo = null
                )
            }
        }
    }

    fun cancelEditing() {
        val draft = composerBeforeEdit
        composerBeforeEdit = null
        _uiState.update { it.copy(editingMessage = null, composerText = draft?.first.orEmpty(), replyingTo = draft?.second) }
        persistDraft()
    }

    fun toggleReaction(messageId: String, emoji: String) {
        viewModelScope.launch {
            try {
                reactionMutex.withLock {
                    fun List<ReactionEntity>.containsOwnReaction() = any {
                        it.messageId == messageId && it.senderId == localIdentityId && it.emoji == emoji
                    }
                    val hasReacted = chatService.observeReactions(conversationId).first().containsOwnReaction()
                    val operation = if (hasReacted) ReactionOperation.REMOVE else ReactionOperation.ADD
                    chatService.sendReaction(
                        conversationId = conversationId,
                        relationshipId = relationshipId,
                        localIdentityId = localIdentityId,
                        recipientId = recipientId,
                        targetMessageId = messageId,
                        emoji = emoji,
                        operation = operation
                    )
                    // The service can return without committing when a connection is unavailable.
                    check(chatService.observeReactions(conversationId).first().containsOwnReaction() != hasReacted) {
                        "Couldn't update reaction. Check the connection and try again."
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(error = e.message ?: "Failed to update reaction") }
            }
        }
    }

    fun deleteForMe(messageId: String) {
        viewModelScope.launch {
            try {
                chatService.deleteForMe(
                    conversationId = conversationId,
                    messageId = messageId
                )
                mediaService?.deleteMediaForMessage(messageId, cleanupLocalFile = true)
            } catch (e: Exception) {
                _uiState.update { it.copy(error = e.message ?: "Failed to delete message locally") }
            }
        }
    }

    fun deleteForEveryone(messageId: String) {
        viewModelScope.launch {
            try {
                chatService.deleteForEveryone(
                    conversationId = conversationId,
                    relationshipId = relationshipId,
                    localIdentityId = localIdentityId,
                    recipientId = recipientId,
                    targetMessageId = messageId
                )
                mediaService?.deleteMediaForMessage(messageId, cleanupLocalFile = true)
            } catch (e: Exception) {
                _uiState.update { it.copy(error = e.message ?: "Failed to delete message for everyone") }
            }
        }
    }

    fun deleteMessage(messageId: String) {
        deleteForEveryone(messageId)
    }

    fun sendText() {
        if (_uiState.value.isSending) return
        val text = _uiState.value.composerText.trim()
        if (text.isEmpty()) return

        val editing = _uiState.value.editingMessage
        if (editing != null) {
            _uiState.update { it.copy(isSending = true, error = null) }
            viewModelScope.launch {
                try {
                    chatService.editMessage(
                        conversationId = conversationId,
                        relationshipId = relationshipId,
                        localIdentityId = localIdentityId,
                        recipientId = recipientId,
                        targetMessageId = editing.logicalMessageId,
                        newText = text
                    )
                    if (_uiState.value.editingMessage?.logicalMessageId == editing.logicalMessageId &&
                        _uiState.value.composerText.trim() == text) cancelEditing()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    _uiState.update { it.copy(error = e.message ?: "Edit failed") }
                } finally {
                    _uiState.update { it.copy(isSending = false) }
                }
            }
            return
        }

        val replyToId = _uiState.value.replyingTo?.logicalMessageId

        typingDebounceJob?.cancel()
        if (isTypingLocally) {
            isTypingLocally = false
            viewModelScope.launch {
                presenceService?.sendTypingStop(relationshipId, conversationId)
            }
        }

        draftJob?.cancel()
        val previousReply = _uiState.value.replyingTo
        restoredReplyId = null
        _uiState.update {
            it.copy(
                isSending = true,
                error = null,
                composerText = if (it.composerText.trim() == text) "" else it.composerText,
                replyingTo = null
            )
        }
        viewModelScope.launch {
            try {
                chatService.sendTextMessage(
                    conversationId = conversationId,
                    relationshipId = relationshipId,
                    localIdentityId = localIdentityId,
                    recipientId = recipientId,
                    text = text,
                    replyToMessageId = replyToId
                )
                persistDraft(0)
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        composerText = if (it.composerText.isEmpty()) text else it.composerText,
                        replyingTo = it.replyingTo ?: previousReply,
                        error = e.message ?: "Send failed"
                    )
                }
            } finally {
                _uiState.update { it.copy(isSending = false) }
            }
        }
    }

    fun clearScheduledComposer(text: String, replyId: String?) {
        val current = _uiState.value
        if (current.editingMessage != null || current.composerText != text || current.replyingTo?.logicalMessageId != replyId) return
        restoredReplyId = null
        _uiState.update { it.copy(composerText = "", replyingTo = null) }
        persistDraft(0)
    }

    private fun persistDraft(debounceMs: Long = 500) {
        draftChanged = true
        if (_uiState.value.editingMessage != null) return
        val service = productivity ?: return
        val snapshot = _uiState.value
        draftJob?.cancel()
        draftJob = viewModelScope.launch {
            delay(debounceMs)
            try { service.saveDraft(conversationId, snapshot.composerText, snapshot.replyingTo?.logicalMessageId ?: restoredReplyId) }
            catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                _uiState.update { it.copy(error = "Unable to save draft: ${error.message}") }
            }
        }
    }

    fun setStarred(ids: Set<String>, enabled: Boolean) { viewModelScope.launch {
        try { productivity?.setStarred(ids, enabled) }
        catch (error: Exception) { _uiState.update { it.copy(error = error.message) } }
    } }

    // ═══════════════════════════════════════════════════════════════
    //  Media Sending Methods
    // ═══════════════════════════════════════════════════════════════

    fun downloadMedia(mediaId: String) {
        viewModelScope.launch {
            try { requireNotNull(mediaService) { "Media service unavailable" }.resumeTransfer(mediaId) }
            catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                _uiState.update { it.copy(error = error.message ?: "Unable to download attachment") }
            }
        }
    }

    suspend fun sendAttachment(attachment: com.torxone.app.ui.components.PendingAttachment) {
        val service = requireNotNull(mediaService) { "Media service unavailable" }
        val reply = _uiState.value.replyingTo
        service.sendPickedAttachment(
            conversationId, relationshipId, localIdentityId, recipientId, attachment.type,
            requireNotNull(attachment.uri) { "Select the attachment again" }, attachment.name,
            attachment.mimeType, attachment.messageId, reply?.logicalMessageId
        )
        _uiState.update { if (it.replyingTo == reply) it.copy(replyingTo = null) else it }
    }

    fun discardAttachment(messageId: String) {
        viewModelScope.launch { mediaService?.discardPickedAttachment(messageId) }
    }

    fun sendVoiceNote(bytes: ByteArray, durationMs: Long, waveform: ByteArray? = null) {
        sendMediaInternal(
            type = MediaType.VOICE_NOTE,
            fileName = "voice_note.wav",
            mimeType = "audio/wav",
            bytes = bytes,
            durationMs = durationMs,
            waveformData = waveform
        )
    }

    private fun sendMediaInternal(
        type: MediaType,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
        durationMs: Long? = null,
        thumbnailBytes: ByteArray? = null,
        waveformData: ByteArray? = null
    ) {
        val replyToId = _uiState.value.replyingTo?.logicalMessageId
        _uiState.update { it.copy(replyingTo = null) }

        viewModelScope.launch {
            try {
                val preview = if (type == MediaType.IMAGE) withContext(Dispatchers.IO) {
                    thumbnailBytes?.let { com.torxone.app.ui.components.LocalImagePreview.thumbnail(it) }
                        ?: com.torxone.app.ui.components.LocalImagePreview.thumbnail(bytes)
                } else thumbnailBytes
                mediaService?.sendMedia(
                    conversationId = conversationId,
                    relationshipId = relationshipId,
                    localIdentityId = localIdentityId,
                    recipientId = recipientId,
                    type = type,
                    fileName = fileName,
                    mimeType = mimeType,
                    rawBytes = bytes,
                    durationMs = durationMs,
                    thumbnailBytes = preview,
                    waveformData = waveformData,
                    replyToMessageId = replyToId
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(error = e.message ?: "Failed to send media") }
            }
        }
    }

    // ═══════════════════════════════════════════════════════════════
    //  Voice Recording Controls
    // ═══════════════════════════════════════════════════════════════

    fun startVoiceRecording() {
        val started = voiceNoteRecorder?.startRecording() ?: true
        if (!started) {
            _uiState.update { it.copy(error = "Microphone recording permission or device unavailable") }
            return
        }
        _uiState.update {
            it.copy(
                voiceRecording = VoiceRecordingState(
                    isRecording = true,
                    elapsedDurationMs = 0L,
                    amplitudeLevels = emptyList()
                )
            )
        }
        recordingTimerJob?.cancel()
        recordingTimerJob = viewModelScope.launch {
            val startTime = System.currentTimeMillis()
            val ampHistory = mutableListOf<Float>()
            while (isActive) {
                delay(100)
                val elapsed = System.currentTimeMillis() - startTime
                val currentAmp = voiceNoteRecorder?.amplitudeFlow?.value ?: 0.2f
                ampHistory.add(currentAmp)
                if (ampHistory.size > 30) ampHistory.removeAt(0)
                _uiState.update {
                    it.copy(
                        voiceRecording = it.voiceRecording.copy(
                            elapsedDurationMs = elapsed,
                            amplitudeLevels = ampHistory.toList()
                        )
                    )
                }
            }
        }
    }

    fun cancelVoiceRecording() {
        recordingTimerJob?.cancel()
        voiceNoteRecorder?.cancelRecording()
        _uiState.update { it.copy(voiceRecording = VoiceRecordingState(isRecording = false)) }
    }

    fun finishVoiceRecording() {
        val elapsed = _uiState.value.voiceRecording.elapsedDurationMs
        recordingTimerJob?.cancel()
        _uiState.update { it.copy(voiceRecording = VoiceRecordingState(isRecording = false)) }

        if (elapsed < 500) {
            // Tap too short — cancel and treat as accidental tap
            voiceNoteRecorder?.cancelRecording()
            return
        }

        viewModelScope.launch {
            val result = voiceNoteRecorder?.stopRecording()
            if (result == null) {
                _uiState.update { it.copy(error = "Audio recording failed or microphone was unavailable") }
                return@launch
            }
            sendVoiceNote(result.audioData, result.durationMs, result.waveform)
        }
    }

    fun cancelMediaTransfer(mediaId: String) {
        viewModelScope.launch {
            try { requireNotNull(mediaService) { "Media service unavailable" }.cancelTransfer(mediaId) }
            catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                _uiState.update { it.copy(error = "Unable to cancel this transfer. Try again.") }
            }
        }
    }

    fun pauseMediaTransfer(mediaId: String) {
        viewModelScope.launch {
            try { requireNotNull(mediaService) { "Media service unavailable" }.pauseTransfer(mediaId) }
            catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                _uiState.update { it.copy(error = "Unable to pause this transfer. Try again.") }
            }
        }
    }

    fun markConversationRead() {
        viewModelScope.launch {
            if (presentationClosed || timeline?.isVisible == false) return@launch
            try {
                chatService.markConversationRead(
                    conversationId = conversationId,
                    relationshipId = relationshipId,
                    localIdentityId = localIdentityId,
                    recipientId = recipientId
                )
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.e(TAG, "Failed to mark conversation read")
                _uiState.update { it.copy(error = "Couldn't update read status. Reopen this chat to try again.") }
            }
        }
    }

    fun clearError() {
        _uiState.update { it.copy(error = null) }
    }

    fun loadEarlierMessages() = readTimeline { loadEarlier() }
    fun openTimelineMessage(messageId: String) = readTimeline { openMessage(messageId) }
    fun jumpToLatestMessages() = readTimeline { jumpToLatest() }
    private fun readTimeline(action: suspend com.torxone.app.ui.timeline.ChatTimelineRepository.() -> Unit) {
        val repository = timeline ?: return
        viewModelScope.launch {
            try { repository.action() }
            catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                _uiState.update { it.copy(error = "Could not load this part of the conversation. Try again.") }
            }
        }
    }

    suspend fun persistPendingDraftOnClose() {
        if (!draftChanged) return
        val service = productivity ?: return
        val snapshot = _uiState.value
        val original = composerBeforeEdit
        val text = original?.first ?: snapshot.composerText
        val reply = original?.second?.logicalMessageId ?: snapshot.replyingTo?.logicalMessageId ?: restoredReplyId
        service.saveDraft(conversationId, text, reply)
    }

    override fun onCleared() {
        super.onCleared()
        typingDebounceJob?.cancel()
        recordingTimerJob?.cancel()
        voiceNoteRecorder?.cancelRecording()
        if (isTypingLocally) {
            isTypingLocally = false
            viewModelScope.launch {
                presenceService?.sendTypingStop(relationshipId, conversationId)
            }
        }
    }
}
