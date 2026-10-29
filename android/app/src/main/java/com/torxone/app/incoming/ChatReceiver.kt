package com.torxone.app.incoming

import android.util.Log
import com.torxone.app.agent.DeliveryStatus
import com.torxone.app.connection.Connection
import com.torxone.app.data.dao.ConversationDao
import com.torxone.app.data.dao.MessageDao
import com.torxone.app.data.entity.ConversationEntity
import com.torxone.app.data.entity.ConversationType
import com.torxone.app.data.entity.MessageDirection
import com.torxone.app.data.entity.MessageEntity
import com.torxone.app.notifications.TorXNotificationManager
import com.torxone.app.protocol.MessageType
import com.torxone.app.protocol.SecureEnvelope

class ChatReceiver(
    private val messageDao: MessageDao,
    private val conversationDao: ConversationDao,
    private val activeConversationTracker: ActiveConversationTracker,
    private val notificationManager: TorXNotificationManager? = null,
    private val contactDao: com.torxone.app.data.dao.ContactDao? = null,
    private val groupDao: com.torxone.app.data.dao.GroupDao? = null
) {
    companion object {
        private const val TAG = "ChatReceiver"
    }

    suspend fun receiveTextMessage(
        connection: Connection,
        envelope: SecureEnvelope,
        notify: Boolean = true
    ): Boolean {
        val messageId = envelope.logicalMessageId
        val text = String(envelope.payload, Charsets.UTF_8)
        val expired = com.torxone.app.privacy.DisappearingPolicy.expired(envelope.expiresAt, System.currentTimeMillis())

        val isGroup = envelope.groupMetadata != null
        val conversationId: String
        val conversationTitle: String

        if (isGroup) {
            val groupId = envelope.groupMetadata!!.groupId
            conversationId = groupId
            conversationTitle = groupDao?.getById(groupId)?.title ?: "Group"
        } else {
            // DIRECT conversation: NEVER trust the wire envelope.conversationId.
            // Derive strictly from authenticated connection.relationshipId -> ContactEntity.conversationId
            if (contactDao != null) {
                val contact = contactDao.getByRelationshipId(connection.relationshipId)
                if (contact == null || contact.conversationId.isBlank()) {
                    Log.e(TAG, "[RX REJECT] Authenticated relationship lacks a local conversation mapping")
                    return false
                }
                conversationId = contact.conversationId
                conversationTitle = contact.displayName.ifBlank { "Contact" }
            } else {
                conversationId = envelope.conversationId
                conversationTitle = "Contact"
            }
        }

        Log.i(TAG, "[RX] Message routed to local conversation")

        if (messageDao.exists(messageId)) {
            Log.d(TAG, "[RX] already exists in DB")
            return true
        }

        var conv = conversationDao.getById(conversationId)
        if (conv == null) {
            conv = ConversationEntity(
                conversationId = conversationId,
                type = if (isGroup) ConversationType.GROUP else ConversationType.DIRECT,
                title = conversationTitle,
                unreadCount = 0,
                lastMessageId = messageId,
                lastMessagePreview = if (expired) null else text.take(100),
                lastMessageTime = envelope.timestamp
            )
            conversationDao.upsert(conv)
        }

        val isActive = activeConversationTracker.getActiveConversationId() == conversationId
        val unreadIncrement = if (isActive) 0 else 1
        val now = System.currentTimeMillis()

        val messageEntity = MessageEntity(
            logicalMessageId = messageId,
            conversationId = conversationId,
            senderId = envelope.senderIdentity,
            type = envelope.messageType.name,
            body = if (expired) null else text,
            direction = MessageDirection.INCOMING,
            status = if (isActive) DeliveryStatus.READ.name else DeliveryStatus.DELIVERED.name,
            createdAt = envelope.timestamp,
            receivedAt = now,
            readAt = if (isActive) now else null,
            replyToMessageId = if (expired) null else envelope.replyToMessageId,
            expiresAt = envelope.expiresAt,
            deletedAt = if (expired) now else null
        )

        messageDao.insertIfAbsent(messageEntity)

        if (expired) return true // Commit and ACK, but never display or notify delayed plaintext.

        conversationDao.updateLastMessage(
            conversationId = conversationId,
            messageId = messageId,
            preview = text.take(100),
            time = envelope.timestamp
        )
        conversationDao.unarchive(conversationId)
        conversationDao.updateManuallyUnread(conversationId, false)

        if (!isActive) {
            conversationDao.updateUnreadCount(conversationId, conv.unreadCount + unreadIncrement)
        } else {
            conversationDao.updateUnreadCount(conversationId, 0)
        }

        if (notify) notificationManager?.handleIncomingTextMessage(
            conversationId = conversationId,
            messageId = messageId,
            senderId = envelope.senderIdentity,
            text = text,
            timestamp = envelope.timestamp
        )

        Log.i(TAG, "[DB] persisted successfully")
        return true
    }
    /** Theme handlers call this only after the dispatcher commits Room and ratchet state. */
    suspend fun notifyCommittedMessage(messageId: String) {
        val message = messageDao.getById(messageId) ?: return
        if (message.type != MessageType.CHAT_THEME.name || message.deletedAt != null) return
        notificationManager?.handleIncomingTextMessage(message.conversationId, message.logicalMessageId,
            message.senderId, message.body ?: "Chat theme changed", message.createdAt)
    }

}
