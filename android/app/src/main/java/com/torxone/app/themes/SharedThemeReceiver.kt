package com.torxone.app.themes

import com.torxone.app.connection.Connection
import com.torxone.app.data.TorXDatabase
import com.torxone.app.data.entity.ConversationType
import com.torxone.app.incoming.ChatReceiver
import com.torxone.app.protocol.SecureEnvelope
import com.torxone.app.protocol.MessageType

/** Transaction-only receiver: no transport, filesystem or notification side effects before commit. */
class SharedThemeReceiver(private val db: TorXDatabase, private val chatReceiver: ChatReceiver) {
    private val dao get() = db.sharedChatThemeDao()
    /** Called inside the dispatcher's ratchet/deduplication transaction. No filesystem/network work. */
    suspend fun receive(connection: Connection, envelope: SecureEnvelope): String? {
        require(envelope.groupMetadata == null && envelope.expiresAt == null && envelope.directionSequence > 0)
        val contact = requireNotNull(db.contactDao().getByRelationshipId(connection.relationshipId))
        require(contact.isRemoteIdentityKnown && contact.remoteIdentityId == envelope.senderIdentity)
        val localConversation = contact.conversationId
        require(db.conversationDao().getById(localConversation)?.type == ConversationType.DIRECT)
        db.messageDao().getById(envelope.logicalMessageId)?.let { previous ->
            require(previous.conversationId == localConversation && previous.senderId == envelope.senderIdentity &&
                previous.type == MessageType.CHAT_THEME.name) { "Theme message identity conflict" }
            return null
        }
        val change = SharedThemePolicy.decode(envelope.payload)
        if (!SharedThemePolicy.wins(change.revision, envelope.senderIdentity, envelope.logicalMessageId, dao.get(localConversation))) return null
        dao.save(SharedChatThemeEntity(localConversation, change.revision, envelope.senderIdentity, envelope.logicalMessageId,
            envelope.payload.toString(Charsets.UTF_8), change.wallpaperMessageId, change.wallpaperSha256, null, envelope.timestamp))
        check(chatReceiver.receiveTextMessage(connection, envelope.copy(payload = "Chat theme changed".toByteArray()), notify = false))
        return envelope.logicalMessageId
    }

    suspend fun afterCommit(messageId: String) { chatReceiver.notifyCommittedMessage(messageId) }

}
