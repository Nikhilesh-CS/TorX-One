package com.torxone.app.themes

import android.content.Context
import androidx.room.withTransaction
import com.torxone.app.agent.DeliveryStatus
import com.torxone.app.connection.*
import com.torxone.app.data.TorXDatabase
import com.torxone.app.data.entity.*
import com.torxone.app.incoming.ChatReceiver
import com.torxone.app.media.*
import com.torxone.app.protocol.*
import com.torxone.app.ui.appearance.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private class SharedWallpaperRejected : Exception()

/** Room owns theme state; the normal ratchet/outbox and media service own all delivery. */
class SharedChatThemeService(private val context: Context, private val db: TorXDatabase,
    private val connections: ConnectionManager, private val coordinator: RelationshipSendCoordinator,
    private val media: MediaService, private val chatReceiver: ChatReceiver,
    private val identity: () -> String?, private val accent: suspend () -> String,
    private val canChange: suspend () -> Boolean = { true },
    private val onRemoteThemeApplied: (suspend (String) -> Unit)? = null) {
    private val assets = WallpaperAssetStorage(context)
    private val mediaStorage = MediaStorage(context)
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val wakeSignal = Channel<Unit>(Channel.CONFLATED)
    private var worker: Job? = null
    private val dao get() = db.sharedChatThemeDao()

    fun observe(conversationId: String) = dao.observe(conversationId).map { row -> row?.let {
        val config = SharedThemePolicy.decode(it.payload.toByteArray()).appearance
        ResolvedChatAppearance(config.copy(wallpaperAssetId = it.localWallpaperAssetId), false, it.wallpaperRejected)
    } }

    suspend fun save(conversationId: String, chosen: ChatAppearance) = withContext(Dispatchers.IO) {
        locks.computeIfAbsent(conversationId) { Mutex() }.withLock {
            check(canChange()) { "Unlock TorX to change the shared theme" }
            require(db.conversationDao().getById(conversationId)?.type == ConversationType.DIRECT) { "Shared themes require a direct chat" }
            val contact = requireNotNull(db.contactDao().getByConversationId(conversationId)) { "Contact unavailable" }
            require(contact.isRemoteIdentityKnown) { "Reconnect this contact before sharing a theme" }
            val capabilities = db.featureDao().capabilities(contact.relationshipId)?.features?.split(',').orEmpty()
            require(PeerFeature.CHAT_THEME_V1.name in capabilities) { "Both people need the shared-theme update. Update both apps and reconnect before applying." }
            val sender = requireNotNull(identity()) { "Unlock your identity first" }
            val connection = requireNotNull(connections.getConnectionByRelationship(contact.relationshipId)) { "Secure connection unavailable" }
            val base = chosen.normalized()
            val safe = base.copy(accentId = base.effectiveAccentId ?: accent(), photoAccentId = null)
            val event = UUID.randomUUID().toString()
            val assetMessage = if (safe.wallpaperType == "PHOTO") UUID.randomUUID().toString() else null
            val assetFile = if (assetMessage != null) requireNotNull(assets.resolve(safe.wallpaperAssetId)) { "Choose the wallpaper photo again" } else null
            val hash = assetFile?.let { file -> withContext(Dispatchers.IO) {
                require(file.length() in 1..SharedThemePolicy.MAX_WALLPAPER_BYTES.toLong())
                digest(file.readBytes())
            } }
            val revision = Math.addExact(dao.get(conversationId)?.revision ?: 0L, 1L)
            val change = SharedThemeChange(revision = revision, appearance = safe.copy(wallpaperAssetId = null),
                wallpaperMessageId = assetMessage, wallpaperSha256 = hash)
            val bytes = SharedThemePolicy.encode(change)
            val now = System.currentTimeMillis()
            coordinator.sendSequenced(contact.relationshipId, connection,
                buildEnvelope = { seq -> SecureEnvelope(logicalMessageId = event, conversationId = conversationId,
                    senderIdentity = sender, recipientBinding = contact.remoteIdentityId,
                    messageType = MessageType.CHAT_THEME, timestamp = now, payload = bytes, directionSequence = seq) },
                persistDomain = { seq, _, ciphertext ->
                    check(canChange()) { "Unlock TorX to change the shared theme" }
                    if (SharedThemePolicy.wins(revision, sender, event, dao.get(conversationId))) {
                        dao.save(SharedChatThemeEntity(conversationId, revision, sender, event, bytes.toString(Charsets.UTF_8),
                            assetMessage, hash, if (assetMessage != null) safe.wallpaperAssetId else null, now))
                    }
                    db.messageDao().insertIfAbsent(MessageEntity(event, conversationId, sender, MessageType.CHAT_THEME.name,
                        "Chat theme changed", MessageDirection.OUTGOING, DeliveryStatus.QUEUED.name, now))
                    db.outboxDao().insert(OutboxEntity(UUID.randomUUID().toString(), event, conversationId,
                        connection.connectionId, connection.sendQueueId, ciphertext, connection.sendAuth,
                        DeliveryStatus.QUEUED.name, createdAt = now, updatedAt = now, applicationSequence = seq,
                        relationshipId = connection.relationshipId))
                    db.conversationDao().updateLastMessage(conversationId, event, "Chat theme changed", now)
                    db.conversationDao().unarchive(conversationId)
                    Unit
                })
            wakeSignal.trySend(Unit)
        }
    }

    private val receiver = SharedThemeReceiver(db, chatReceiver)
    suspend fun receive(connection: Connection, envelope: SecureEnvelope): String? = receiver.receive(connection, envelope)
    suspend fun afterCommit(messageId: String) {
        receiver.afterCommit(messageId)
        val conversationId = db.messageDao().getById(messageId)?.conversationId
        if (conversationId != null) {
            try { onRemoteThemeApplied?.invoke(conversationId) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {}
        }
        wakeSignal.trySend(Unit)
    }

    /** Durable row is also the wallpaper intent: process death cannot lose an accepted photo upload. */
    fun start(scope: CoroutineScope) {
        if (worker?.isActive == true) return
        worker = scope.launch(Dispatchers.IO) {
            var after: String? = null
            val retries = linkedMapOf<String, Pair<Int, Long>>()
            while (isActive) {
                try {
                    val batch = dao.pendingWallpapers(after)
                    after = batch.lastOrNull()?.conversationId
                    for (row in batch) {
                        if ((retries[row.eventId]?.second ?: 0L) > android.os.SystemClock.elapsedRealtime()) continue
                        try { reconcileWallpaper(row); retries.remove(row.eventId) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: SharedWallpaperRejected) {
                            dao.rejectWallpaper(row.conversationId, row.eventId)
                            retries.remove(row.eventId)
                        }
                        catch (_: Exception) {
                            val attempt = minOf(64, (retries[row.eventId]?.first ?: 0) + 1)
                            retries[row.eventId] = attempt to android.os.SystemClock.elapsedRealtime() + SharedWallpaperRetryPolicy.delayMs(attempt)
                            if (retries.size > 128) retries.remove(retries.keys.first())
                        }
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { after = null }
                withTimeoutOrNull(5_000) { wakeSignal.receive() }
            }
        }
    }
    private suspend fun reconcileWallpaper(row: SharedChatThemeEntity) {
        if (dao.get(row.conversationId)?.eventId != row.eventId) return
        val messageId = requireNotNull(row.wallpaperMessageId)
        val localIdentity = identity() ?: return
        val owner = db.messageDao().getById(messageId)
        if (row.authorId == localIdentity && owner == null) {
            val contact = db.contactDao().getByConversationId(row.conversationId) ?: return
            require(contact.isRemoteIdentityKnown)
            val file = assets.resolve(row.localWallpaperAssetId) ?: throw SharedWallpaperRejected()
            val bytes = withContext(Dispatchers.IO) {
                if (file.length() !in 1..SharedThemePolicy.MAX_WALLPAPER_BYTES.toLong()) throw SharedWallpaperRejected()
                file.readBytes()
            }
            if (digest(bytes) != row.wallpaperSha256) throw SharedWallpaperRejected()
            media.sendMedia(row.conversationId, contact.relationshipId, localIdentity, contact.remoteIdentityId,
                MediaType.IMAGE, "shared-wallpaper.jpg", "image/jpeg", bytes,
                logicalMessageId = messageId, purpose = SharedThemePolicy.WALLPAPER_PURPOSE)
            return
        }
        if (row.localWallpaperAssetId != null || owner == null) return
        if (owner.conversationId != row.conversationId || owner.senderId != row.authorId ||
            owner.type != SharedThemePolicy.WALLPAPER_MESSAGE_TYPE || owner.deletedAt != null) throw SharedWallpaperRejected()
        val attachment = db.mediaDao().getByMessageId(messageId) ?: return
        if (attachment.fileSize !in 1..SharedThemePolicy.MAX_WALLPAPER_BYTES.toLong() || attachment.mimeType != "image/jpeg") throw SharedWallpaperRejected()
        if (attachment.status != MediaStatus.COMPLETE.name || attachment.localPath == null) {
            if (attachment.status in setOf(MediaStatus.QUEUED.name, MediaStatus.PAUSED.name, MediaStatus.FAILED.name)) media.resumeTransfer(attachment.mediaId)
            return
        }
        val asset = try {
            val file = mediaStorage.ownedFile(attachment.localPath)
            assets.importReceived(file, requireNotNull(row.wallpaperSha256))
        } catch (_: IllegalArgumentException) { throw SharedWallpaperRejected() }
        db.withTransaction {
            dao.setLocalWallpaper(row.conversationId, row.eventId, asset)
        }
    }
    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
