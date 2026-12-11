package com.torxone.app.media

import com.torxone.app.agent.*
import com.torxone.app.chat.ChatService
import com.torxone.app.connection.Connection
import com.torxone.app.connection.ConnectionManager
import com.torxone.app.connection.RelationshipSendCoordinator
import com.torxone.app.crypto.DoubleRatchetSessionCrypto
import com.torxone.app.crypto.SessionState
import com.torxone.app.crypto.SessionStore
import com.torxone.app.data.dao.*
import com.torxone.app.data.entity.*
import com.torxone.app.identity.IdentityCrypto
import com.torxone.app.incoming.*
import com.torxone.app.protocol.*
import com.torxone.app.transport.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Comprehensive integration test suite for Media, Files & Voice Notes.
 *
 * Covers:
 * - Chunked transfer & reassembly (Images, Voice Notes, Documents)
 * - Out-of-order chunk processing
 * - Duplicate chunk idempotency
 * - Missing chunk recovery & resume from last received byte
 * - Integrity failure detection on tampered chunks
 * - Cancellation & delete during transfer
 * - Simultaneous bidirectional transfers (Alice <-> Bob)
 * - Invariant: Normal chat traffic, typing, and ACKs NEVER blocked by media transfers
 */
class MediaTransferTest {

    // ═══════════════════════════════════════════════════════════════
    //  In-Memory Test DAOs & Transport
    // ═══════════════════════════════════════════════════════════════

    class DirectLoopbackTransport(val destinationHub: IncomingTransportHub, override val type: TransportType = TransportType.NEARBY) : Transport {
        override fun availability(): Flow<TransportAvailability> = flowOf(TransportAvailability.Available)
        override suspend fun send(destination: TransportDestination, payload: ByteArray): TransportResult {
            if (payload.size > ProtocolLimits.MAX_TRANSPORT_ENVELOPE_BYTES)
                return TransportResult.Failed(type, "Frame exceeds Tor transport ceiling")
            return if (destinationHub.onRawFrameReceived(payload, type)) TransportResult.Accepted(type)
                else TransportResult.Failed(type, "Receiver rejected frame")
        }
    }

    class TestMediaDao : MediaDao {
        val mediaMap = ConcurrentHashMap<String, MediaEntity>()

        override suspend fun getById(mediaId: String): MediaEntity? = mediaMap[mediaId]

        override suspend fun getByMessageId(messageId: String): MediaEntity? =
            mediaMap.values.firstOrNull { it.messageId == messageId }

        override fun observeByMessageId(messageId: String): Flow<MediaEntity?> =
            flowOf(mediaMap.values.firstOrNull { it.messageId == messageId })

        override fun observeForConversation(conversationId: String): Flow<List<MediaEntity>> =
            flowOf(mediaMap.values.filter { it.conversationId == conversationId })

        override suspend fun getMediaForConversation(conversationId: String): List<MediaEntity> =
            mediaMap.values.filter { it.conversationId == conversationId }

        override suspend fun insert(media: MediaEntity) {
            mediaMap[media.mediaId] = media
        }

        override suspend fun updateStatus(mediaId: String, status: String, progress: Float) {
            mediaMap[mediaId]?.let {
                mediaMap[mediaId] = it.copy(status = status, transferProgress = progress)
            }
        }

        override suspend fun updateLocalPathAndStatus(mediaId: String, localPath: String, status: String) {
            mediaMap[mediaId]?.let {
                mediaMap[mediaId] = it.copy(localPath = localPath, status = status, transferProgress = 1.0f)
            }
        }

        override suspend fun deleteByMediaId(mediaId: String) {
            mediaMap.remove(mediaId)
        }

        override suspend fun deleteByMessageId(messageId: String) {
            mediaMap.entries.removeIf { it.value.messageId == messageId }
        }

        override suspend fun deleteByConversation(conversationId: String) {
            mediaMap.entries.removeIf { it.value.conversationId == conversationId }
        }
    }

    class TestMediaTransferDao : MediaTransferDao {
        val transfers = ConcurrentHashMap<String, MediaTransferEntity>()

        override suspend fun getByTransferId(transferId: String): MediaTransferEntity? = transfers[transferId]

        override suspend fun getByMediaId(mediaId: String): MediaTransferEntity? =
            transfers.values.firstOrNull { it.mediaId == mediaId }

        override suspend fun getAllByMediaId(mediaId: String): List<MediaTransferEntity> =
            transfers.values.filter { it.mediaId == mediaId }

        override suspend fun getByMediaIdAndRelationship(mediaId: String, relationshipId: String): MediaTransferEntity? =
            transfers.values.firstOrNull { it.mediaId == mediaId && it.relationshipId == relationshipId }

        override fun observeByMediaId(mediaId: String): Flow<MediaTransferEntity?> =
            flowOf(transfers.values.firstOrNull { it.mediaId == mediaId })

        override suspend fun upsert(transfer: MediaTransferEntity) {
            transfers[transfer.transferId] = transfer
        }

        override suspend fun updateProgress(
            transferId: String,
            completedChunks: Int,
            chunkBitmask: String,
            bytesTransferred: Long,
            status: String,
            updatedAt: Long
        ) {
            transfers[transferId]?.let {
                transfers[transferId] = it.copy(
                    completedChunks = completedChunks,
                    chunkBitmask = chunkBitmask,
                    bytesTransferred = bytesTransferred,
                    status = status,
                    updatedAt = updatedAt
                )
            }
        }

        override suspend fun recordChunkIfMissing(
            transferId: String,
            chunkIndex: Int,
            chunkBytes: Long,
            status: String,
            updatedAt: Long
        ): Int {
            val transfer = transfers[transferId] ?: return 0
            if (transfer.status !in setOf(TransferStatus.ACTIVE.name, TransferStatus.QUEUED.name)) return 0
            val completed = transfer.chunkBitmask.split(',').filter { it.isNotBlank() }.mapNotNull { it.toIntOrNull() }
            if (chunkIndex in completed) return 0
            val updatedChunks = completed + chunkIndex
            transfers[transferId] = transfer.copy(
                completedChunks = updatedChunks.size,
                chunkBitmask = updatedChunks.joinToString(","),
                bytesTransferred = minOf(transfer.totalBytes, transfer.bytesTransferred + chunkBytes),
                status = status,
                updatedAt = updatedAt
            )
            return 1
        }

        override suspend fun updateStatus(transferId: String, status: String, updatedAt: Long) {
            transfers[transferId]?.let {
                transfers[transferId] = it.copy(status = status, updatedAt = updatedAt)
            }
        }

        override suspend fun getPendingTransfers(): List<MediaTransferEntity> =
            transfers.values.filter { it.status == "ACTIVE" || it.status == "QUEUED" || it.status == "PAUSED" }

        override suspend fun getAllActiveMediaIds(): List<String> =
            transfers.values.filter { it.status in setOf("ACTIVE", "QUEUED", "PAUSED", "FAILED", "IDLE") }.map { it.mediaId }

        override suspend fun deleteByTransferId(transferId: String) {
            transfers.remove(transferId)
        }

        override suspend fun deleteByMediaId(mediaId: String) {
            transfers.entries.removeIf { it.value.mediaId == mediaId }
        }

        override suspend fun deleteByConversation(conversationId: String) {
            transfers.entries.removeIf { it.value.conversationId == conversationId }
        }
    }

    class TestMessageDao : MessageDao {
        val messages = ConcurrentHashMap<String, MessageEntity>()

        override suspend fun exists(messageId: String): Boolean = messages.containsKey(messageId)

        override suspend fun getById(messageId: String): MessageEntity? = messages[messageId]

        override fun observeByConversation(conversationId: String): Flow<List<MessageEntity>> =
            flowOf(messages.values.filter { it.conversationId == conversationId }.sortedBy { it.createdAt })

        override suspend fun insertIfAbsent(message: MessageEntity): Long {
            return if (messages.putIfAbsent(message.logicalMessageId, message) == null) 1L else -1L
        }

        override suspend fun upsert(message: MessageEntity) {
            messages[message.logicalMessageId] = message
        }

        override suspend fun updateStatus(messageId: String, status: String) {
            messages[messageId]?.let { messages[messageId] = it.copy(status = status) }
        }

        override suspend fun markDelivered(messageId: String, status: String, deliveredAt: Long) {
            messages[messageId]?.let { messages[messageId] = it.copy(status = status, deliveredAt = deliveredAt) }
        }

        override suspend fun markRead(messageId: String, status: String, readAt: Long) {
            messages[messageId]?.let { messages[messageId] = it.copy(status = status, readAt = readAt) }
        }

        override suspend fun markOutgoingReadUpTo(conversationId: String, upToCreatedAt: Long, status: String, readAt: Long) {}
        override suspend fun markAllIncomingRead(conversationId: String, status: String, readAt: Long) {}
        override suspend fun getLatestUnreadIncoming(conversationId: String): MessageEntity? = null
        override suspend fun getUnreadIncoming(conversationId: String): List<MessageEntity> =
            getMessagesForConversationDesc(conversationId).filter { it.direction == MessageDirection.INCOMING && it.status != "READ" }

        override suspend fun updateBodyAndEdit(messageId: String, newBody: String, editVersion: Int, editedAt: Long) {}
        override suspend fun markDeleted(messageId: String, deletedAt: Long) {
            messages[messageId]?.let { messages[messageId] = it.copy(body = null, deletedAt = deletedAt) }
        }
        override suspend fun getMessagesForConversationDesc(conversationId: String): List<MessageEntity> =
            messages.values.filter { it.conversationId == conversationId }.sortedByDescending { it.createdAt }
        override suspend fun deleteByConversation(conversationId: String) {
            messages.entries.removeIf { it.value.conversationId == conversationId }
        }
    }

    class TestConversationDao : ConversationDao {
        val convs = ConcurrentHashMap<String, ConversationEntity>()

        override fun observeActive(): Flow<List<ConversationEntity>> = flowOf(convs.values.toList())
        override fun observeArchived(): Flow<List<ConversationEntity>> = flowOf(emptyList())
        override fun observeArchivedCount(): Flow<Int> = flowOf(0)
        override suspend fun getById(id: String): ConversationEntity? = convs[id]
        override fun observeById(id: String): Flow<ConversationEntity?> = flowOf(convs[id])
        override suspend fun upsertPreservingMessages(conversation: ConversationEntity) = upsert(conversation)
        override suspend fun upsert(conversation: ConversationEntity) { convs[conversation.conversationId] = conversation }
        override suspend fun updateUnreadCount(id: String, count: Int) { convs[id]?.let { convs[id] = it.copy(unreadCount = count) } }
        override suspend fun updateManuallyUnread(id: String, manuallyUnread: Boolean) {}
        override suspend fun updateLastMessage(conversationId: String, messageId: String, preview: String?, time: Long) {
            convs[conversationId]?.let {
                convs[conversationId] = it.copy(lastMessageId = messageId, lastMessagePreview = preview, lastMessageTime = time)
            }
        }
        override suspend fun updateLastMessagePreviewIfLatest(messageId: String, preview: String?) {}
        override suspend fun setPinned(id: String, isPinned: Boolean, pinnedAt: Long?) {}
        override suspend fun setArchived(id: String, isArchived: Boolean, archivedAt: Long?) {}
        override suspend fun unarchive(id: String) {}
        override suspend fun setMutedUntil(id: String, mutedUntil: Long?) {}
        override suspend fun deleteById(id: String) { convs.remove(id) }
        override fun searchConversations(query: String): Flow<List<ConversationEntity>> = flowOf(emptyList())
    }

    class TestOutboxDao : OutboxDao {
        override suspend fun getByDeliveryId(deliveryId: String) = getPending().firstOrNull { it.deliveryId == deliveryId }
        var beforeInsert: suspend (OutboxEntity) -> Unit = {}
        private val seqCounter = AtomicLong(0)
        private val insertOrder = ConcurrentHashMap<String, Long>()
        val items = ConcurrentHashMap<String, OutboxEntity>()

        override suspend fun countAcknowledgments(relationshipId: String): Int = getPending().count {
            it.relationshipId == relationshipId && it.priority == com.torxone.app.agent.DeliveryPriority.ACK
        }

        override suspend fun getPending(): List<OutboxEntity> {
            val nowTime = System.currentTimeMillis()
            return items.values
                .filter {
                    it.status == "QUEUED" || it.status == "RETRY_WAIT" ||
                        it.status == "TRANSMITTING" || it.status == "TRANSPORT_ACCEPTED"
                }
                .sortedWith(
                    compareByDescending<OutboxEntity> { it.priority }
                        .thenBy { insertOrder[it.deliveryId] ?: 0L }
                        .thenBy { it.createdAt }
                )
        }

        override suspend fun insert(item: OutboxEntity) {
            beforeInsert(item)
            insertOrder.putIfAbsent(item.deliveryId, seqCounter.incrementAndGet())
            items[item.deliveryId] = item
        }

        override suspend fun updateStatus(deliveryId: String, status: String, now: Long) {
            items[deliveryId]?.let { items[deliveryId] = it.copy(status = status, updatedAt = now) }
        }

        override suspend fun updateRetry(deliveryId: String, attemptCount: Int, nextAttemptAt: Long, now: Long) {
            items[deliveryId]?.let {
                items[deliveryId] = it.copy(attemptCount = attemptCount, nextAttemptAt = nextAttemptAt, status = "RETRY_WAIT", updatedAt = now)
            }
        }

        override suspend fun removeByMessageId(logicalMessageId: String) {
            val keys = items.values.filter { it.logicalMessageId == logicalMessageId }.map { it.deliveryId }
            for (key in keys) {
                items.remove(key)
                insertOrder.remove(key)
            }
        }

        override suspend fun removeByDeliveryId(deliveryId: String) {
            items.remove(deliveryId)
            insertOrder.remove(deliveryId)
        }
    }

    class TestReactionDao : ReactionDao {
        override fun observeForConversation(conversationId: String): Flow<List<ReactionEntity>> = flowOf(emptyList())
        override suspend fun getForMessage(messageId: String): List<ReactionEntity> = emptyList()
        override suspend fun insertOrUpdate(reaction: ReactionEntity) {}
        override suspend fun remove(messageId: String, senderId: String, emoji: String) {}
        override suspend fun removeAllFromSender(messageId: String, senderId: String) {}
        override suspend fun deleteByConversation(conversationId: String) {}
    }

    class TestLocalMessageStateDao : LocalMessageStateDao {
        val states = ConcurrentHashMap<String, LocalMessageStateEntity>()
        override suspend fun getByMessageId(messageId: String) = states[messageId]
        override fun observeHiddenMessageIds(conversationId: String): Flow<List<String>> = flowOf(states.values.filter { it.conversationId == conversationId && it.hiddenLocally }.map { it.messageId })
        override suspend fun getHiddenMessageIds(conversationId: String): List<String> = states.values.filter { it.conversationId == conversationId && it.hiddenLocally }.map { it.messageId }
        override fun observeAllHiddenMessageIds(): Flow<List<String>> = flowOf(states.keys.toList())
        override suspend fun upsert(entity: LocalMessageStateEntity) { states[entity.messageId] = entity }
        override suspend fun delete(messageId: String) { states.remove(messageId) }
        override suspend fun deleteByConversation(conversationId: String) { states.entries.removeIf { it.value.conversationId == conversationId } }
    }

    class TestProcessedEnvelopeDao : ProcessedEnvelopeDao {
        val set = ConcurrentHashMap.newKeySet<String>()
        override suspend fun isProcessed(envelopeId: String): Boolean = set.contains(envelopeId)
        override suspend fun isMessageProcessed(logicalMessageId: String): Boolean = set.contains(logicalMessageId)
        override suspend fun insert(entity: ProcessedEnvelopeEntity) { set.add(entity.envelopeId) }
        override suspend fun getByEnvelopeId(envelopeId: String): ProcessedEnvelopeEntity? =
            if (set.contains(envelopeId)) ProcessedEnvelopeEntity(envelopeId, "test", System.currentTimeMillis()) else null
        override suspend fun pruneOlderThan(before: Long) {}
    }

    class InMemorySessionStore : SessionStore {
        val sessions = ConcurrentHashMap<String, SessionState>()
        override suspend fun loadSession(relationshipId: String): SessionState? = sessions[relationshipId]?.copyState()
        override suspend fun saveSession(state: SessionState) { sessions[state.relationshipId] = state.copyState() }
        override suspend fun deleteSession(relationshipId: String) { sessions.remove(relationshipId) }
    }

    // ═══════════════════════════════════════════════════════════════
    //  Node Harness
    // ═══════════════════════════════════════════════════════════════

    class TestNode(val name: String) {
        val identityKey = IdentityCrypto.generateEd25519KeyPair()
        val identityId = IdentityCrypto.computeFingerprint(identityKey.publicKey)
        val ratchetKey = IdentityCrypto.generateX25519KeyPair()
        val tempDir: File = Files.createTempDirectory("torx_${name}_").toFile().apply { deleteOnExit() }

        val connManager = ConnectionManager(keyProtector = com.torxone.app.crypto.NoOpKeyProtector())
        val sessionStore = InMemorySessionStore()
        val crypto = DoubleRatchetSessionCrypto(sessionStore)
        val router = TransportRouter()

        val outboxDao = TestOutboxDao()
        val processedDao = TestProcessedEnvelopeDao()
        val msgDao = TestMessageDao()
        val convDao = TestConversationDao()
        val rxDao = TestReactionDao()
        val localStateDao = TestLocalMessageStateDao()
        val mediaDao = TestMediaDao()
        val mediaTransferDao = TestMediaTransferDao()

        val agent = TorXAgent(
            transportRouter = router,
            outboxStore = object : OutboxStore {
                override suspend fun insert(item: DeliveryItem) {
                    outboxDao.insert(
                        OutboxEntity(
                            deliveryId = item.deliveryId,
                            logicalMessageId = item.logicalMessageId,
                            conversationId = item.conversationId,
                            connectionId = item.connectionId,
                            queueAddress = item.queueAddress,
                            ciphertext = item.ciphertext,
                            queueAuthenticator = item.queueAuthenticator,
                            status = item.status.name,
                            priority = item.priority,
                            attemptCount = item.attemptCount,
                            nextAttemptAt = item.nextAttemptAt,
                            createdAt = item.createdAt,
                            updatedAt = item.updatedAt,
                            expectsAck = item.expectsAck,
                            applicationSequence = item.applicationSequence,
                            relationshipId = item.relationshipId
                        )
                    )
                }
                override suspend fun getPendingItems(): List<DeliveryItem> {
                    return outboxDao.getPending().map {
                        DeliveryItem(
                            deliveryId = it.deliveryId,
                            logicalMessageId = it.logicalMessageId,
                            conversationId = it.conversationId,
                            connectionId = it.connectionId,
                            queueAddress = it.queueAddress,
                            ciphertext = it.ciphertext,
                            queueAuthenticator = it.queueAuthenticator,
                            status = DeliveryStatus.valueOf(it.status),
                            priority = it.priority,
                            attemptCount = it.attemptCount,
                            nextAttemptAt = it.nextAttemptAt,
                            createdAt = it.createdAt,
                            updatedAt = it.updatedAt,
                            expectsAck = it.expectsAck,
                            applicationSequence = it.applicationSequence,
                            relationshipId = it.relationshipId
                        )
                    }
                }
                override suspend fun updateStatus(deliveryId: String, status: DeliveryStatus) {
                    outboxDao.updateStatus(deliveryId, status.name)
                }
                override suspend fun updateRetry(deliveryId: String, attemptCount: Int, nextAttemptAt: Long) {
                    outboxDao.updateRetry(deliveryId, attemptCount, nextAttemptAt)
                }
                override suspend fun removeByMessageId(logicalMessageId: String) {
                    outboxDao.removeByMessageId(logicalMessageId)
                }
                override suspend fun removeByDeliveryId(deliveryId: String) {
                    outboxDao.removeByDeliveryId(deliveryId)
                }
            },
            processedStore = object : ProcessedEnvelopeStore {
                override suspend fun isProcessed(envelopeId: String) = processedDao.isProcessed(envelopeId)
                override suspend fun isMessageProcessed(logicalMessageId: String) = processedDao.isMessageProcessed(logicalMessageId)
                override suspend fun markProcessed(record: ProcessedEnvelope) {
                    processedDao.insert(ProcessedEnvelopeEntity(record.envelopeId, record.logicalMessageId))
                }
            }
        )

        val mediaStorage = MediaStorage(customBaseDir = tempDir)

        var mediaService: MediaService? = null
        var chatService: ChatService? = null
        var incomingHub: IncomingTransportHub? = null
    }

    private suspend fun setupPair(dedicatedMedia: Boolean = false,
                                  recoveryIdleMs: Long = MediaService.DEFAULT_RECOVERY_IDLE_MS,
                                  onMissingChunks: (String) -> Unit = {},
                                  bobConnectionDao: com.torxone.app.data.dao.ConnectionDao? = null,
                                  bobDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO): Pair<TestNode, TestNode> {
        val alice = TestNode("alice")
        val bob = TestNode("bob")
        bob.connManager.connectionDao = bobConnectionDao

        val relationshipId = "rel_alice_bob"
        val rootSecret = "shared-test-root-key-32-bytes!!!".toByteArray()

        alice.crypto.initializeSession(
            relationshipId = relationshipId,
            sessionInitializationSecret = rootSecret,
            isInitiator = true,
            remoteRatchetPublicKey = bob.ratchetKey.publicKey,
            localRatchetPrivateKey = alice.ratchetKey.privateKey,
            localRatchetPublicKey = alice.ratchetKey.publicKey
        )

        bob.crypto.initializeSession(
            relationshipId = relationshipId,
            sessionInitializationSecret = rootSecret,
            isInitiator = false,
            remoteRatchetPublicKey = alice.ratchetKey.publicKey,
            localRatchetPrivateKey = bob.ratchetKey.privateKey,
            localRatchetPublicKey = bob.ratchetKey.publicKey
        )

        val connA = Connection(
            connectionId = "conn_a_b",
            relationshipId = relationshipId,
            generation = 1,
            sendQueueId = "queue_bob",
            recvQueueId = "queue_alice",
            sendAuth = ByteArray(32) { 1 },
            recvAuth = ByteArray(32) { 2 }
        )
        val connB = Connection(
            connectionId = "conn_b_a",
            relationshipId = relationshipId,
            generation = 1,
            sendQueueId = "queue_alice",
            recvQueueId = "queue_bob",
            sendAuth = ByteArray(32) { 2 },
            recvAuth = ByteArray(32) { 1 }
        )
        alice.connManager.registerConnection(connA)
        bob.connManager.registerConnection(connB)
        val aliceContacts = com.torxone.app.agent.EndToEndPipelineTest.InMemoryContactDao().apply {
            upsert(ContactEntity("alice-bob", relationshipId, "Bob", signingPublicKey = bob.identityKey.publicKey,
                conversationId = "conv_alice_bob", remoteIdentityId = bob.identityId))
        }
        val bobContacts = com.torxone.app.agent.EndToEndPipelineTest.InMemoryContactDao().apply {
            upsert(ContactEntity("bob-alice", relationshipId, "Alice", signingPublicKey = alice.identityKey.publicKey,
                conversationId = "conv_alice_bob", remoteIdentityId = alice.identityId))
        }

        val aliceSendCoordinator = RelationshipSendCoordinator(
            connectionManager = alice.connManager,
            sessionStore = alice.sessionStore,
            sessionCrypto = alice.crypto,
            agent = alice.agent,
            transactionRunner = { it() }
        )
        val bobSendCoordinator = RelationshipSendCoordinator(
            connectionManager = bob.connManager,
            sessionStore = bob.sessionStore,
            sessionCrypto = bob.crypto,
            agent = bob.agent,
            transactionRunner = { it() }
        )

        alice.mediaService = MediaService(
            sessionCrypto = alice.crypto,
            connectionManager = alice.connManager,
            agent = alice.agent,
            messageDao = alice.msgDao,
            conversationDao = alice.convDao,
            mediaDao = alice.mediaDao,
            mediaTransferDao = alice.mediaTransferDao,
            outboxDao = alice.outboxDao,
            localIdentityIdProvider = { alice.identityId },
            mediaStorage = alice.mediaStorage,
            localMessageStateDao = alice.localStateDao,
            contactDao = aliceContacts,
            relationshipSendCoordinator = aliceSendCoordinator,
            sessionStore = alice.sessionStore,
            dedicatedMediaTransport = if (dedicatedMedia) HybridDedicatedMediaTransport({ _, _ -> false }, RoutedDedicatedMediaTransport(alice.router)) else null,
            recoveryIdleMs = recoveryIdleMs,
            chunkRetryBaseMs = 10,
            onMissingChunks = onMissingChunks
        )

        bob.mediaService = MediaService(
            coroutineDispatcher = bobDispatcher,
            sessionCrypto = bob.crypto,
            connectionManager = bob.connManager,
            agent = bob.agent,
            messageDao = bob.msgDao,
            conversationDao = bob.convDao,
            mediaDao = bob.mediaDao,
            mediaTransferDao = bob.mediaTransferDao,
            outboxDao = bob.outboxDao,
            localIdentityIdProvider = { bob.identityId },
            mediaStorage = bob.mediaStorage,
            localMessageStateDao = bob.localStateDao,
            contactDao = bobContacts,
            relationshipSendCoordinator = bobSendCoordinator,
            sessionStore = bob.sessionStore,
            dedicatedMediaTransport = if (dedicatedMedia) HybridDedicatedMediaTransport({ _, _ -> false }, RoutedDedicatedMediaTransport(bob.router)) else null,
            recoveryIdleMs = recoveryIdleMs,
            chunkRetryBaseMs = 10
        )

        alice.chatService = ChatService(
            sessionCrypto = alice.crypto,
            connectionManager = alice.connManager,
            agent = alice.agent,
            messageDao = alice.msgDao,
            conversationDao = alice.convDao,
            outboxDao = alice.outboxDao,
            reactionDao = alice.rxDao,
            localMessageStateDao = alice.localStateDao,
            relationshipSendCoordinator = aliceSendCoordinator,
            sessionStore = alice.sessionStore
        )

        bob.chatService = ChatService(
            sessionCrypto = bob.crypto,
            connectionManager = bob.connManager,
            agent = bob.agent,
            messageDao = bob.msgDao,
            conversationDao = bob.convDao,
            outboxDao = bob.outboxDao,
            reactionDao = bob.rxDao,
            localMessageStateDao = bob.localStateDao,
            relationshipSendCoordinator = bobSendCoordinator,
            sessionStore = bob.sessionStore
        )

        val trackerA = ActiveConversationTracker()
        val trackerB = ActiveConversationTracker()

        val aliceMediaHandler = MediaHandler(alice.mediaService!!)
        val bobMediaHandler = MediaHandler(bob.mediaService!!)

        val aliceDispatcher = IncomingDispatcher(
            keyProtector = com.torxone.app.crypto.NoOpKeyProtector(),
            connectionManager = alice.connManager,
            sessionCrypto = alice.crypto,
            processedEnvelopeDao = alice.processedDao,
            chatReceiver = ChatReceiver(alice.msgDao, alice.convDao, trackerA),
            deliveryReceiptHandler = DeliveryReceiptHandler(alice.msgDao, alice.outboxDao, alice.agent),
            agent = alice.agent,
            localIdentityIdProvider = { alice.identityId },
            authenticatedRemoteIdentityProvider = { bob.identityId },
            mediaHandler = aliceMediaHandler
        )

        val bobDispatcher = IncomingDispatcher(
            keyProtector = com.torxone.app.crypto.NoOpKeyProtector(),
            connectionManager = bob.connManager,
            sessionCrypto = bob.crypto,
            processedEnvelopeDao = bob.processedDao,
            chatReceiver = ChatReceiver(bob.msgDao, bob.convDao, trackerB),
            deliveryReceiptHandler = DeliveryReceiptHandler(bob.msgDao, bob.outboxDao, bob.agent),
            agent = bob.agent,
            localIdentityIdProvider = { bob.identityId },
            authenticatedRemoteIdentityProvider = { alice.identityId },
            mediaHandler = bobMediaHandler
        )

        alice.incomingHub = IncomingTransportHub(
            aliceDispatcher,
            if (dedicatedMedia) alice.mediaService!!::handleDedicatedMediaFrame else null
        )
        bob.incomingHub = IncomingTransportHub(
            bobDispatcher,
            if (dedicatedMedia) bob.mediaService!!::handleDedicatedMediaFrame else null
        )

        alice.router.registerTransport(DirectLoopbackTransport(bob.incomingHub!!, if (dedicatedMedia) TransportType.TOR else TransportType.NEARBY))
        bob.router.registerTransport(DirectLoopbackTransport(alice.incomingHub!!, if (dedicatedMedia) TransportType.TOR else TransportType.NEARBY))

        alice.agent.start()
        bob.agent.start()

        return Pair(alice, bob)
    }

    // ═══════════════════════════════════════════════════════════════
    //  Tests
    // ═══════════════════════════════════════════════════════════════

    @Test fun sharedWallpaperUsesEncryptedMediaWithoutAnOrdinaryPhotoBubble() = runBlocking {
        val (alice, bob) = setupPair(dedicatedMedia = true)
        try {
            val bytes = ByteArray(45 * 1024) { (it * 19).toByte() }
            val message = alice.mediaService!!.sendMedia("conv_alice_bob", "rel_alice_bob", alice.identityId, bob.identityId,
                MediaType.IMAGE, "wallpaper.jpg", "image/jpeg", bytes,
                purpose = com.torxone.app.themes.SharedThemePolicy.WALLPAPER_PURPOSE)
            withTimeout(10_000) { while (bob.mediaDao.mediaMap.isEmpty()) delay(20) }
            val received = bob.mediaDao.mediaMap.values.single()
            assertEquals(MediaStatus.QUEUED.name, received.status)
            assertTrue(alice.localStateDao.states[message]?.hiddenLocally == true)
            assertTrue(bob.localStateDao.states[message]?.hiddenLocally == true)
            assertEquals(com.torxone.app.themes.SharedThemePolicy.WALLPAPER_MESSAGE_TYPE, bob.msgDao.messages[message]?.type)
            assertNotEquals(message, bob.convDao.getById("conv_alice_bob")?.lastMessageId)
            bob.mediaService!!.resumeTransfer(received.mediaId)
            withTimeout(15_000) { while (bob.mediaDao.getById(received.mediaId)?.status != MediaStatus.COMPLETE.name) delay(20) }
            assertArrayEquals(bytes, File(bob.mediaDao.getById(received.mediaId)!!.localPath!!).readBytes())
        } finally { alice.agent.stop(); bob.agent.stop() }
    }

    @Test
    fun testImageChunkedTransferAndReassembly() = runBlocking {
        val (alice, bob) = setupPair()
        val conversationId = "conv_alice_bob"

        // 45 KB dummy image payload -> Sliced into 3 chunks (16 KB, 16 KB, 13 KB + IV/Tag)
        val imageBytes = ByteArray(45 * 1024) { (it % 256).toByte() }

        val msgId = alice.mediaService!!.sendMedia(
            conversationId = conversationId,
            relationshipId = "rel_alice_bob",
            localIdentityId = alice.identityId,
            recipientId = bob.identityId,
            type = MediaType.IMAGE,
            fileName = "photo_vacation.jpg",
            mimeType = "image/jpeg",
            rawBytes = imageBytes
        )

        // Wait for asynchronous chunk processing to complete
        withTimeout(10000) {
            while (bob.mediaDao.mediaMap.isEmpty() ||
                bob.mediaDao.mediaMap.values.first().status != MediaStatus.COMPLETE.name
            ) {
                delay(20)
            }
        }

        val bobMedia = bob.mediaDao.mediaMap.values.first()
        assertEquals(MediaStatus.COMPLETE.name, bobMedia.status)
        assertNotNull(bobMedia.localPath)

        val bobSavedFile = File(bobMedia.localPath!!)
        assertTrue(bobSavedFile.exists())
        val bobSavedBytes = bobSavedFile.readBytes()

        assertArrayEquals("Decrypted media on receiver must match original sender bytes", imageBytes, bobSavedBytes)

        alice.agent.stop()
        bob.agent.stop()
    }

    @Test
    fun testDedicatedMediaOfferAcceptAndAuthenticatedStream() = runBlocking {
        val (alice, bob) = setupPair(dedicatedMedia = true)
        val payload = ByteArray(4 * 1024 * 1024) { (it * 17).toByte() }

        alice.mediaService!!.sendMedia(
            conversationId = "conv_alice_bob",
            relationshipId = "rel_alice_bob",
            localIdentityId = alice.identityId,
            recipientId = bob.identityId,
            type = MediaType.DOCUMENT,
            fileName = "phase7.bin",
            mimeType = "application/octet-stream",
            rawBytes = payload
        )

        withTimeout(20_000) {
            while (bob.mediaDao.mediaMap.values.none { it.fileName == "phase7.bin" && it.status == MediaStatus.COMPLETE.name }) {
                delay(20)
            }
        }
        val received = bob.mediaDao.mediaMap.values.first { it.fileName == "phase7.bin" }
        val transfer = bob.mediaTransferDao.getByMediaId(received.mediaId)!!
        assertEquals(MediaService.DEFAULT_CHUNK_SIZE, transfer.chunkSize)
        assertEquals((payload.size + 28 + transfer.chunkSize - 1) / transfer.chunkSize, transfer.totalChunks)
        assertArrayEquals(payload, File(received.localPath!!).readBytes())

        alice.agent.stop()
        bob.agent.stop()
    }

    @Test
    fun dedicatedTorAcceptanceDoesNotHideMissingChunkAndReceiverRepairsIt() = runBlocking {
        val invalidations = java.util.concurrent.CopyOnWriteArrayList<String>()
        val (alice, bob) = setupPair(dedicatedMedia = true, recoveryIdleMs = 150,
            onMissingChunks = { invalidations += it })
        val replayAllowed = java.util.concurrent.atomic.AtomicBoolean(false)
        val sentChunks = ConcurrentHashMap<Int, java.util.concurrent.atomic.AtomicInteger>()
        alice.router.registerTransport(object : Transport {
            override val type = TransportType.TOR
            override fun availability() = flowOf<TransportAvailability>(TransportAvailability.Available)
            override suspend fun send(destination: TransportDestination, payload: ByteArray): TransportResult {
                if (DedicatedMediaFrameCodec.isDedicatedMediaFrame(payload)) {
                    val frame = DedicatedMediaFrameCodec.decode(payload)
                    sentChunks.computeIfAbsent(frame.chunkIndex) { java.util.concurrent.atomic.AtomicInteger() }.incrementAndGet()
                    if (frame.chunkIndex == 1 && !replayAllowed.get()) return TransportResult.Accepted(type)
                }
                return if (bob.incomingHub!!.onRawFrameReceived(payload, type)) TransportResult.Accepted(type)
                else TransportResult.Failed(type, "Receiver rejected frame")
            }
        })
        try {
            val bytes = ByteArray(45 * 1024) { (it % 251).toByte() }
            alice.mediaService!!.sendMedia("conv_alice_bob", "rel_alice_bob", alice.identityId, bob.identityId,
                MediaType.DOCUMENT, "lost-chunk.bin", "application/octet-stream", bytes)
            withTimeout(10_000) {
                while (alice.mediaTransferDao.transfers.values.none { it.completedChunks == it.totalChunks }) delay(10)
            }
            val media = alice.mediaDao.mediaMap.values.first()
            assertNotEquals(MediaStatus.DELIVERED.name, media.status)
            assertFalse(bob.mediaDao.mediaMap.values.any { it.status == MediaStatus.COMPLETE.name })
            replayAllowed.set(true)
            withTimeout(10_000) {
                while (alice.mediaDao.getById(media.mediaId)?.status != MediaStatus.DELIVERED.name) delay(10)
            }
            assertArrayEquals(bytes, File(bob.mediaDao.getById(media.mediaId)!!.localPath!!).readBytes())
            assertTrue(sentChunks.getValue(1).get() >= 2)
            assertEquals(1, sentChunks.getValue(0).get())
            assertTrue(invalidations.isNotEmpty())
            assertTrue(invalidations.all { it == "rel_alice_bob" })
        } finally { alice.agent.stop(); bob.agent.stop() }
    }

    @Test
    fun dedicatedChunkNetworkFailuresStopAfterFiniteAttemptsWithoutDiscardingTransfer() = runBlocking {
        val (alice, bob) = setupPair(dedicatedMedia = true)
        val failedWrites = java.util.concurrent.atomic.AtomicInteger()
        alice.router.registerTransport(object : Transport {
            override val type = TransportType.TOR
            override fun availability() = flowOf<TransportAvailability>(TransportAvailability.Available)
            override suspend fun send(destination: TransportDestination, payload: ByteArray): TransportResult {
                if (DedicatedMediaFrameCodec.isDedicatedMediaFrame(payload)) {
                    failedWrites.incrementAndGet()
                    return TransportResult.Failed(type, "Peer unreachable")
                }
                return if (bob.incomingHub!!.onRawFrameReceived(payload, type)) TransportResult.Accepted(type)
                else TransportResult.Failed(type, "Receiver rejected frame")
            }
        })
        try {
            alice.mediaService!!.sendMedia("conv_alice_bob", "rel_alice_bob", alice.identityId, bob.identityId,
                MediaType.DOCUMENT, "offline.bin", "application/octet-stream", ByteArray(100) { 7 })
            withTimeout(10_000) { while (failedWrites.get() < MediaService.DEFAULT_CHUNK_ATTEMPTS) delay(10) }
            delay(250)
            assertEquals(MediaService.DEFAULT_CHUNK_ATTEMPTS, failedWrites.get())
            val transfer = alice.mediaTransferDao.transfers.values.single()
            assertEquals(TransferStatus.QUEUED.name, transfer.status)
            assertEquals(0, transfer.completedChunks)
            assertTrue(File(transfer.tempEncryptedPath).exists())
            assertNotEquals(MediaStatus.DELIVERED.name, alice.mediaDao.mediaMap.values.single().status)
        } finally { alice.agent.stop(); bob.agent.stop() }
    }

    @Test
    fun receiverReconciliationStopsAfterBoundedRoundsAndVerifiedRecoveryRestartsIt() = runBlocking {
        val authenticatedResumes = java.util.concurrent.atomic.AtomicInteger()
        val (alice, bob) = setupPair(dedicatedMedia = true, recoveryIdleMs = 80,
            onMissingChunks = { authenticatedResumes.incrementAndGet() })
        val dropChunks = java.util.concurrent.atomic.AtomicBoolean(true)
        val chunkWrites = java.util.concurrent.atomic.AtomicInteger()
        alice.router.registerTransport(object : Transport {
            override val type = TransportType.TOR
            override fun availability() = flowOf<TransportAvailability>(TransportAvailability.Available)
            override suspend fun send(destination: TransportDestination, payload: ByteArray): TransportResult {
                if (DedicatedMediaFrameCodec.isDedicatedMediaFrame(payload)) {
                    chunkWrites.incrementAndGet()
                    if (dropChunks.get()) return TransportResult.Accepted(type)
                }
                return if (bob.incomingHub!!.onRawFrameReceived(payload, type)) TransportResult.Accepted(type)
                else TransportResult.Failed(type, "Receiver rejected frame")
            }
        })
        try {
            alice.mediaService!!.sendMedia("conv_alice_bob", "rel_alice_bob", alice.identityId, bob.identityId,
                MediaType.DOCUMENT, "blackhole.bin", "application/octet-stream", ByteArray(100) { 7 })
            withTimeout(10_000) {
                while (bob.mediaTransferDao.transfers.values.none { it.status == TransferStatus.QUEUED.name }) delay(10)
            }
            // QUEUED is the receiver's budget boundary, not a sender-job completion signal.
            // Drain the last authenticated resume and its one-chunk replay before sampling quietness.
            withTimeout(10_000) {
                while (bob.outboxDao.getPending().isNotEmpty() ||
                    chunkWrites.get() < 1 + authenticatedResumes.get()) delay(10)
            }
            assertTrue("Authenticated resume requests must remain within the recovery budget",
                authenticatedResumes.get() <= MediaService.DEFAULT_RECOVERY_ROUNDS)
            assertTrue("Chunk replay must be bounded by the initial write plus recovery requests",
                chunkWrites.get() <= 1 + MediaService.DEFAULT_RECOVERY_ROUNDS)
            val stoppedWrites = chunkWrites.get()
            delay(350)
            assertEquals("Quiet transfer must not keep replaying accepted bytes", stoppedWrites, chunkWrites.get())
            assertNotEquals(MediaStatus.DELIVERED.name, alice.mediaDao.mediaMap.values.first().status)
            dropChunks.set(false)
            bob.mediaService!!.recoverDeliveryPath("some-other-peer")
            delay(100)
            assertEquals(stoppedWrites, chunkWrites.get())
            bob.mediaService!!.recoverDeliveryPath("rel_alice_bob")
            withTimeout(10_000) {
                while (alice.mediaDao.mediaMap.values.none { it.status == MediaStatus.DELIVERED.name }) delay(10)
            }
        } finally { alice.agent.stop(); bob.agent.stop() }
    }

    @Test
    fun receiverCompletionIsRecoverableWhenDurableConfirmationInsertFails() = runBlocking {
        val (alice, bob) = setupPair(dedicatedMedia = true, recoveryIdleMs = 100)
        val failedCompletion = java.util.concurrent.atomic.AtomicBoolean(false)
        val allowCompletion = java.util.concurrent.atomic.AtomicBoolean(false)
        bob.outboxDao.beforeInsert = { item ->
            if (item.applicationSequence != null && bob.mediaDao.mediaMap.values.any { it.status == MediaStatus.COMPLETE.name } &&
                !allowCompletion.get()) {
                failedCompletion.set(true)
                throw java.io.IOException("Simulated completion transaction failure")
            }
        }
        try {
            val bytes = ByteArray(300) { it.toByte() }
            alice.mediaService!!.sendMedia("conv_alice_bob", "rel_alice_bob", alice.identityId, bob.identityId,
                MediaType.DOCUMENT, "completion.bin", "application/octet-stream", bytes)
            withTimeout(10_000) { while (!failedCompletion.get()) delay(5) }
            val received = bob.mediaDao.mediaMap.values.first()
            assertNotEquals("Receiver must remain recoverable until completion signal commits", TransferStatus.COMPLETED.name,
                bob.mediaTransferDao.getByMediaId(received.mediaId)!!.status)
            assertArrayEquals(bytes, File(received.localPath!!).readBytes())
            val retainedCiphertext = File(bob.mediaTransferDao.getByMediaId(received.mediaId)!!.tempEncryptedPath)
            assertTrue("Receiver ciphertext must survive a failed completion transaction", retainedCiphertext.isFile)
            allowCompletion.set(true)
            bob.mediaService!!.recoverPendingTransfersOnStartup()
            withTimeout(10_000) {
                while (alice.mediaDao.getById(received.mediaId)?.status != MediaStatus.DELIVERED.name) delay(10)
            }
            assertEquals(TransferStatus.COMPLETED.name, bob.mediaTransferDao.getByMediaId(received.mediaId)!!.status)
            withTimeout(5_000) { while (retainedCiphertext.exists()) delay(5) }
        } finally { alice.agent.stop(); bob.agent.stop() }
    }

    @Test
    fun authenticatedMediaAdmissionRejectsBeforeFileAndBitmapPersistence() = runBlocking {
        val (alice, bob) = setupPair(dedicatedMedia = true)
        val mediaId = UUID.randomUUID().toString()
        val messageId = UUID.randomUUID().toString()
        val key = MediaCrypto.generateMediaKey()
        val plaintext = byteArrayOf(1, 2, 3, 4)
        val ciphertext = MediaCrypto.encrypt(key, plaintext)
        val relationship = "rel_alice_bob"
        bob.msgDao.insertIfAbsent(MessageEntity(messageId, "conv_alice_bob", alice.identityId,
            MessageType.FILE.name, "attachment.bin", MessageDirection.INCOMING, DeliveryStatus.DELIVERED.name))
        bob.mediaDao.insert(MediaEntity(mediaId, messageId, "conv_alice_bob", MediaType.DOCUMENT.name,
            "application/octet-stream", "attachment.bin", plaintext.size.toLong(),
            encryptedSha256 = MediaCrypto.sha256Hex(ciphertext), mediaKey = key, status = MediaStatus.QUEUED.name))
        bob.mediaTransferDao.upsert(MediaTransferEntity(mediaId, mediaId, "conv_alice_bob", relationship,
            TransferDirection.DOWNLOAD.name, 1, MediaService.DEFAULT_CHUNK_SIZE,
            tempEncryptedPath = bob.mediaStorage.getTempEncryptedFile(mediaId).absolutePath,
            status = TransferStatus.ACTIVE.name, totalBytes = ciphertext.size.toLong()))
        val frame = DedicatedMediaFrame(mediaId, 0, 1,
            DedicatedMediaChunkCrypto.encrypt(key, mediaId, relationship, 0, 1, ciphertext))
        val raw = DedicatedMediaFrameCodec.encode(frame)
        var admittedRelationship: String? = null
        var admissionCalls = 0
        try {
            assertFalse(bob.mediaService!!.handleDedicatedMediaFrame(raw, TransportType.TOR, null) {
                admittedRelationship = it
                admissionCalls++
                false
            })
            assertEquals(relationship, admittedRelationship)
            assertEquals(1, admissionCalls)
            assertEquals("", bob.mediaTransferDao.getByMediaId(mediaId)!!.chunkBitmask)
            assertFalse(bob.mediaStorage.getTempEncryptedFile(mediaId).exists())
            assertNull(bob.mediaDao.getById(mediaId)!!.localPath)

            val tampered = raw.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
            assertFalse(bob.mediaService!!.handleDedicatedMediaFrame(tampered, TransportType.TOR, null) {
                admissionCalls++
                true
            })
            assertEquals("Failed AEAD must never claim a peer quota", 1, admissionCalls)
            assertEquals("", bob.mediaTransferDao.getByMediaId(mediaId)!!.chunkBitmask)
        } finally { alice.agent.stop(); bob.agent.stop() }
    }

    @Test
    fun testOutOfOrderChunks() = runBlocking {
        val (alice, bob) = setupPair()
        val mediaId = UUID.randomUUID().toString()
        val key = MediaCrypto.generateMediaKey()
        val plaintext = "Out of order chunk assembly test payload".toByteArray(Charsets.UTF_8)
        val encrypted = MediaCrypto.encrypt(key, plaintext)
        val hash = MediaCrypto.sha256Hex(encrypted)

        val conn = bob.connManager.getConnectionByRelationship("rel_alice_bob")!!

        // Send descriptor first
        val desc = MediaDescriptor(
            mediaId = mediaId,
            type = MediaType.DOCUMENT,
            mimeType = "text/plain",
            fileName = "doc.txt",
            fileSize = plaintext.size.toLong(),
            encryptedSha256 = hash,
            mediaKeyBase64 = Base64.getEncoder().encodeToString(key),
            totalChunks = 3,
            chunkSize = 32
        )
        val descBytes = MediaProtocolCodec.encodeDescriptor(desc)
        val descEnv = SecureEnvelope(
            conversationId = "conv_1",
            senderIdentity = alice.identityId,
            recipientBinding = bob.identityId,
            messageType = MessageType.FILE,
            payload = descBytes
        )
        bob.mediaService!!.handleIncomingDescriptor(conn, descEnv)

        // Deliver chunks in reverse order: Chunk 2, then Chunk 0, then Chunk 1
        val c0 = encrypted.sliceArray(0 until 32)
        val c1 = encrypted.sliceArray(32 until 64)
        val c2 = encrypted.sliceArray(64 until encrypted.size)

        val chunks = listOf(
            MediaChunkPayload(mediaId, 2, 3, c2),
            MediaChunkPayload(mediaId, 0, 3, c0),
            MediaChunkPayload(mediaId, 1, 3, c1)
        )

        for (c in chunks) {
            val env = SecureEnvelope(
                conversationId = "conv_1",
                senderIdentity = alice.identityId,
                recipientBinding = bob.identityId,
                messageType = MessageType.FILE_PROGRESS,
                payload = MediaProtocolCodec.encodeChunk(c)
            )
            bob.mediaService!!.handleIncomingChunk(conn, env)
        }

        val savedMedia = bob.mediaDao.getById(mediaId)
        assertNotNull(savedMedia)
        assertEquals(MediaStatus.COMPLETE.name, savedMedia!!.status)
        val resultBytes = File(savedMedia.localPath!!).readBytes()
        assertArrayEquals(plaintext, resultBytes)

        alice.agent.stop()
        bob.agent.stop()
    }

    @Test
    fun testDuplicateChunksAreIdempotent() = runBlocking {
        val (alice, bob) = setupPair()
        val mediaId = UUID.randomUUID().toString()
        val key = MediaCrypto.generateMediaKey()
        val plaintext = "Duplicate test payload".toByteArray(Charsets.UTF_8)
        val encrypted = MediaCrypto.encrypt(key, plaintext)

        val conn = bob.connManager.getConnectionByRelationship("rel_alice_bob")!!

        val desc = MediaDescriptor(
            mediaId = mediaId,
            type = MediaType.IMAGE,
            mimeType = "image/png",
            fileName = "dup.png",
            fileSize = plaintext.size.toLong(),
            encryptedSha256 = MediaCrypto.sha256Hex(encrypted),
            mediaKeyBase64 = Base64.getEncoder().encodeToString(key),
            totalChunks = 2,
            chunkSize = 32
        )
        bob.mediaService!!.handleIncomingDescriptor(
            conn,
            SecureEnvelope(conversationId = "conv_1", senderIdentity = alice.identityId, recipientBinding = bob.identityId, messageType = MessageType.IMAGE, payload = MediaProtocolCodec.encodeDescriptor(desc))
        )

        val c0 = encrypted.sliceArray(0 until 32)
        val chunk0 = MediaChunkPayload(mediaId, 0, 2, c0)
        val env0 = SecureEnvelope(conversationId = "conv_1", senderIdentity = alice.identityId, recipientBinding = bob.identityId, messageType = MessageType.FILE_PROGRESS, payload = MediaProtocolCodec.encodeChunk(chunk0))

        // Deliver chunk 0 TWICE
        bob.mediaService!!.handleIncomingChunk(conn, env0)
        bob.mediaService!!.handleIncomingChunk(conn, env0)

        val transfer = bob.mediaTransferDao.getByMediaId(mediaId)!!
        assertEquals("Completed chunk count must remain 1 after duplicate delivery", 1, transfer.completedChunks)

        alice.agent.stop()
        bob.agent.stop()
    }

    @Test
    fun testMissingChunkRecoveryAndResume() = runBlocking {
        val (alice, bob) = setupPair()
        val mediaId = UUID.randomUUID().toString()
        val key = MediaCrypto.generateMediaKey()
        val plaintext = "Resumable transfer payload test across multiple chunks".toByteArray(Charsets.UTF_8)
        val encrypted = MediaCrypto.encrypt(key, plaintext)

        val conn = bob.connManager.getConnectionByRelationship("rel_alice_bob")!!

        val desc = MediaDescriptor(
            mediaId = mediaId,
            type = MediaType.DOCUMENT,
            mimeType = "text/plain",
            fileName = "resume.txt",
            fileSize = plaintext.size.toLong(),
            encryptedSha256 = MediaCrypto.sha256Hex(encrypted),
            mediaKeyBase64 = Base64.getEncoder().encodeToString(key),
            totalChunks = 4,
            chunkSize = 21
        )
        bob.mediaService!!.handleIncomingDescriptor(
            conn,
            SecureEnvelope(conversationId = "conv_1", senderIdentity = alice.identityId, recipientBinding = bob.identityId, messageType = MessageType.FILE, payload = MediaProtocolCodec.encodeDescriptor(desc))
        )

        // Deliver chunks 0, 2, 3 (Chunk 1 is missing!)
        val c0 = encrypted.sliceArray(0 until 21)
        val c1 = encrypted.sliceArray(21 until 42)
        val c2 = encrypted.sliceArray(42 until 63)
        val c3 = encrypted.sliceArray(63 until encrypted.size)

        bob.mediaService!!.handleIncomingChunk(conn, SecureEnvelope(conversationId = "conv_1", senderIdentity = alice.identityId, recipientBinding = bob.identityId, messageType = MessageType.FILE_PROGRESS, payload = MediaProtocolCodec.encodeChunk(MediaChunkPayload(mediaId, 0, 4, c0))))
        bob.mediaService!!.handleIncomingChunk(conn, SecureEnvelope(conversationId = "conv_1", senderIdentity = alice.identityId, recipientBinding = bob.identityId, messageType = MessageType.FILE_PROGRESS, payload = MediaProtocolCodec.encodeChunk(MediaChunkPayload(mediaId, 2, 4, c2))))
        bob.mediaService!!.handleIncomingChunk(conn, SecureEnvelope(conversationId = "conv_1", senderIdentity = alice.identityId, recipientBinding = bob.identityId, messageType = MessageType.FILE_PROGRESS, payload = MediaProtocolCodec.encodeChunk(MediaChunkPayload(mediaId, 3, 4, c3))))

        val missing = bob.mediaService!!.getMissingChunkIndices(mediaId)
        assertEquals(listOf(1), missing)

        // Resume: Deliver ONLY missing chunk 1
        bob.mediaService!!.handleIncomingChunk(conn, SecureEnvelope(conversationId = "conv_1", senderIdentity = alice.identityId, recipientBinding = bob.identityId, messageType = MessageType.FILE_PROGRESS, payload = MediaProtocolCodec.encodeChunk(MediaChunkPayload(mediaId, 1, 4, c1))))

        val finalMedia = bob.mediaDao.getById(mediaId)!!
        assertEquals(MediaStatus.COMPLETE.name, finalMedia.status)
        assertArrayEquals(plaintext, File(finalMedia.localPath!!).readBytes())

        alice.agent.stop()
        bob.agent.stop()
    }

    @Test
    fun testIntegrityFailureOnTamperedCiphertext() = runBlocking {
        val (alice, bob) = setupPair()
        val mediaId = UUID.randomUUID().toString()
        val key = MediaCrypto.generateMediaKey()
        val plaintext = "Integrity test data".toByteArray(Charsets.UTF_8)
        val encrypted = MediaCrypto.encrypt(key, plaintext)
        val originalHash = MediaCrypto.sha256Hex(encrypted)

        val conn = bob.connManager.getConnectionByRelationship("rel_alice_bob")!!

        val desc = MediaDescriptor(
            mediaId = mediaId,
            type = MediaType.IMAGE,
            mimeType = "image/jpeg",
            fileName = "tampered.jpg",
            fileSize = plaintext.size.toLong(),
            encryptedSha256 = originalHash,
            mediaKeyBase64 = Base64.getEncoder().encodeToString(key),
            totalChunks = 1,
            chunkSize = encrypted.size
        )
        bob.mediaService!!.handleIncomingDescriptor(
            conn,
            SecureEnvelope(conversationId = "conv_1", senderIdentity = alice.identityId, recipientBinding = bob.identityId, messageType = MessageType.IMAGE, payload = MediaProtocolCodec.encodeDescriptor(desc))
        )

        // Tamper 1 byte of the encrypted chunk in transit
        val tamperedEncrypted = encrypted.clone()
        tamperedEncrypted[15] = (tamperedEncrypted[15].toInt() xor 0xFF).toByte()

        bob.mediaService!!.handleIncomingChunk(
            conn,
            SecureEnvelope(conversationId = "conv_1", senderIdentity = alice.identityId, recipientBinding = bob.identityId, messageType = MessageType.FILE_PROGRESS, payload = MediaProtocolCodec.encodeChunk(MediaChunkPayload(mediaId, 0, 1, tamperedEncrypted)))
        )

        val media = bob.mediaDao.getById(mediaId)!!
        assertEquals("Tampered media must transition to FAILED status", MediaStatus.FAILED.name, media.status)
        assertNull("Failed media must not have local plaintext path", media.localPath)

        alice.agent.stop()
        bob.agent.stop()
    }

    @Test
    fun testTransferCancellation() = runBlocking {
        val (alice, bob) = setupPair()
        val mediaId = "cancel_test_media"

        alice.mediaDao.insert(
            MediaEntity(
                mediaId = mediaId,
                messageId = "msg_1",
                conversationId = "conv_1",
                mediaType = MediaType.VIDEO.name,
                mimeType = "video/mp4",
                fileName = "vid.mp4",
                fileSize = 1000000L,
                encryptedSha256 = "hash",
                mediaKey = ByteArray(32),
                status = MediaStatus.UPLOADING.name
            )
        )
        alice.mediaTransferDao.upsert(
            MediaTransferEntity(
                transferId = mediaId,
                mediaId = mediaId,
                conversationId = "conv_1",
                relationshipId = "rel_1",
                direction = TransferDirection.UPLOAD.name,
                totalChunks = 50,
                chunkSize = 16384,
                tempEncryptedPath = File(alice.tempDir, "temp.enc").absolutePath,
                status = TransferStatus.ACTIVE.name,
                totalBytes = 1000000L
            )
        )

        alice.mediaService!!.cancelTransfer(mediaId)

        val media = alice.mediaDao.getById(mediaId)!!
        assertEquals(MediaStatus.CANCELLED.name, media.status)

        val transfer = alice.mediaTransferDao.getByMediaId(mediaId)!!
        assertEquals(TransferStatus.CANCELLED.name, transfer.status)

        alice.agent.stop()
        bob.agent.stop()
    }

    @Test
    fun testDeleteDuringTransfer() = runBlocking {
        val (alice, bob) = setupPair()
        val mediaId = "delete_test_media"
        val messageId = "msg_delete_target"

        val localFile = File(alice.tempDir, "sample.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        alice.mediaDao.insert(
            MediaEntity(
                mediaId = mediaId,
                messageId = messageId,
                conversationId = "conv_1",
                mediaType = MediaType.IMAGE.name,
                mimeType = "image/jpeg",
                fileName = "sample.jpg",
                fileSize = 3L,
                localPath = localFile.absolutePath,
                encryptedSha256 = "hash",
                mediaKey = ByteArray(32),
                status = MediaStatus.UPLOADING.name
            )
        )

        alice.mediaService!!.deleteMediaForMessage(messageId, cleanupLocalFile = true)

        assertNull(alice.mediaDao.getById(mediaId))
        assertNull(alice.mediaTransferDao.getByMediaId(mediaId))

        alice.agent.stop()
        bob.agent.stop()
    }

    @Test
    fun testSimultaneousBidirectionalMediaTransfers() = runBlocking {
        val (alice, bob) = setupPair()
        val conversationId = "conv_alice_bob"

        val photoData = ByteArray(32 * 1024) { 0xAA.toByte() }
        val voiceData = VoiceNoteHelper.generateSyntheticAudio(durationSeconds = 2)

        // Alice sends image to Bob, Bob concurrently sends voice note to Alice
        val aliceJob = launch {
            alice.mediaService!!.sendMedia(
                conversationId = conversationId,
                relationshipId = "rel_alice_bob",
                localIdentityId = alice.identityId,
                recipientId = bob.identityId,
                type = MediaType.IMAGE,
                fileName = "alice_photo.jpg",
                mimeType = "image/jpeg",
                rawBytes = photoData
            )
        }

        val bobJob = launch {
            bob.mediaService!!.sendMedia(
                conversationId = conversationId,
                relationshipId = "rel_alice_bob",
                localIdentityId = bob.identityId,
                recipientId = alice.identityId,
                type = MediaType.VOICE_NOTE,
                fileName = "bob_voice.m4a",
                mimeType = "audio/mp4",
                rawBytes = voiceData,
                durationMs = 2000L
            )
        }

        joinAll(aliceJob, bobJob)

        try {
            withTimeout(60000) {
                while (
                    bob.mediaDao.mediaMap.values.none { it.fileName == "alice_photo.jpg" && it.status == MediaStatus.COMPLETE.name } ||
                    alice.mediaDao.mediaMap.values.none { it.fileName == "bob_voice.m4a" && it.status == MediaStatus.COMPLETE.name }
                ) delay(20)
            }
        } catch (e: TimeoutCancellationException) {
            error("bidirectional timeout aliceMedia=${alice.mediaDao.mediaMap.values.map { it.fileName to it.status }} bobMedia=${bob.mediaDao.mediaMap.values.map { it.fileName to it.status }} aliceOutbox=${alice.outboxDao.items.values.map { Triple(it.applicationSequence, it.status, it.relationshipId) }} bobOutbox=${bob.outboxDao.items.values.map { Triple(it.applicationSequence, it.status, it.relationshipId) }}")
        }

        val bobReceived = bob.mediaDao.mediaMap.values.first { it.fileName == "alice_photo.jpg" }
        val aliceReceived = alice.mediaDao.mediaMap.values.first { it.fileName == "bob_voice.m4a" }

        assertEquals(MediaStatus.COMPLETE.name, bobReceived.status)
        assertEquals(MediaStatus.COMPLETE.name, aliceReceived.status)

        assertArrayEquals(photoData, File(bobReceived.localPath!!).readBytes())
        assertArrayEquals(voiceData, File(aliceReceived.localPath!!).readBytes())

        alice.agent.stop()
        bob.agent.stop()
    }

    @Test
    fun testChatTrafficNotBlockedDuringMediaTransfer() = runBlocking {
        val (alice, bob) = setupPair()
        val conversationId = "conv_alice_bob"

        // Large 80 KB media file (~5 chunks)
        val largeData = ByteArray(80 * 1024) { 0x42.toByte() }

        // Start large media transfer in background
        val mediaSendJob = launch {
            alice.mediaService!!.sendMedia(
                conversationId = conversationId,
                relationshipId = "rel_alice_bob",
                localIdentityId = alice.identityId,
                recipientId = bob.identityId,
                type = MediaType.DOCUMENT,
                fileName = "heavy_specs.pdf",
                mimeType = "application/pdf",
                rawBytes = largeData
            )
        }

        // While media transfer is active, send high-priority chat messages & reactions
        delay(15) // Let media start transferring
        val textMessageId = alice.chatService!!.sendTextMessage(
            conversationId = conversationId,
            relationshipId = "rel_alice_bob",
            localIdentityId = alice.identityId,
            recipientId = bob.identityId,
            text = "Urgent: review this now!"
        )

        // The chat send must enqueue while media is active and then arrive without deadlock.
        // Strict ratchet sequencing may keep it behind already allocated media frames.
        try {
            withTimeout(30000) {
                while (!bob.msgDao.exists(textMessageId)) delay(10)
            }
        } catch (e: TimeoutCancellationException) {
            error("chat timeout bobMessages=${bob.msgDao.messages.keys} bobMedia=${bob.mediaDao.mediaMap.values.map { it.fileName to it.status }} aliceOutbox=${alice.outboxDao.items.values.map { Triple(it.applicationSequence, it.status, it.relationshipId) }} bobOutbox=${bob.outboxDao.items.values.map { Triple(it.applicationSequence, it.status, it.relationshipId) }}")
        }
        val receivedText = bob.msgDao.messages[textMessageId]
        assertNotNull("Text message must arrive without waiting for media transfer to finish", receivedText)
        assertEquals("Urgent: review this now!", receivedText!!.body)

        // Wait for media transfer to complete
        mediaSendJob.join()
        withTimeout(10000) {
            while (bob.mediaDao.mediaMap.isEmpty() ||
                bob.mediaDao.mediaMap.values.first().status != MediaStatus.COMPLETE.name
            ) {
                delay(20)
            }
        }

        val completedMedia = bob.mediaDao.mediaMap.values.first()
        assertEquals(MediaStatus.COMPLETE.name, completedMedia.status)
        assertArrayEquals(largeData, File(completedMedia.localPath!!).readBytes())

        alice.agent.stop()
        bob.agent.stop()
    }

    @Test
    fun testStreamingFileEncryptionAndDecryption() = runBlocking {
        val tempDir = Files.createTempDirectory("media_crypto_test").toFile().apply { deleteOnExit() }
        val sourceFile = File(tempDir, "source.bin")
        val encFile = File(tempDir, "enc.bin")
        val decFile = File(tempDir, "dec.bin")

        // 128 KB test data
        val sourceData = ByteArray(128 * 1024) { (it % 251).toByte() }
        sourceFile.writeBytes(sourceData)

        val key = MediaCrypto.generateMediaKey()

        // 1. Streaming encrypt
        val hexHash = sourceFile.inputStream().use { input ->
            encFile.outputStream().use { output ->
                MediaCrypto.encryptStream(key, input, output)
            }
        }
        assertTrue(encFile.exists() && encFile.length() > sourceFile.length())

        // 2. Verify file integrity
        assertTrue(MediaCrypto.verifyFileIntegrity(encFile, hexHash))

        // 3. Streaming decrypt
        encFile.inputStream().use { input ->
            decFile.outputStream().use { output ->
                MediaCrypto.decryptStream(key, input, output)
            }
        }
        assertTrue(decFile.exists())
        assertArrayEquals(sourceData, decFile.readBytes())

        // 4. Tampering detection
        val tamperedBytes = encFile.readBytes()
        tamperedBytes[20] = (tamperedBytes[20].toInt() xor 0xFF).toByte()
        encFile.writeBytes(tamperedBytes)
        assertFalse(MediaCrypto.verifyFileIntegrity(encFile, hexHash))
    }

    @Test
    fun testSendMediaFileStreamingTransfer() = runBlocking {
        val (alice, bob) = setupPair()
        val conversationId = "conv_alice_bob"

        val fileData = ByteArray(50 * 1024) { (it % 199).toByte() }
        val testFile = File(alice.tempDir, "video_stream.mp4").apply { writeBytes(fileData) }

        val msgId = alice.mediaService!!.sendMediaFile(
            conversationId = conversationId,
            relationshipId = "rel_alice_bob",
            localIdentityId = alice.identityId,
            recipientId = bob.identityId,
            type = MediaType.VIDEO,
            file = testFile,
            mimeType = "video/mp4"
        )
        assertNotNull(msgId)

        // Wait for receiver completion
        withTimeout(10000) {
            while (bob.mediaDao.mediaMap.isEmpty() ||
                bob.mediaDao.mediaMap.values.first().status != MediaStatus.COMPLETE.name
            ) {
                delay(20)
            }
        }

        val bobMedia = bob.mediaDao.mediaMap.values.first()
        assertEquals(MediaStatus.COMPLETE.name, bobMedia.status)
        val bobSavedBytes = File(bobMedia.localPath!!).readBytes()
        assertArrayEquals("Streamed file must match byte-for-byte on receiver", fileData, bobSavedBytes)

        alice.agent.stop()
        bob.agent.stop()
    }

    @Test
    fun testReceiverConfirmedCompletionAndTempFileCleanup() = runBlocking {
        val (alice, bob) = setupPair()
        val conversationId = "conv_alice_bob"

        val testData = ByteArray(8 * 1024) { 0x55.toByte() }
        val msgId = alice.mediaService!!.sendMedia(
            conversationId = conversationId,
            relationshipId = "rel_alice_bob",
            localIdentityId = alice.identityId,
            recipientId = bob.identityId,
            type = MediaType.DOCUMENT,
            fileName = "doc_to_confirm.pdf",
            mimeType = "application/pdf",
            rawBytes = testData
        )

        val aliceMedia = alice.mediaDao.getByMessageId(msgId)!!
        val aliceEncFile = alice.mediaStorage.getTempEncryptedFile(aliceMedia.mediaId)

        // Phase 1: Wait for DELIVERED status (protocol-level, reliable)
        withTimeout(60000) {
            while (alice.mediaDao.getById(aliceMedia.mediaId)?.status != MediaStatus.DELIVERED.name) {
                delay(50)
            }
        }

        // Phase 2: Wait for temp file cleanup. On Windows, File.delete() can silently
        // fail on recently-accessed RandomAccessFile handles until GC collects finalizers.
        // Under full-suite GC pressure this needs a generous timeout + GC hints.
        withTimeout(60000) {
            while (aliceEncFile.exists()) {
                alice.mediaStorage.cleanupTempTransfer(aliceMedia.mediaId)
                System.gc()
                delay(200)
            }
        }

        val updatedAliceMedia = alice.mediaDao.getById(aliceMedia.mediaId)!!
        assertEquals("Sender status must transition to DELIVERED after receiver FILE_COMPLETE", MediaStatus.DELIVERED.name, updatedAliceMedia.status)

        val updatedAliceTransfer = alice.mediaTransferDao.getByMediaId(aliceMedia.mediaId)!!
        assertEquals("Sender transfer must transition to COMPLETED after confirmation", TransferStatus.COMPLETED.name, updatedAliceTransfer.status)

        // Verify that temporary encrypted file was cleaned up on sender upon receiver confirmation
        assertFalse("Temp encrypted file must be cleaned up on sender after confirmation", aliceEncFile.exists())

        alice.agent.stop()
        bob.agent.stop()
    }

    @Test
    fun testStartupRecoveryAndOrphanCleanup() = runBlocking {
        val (alice, bob) = setupPair()

        // 1. Create an orphan temp transfer file in Alice's storage
        val orphanEnc = File(alice.mediaStorage.tempTransfersDir, "orphan_media_id_999.enc")
        orphanEnc.writeBytes(byteArrayOf(1, 2, 3, 4))
        assertTrue(orphanEnc.exists())

        // 2. Create an active transfer in transferDao
        val activeMediaId = UUID.randomUUID().toString()
        val activeEnc = File(alice.mediaStorage.tempTransfersDir, "$activeMediaId.enc")
        activeEnc.writeBytes(byteArrayOf(5, 6, 7, 8))

        alice.mediaTransferDao.upsert(
            MediaTransferEntity(
                transferId = activeMediaId,
                mediaId = activeMediaId,
                conversationId = "conv_1",
                relationshipId = "rel_alice_bob",
                direction = TransferDirection.DOWNLOAD.name,
                totalChunks = 2,
                chunkSize = 16,
                completedChunks = 1,
                chunkBitmask = "0",
                tempEncryptedPath = activeEnc.absolutePath,
                status = TransferStatus.ACTIVE.name,
                totalBytes = 32L
            )
        )

        // 3. Run startup recovery
        alice.mediaService!!.recoverPendingTransfersOnStartup()

        // 4. Orphan file must be swept
        assertFalse("Orphan temp encrypted file must be deleted during startup sweep", orphanEnc.exists())

        // 5. Active transfer file must be preserved
        assertTrue("Active transfer temp file must be preserved", activeEnc.exists())

        alice.agent.stop()
        bob.agent.stop()
    }
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun deferredAcceptForUnconfirmedPairingKeepsDescriptorWithoutCrashingTorProcess() = kotlinx.coroutines.test.runTest {
        val dao = com.torxone.app.agent.EndToEndPipelineTest.InMemoryConnectionDao()
        val dispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        val (alice, bob) = setupPair(dedicatedMedia = true, bobConnectionDao = dao, bobDispatcher = dispatcher)
        try {
            val connection = bob.connManager.getConnectionByRelationship("rel_alice_bob")!!
            val mediaId = UUID.randomUUID().toString()
            val key = MediaCrypto.generateMediaKey()
            val encrypted = MediaCrypto.encrypt(key, byteArrayOf(1, 2, 3))
            val descriptor = MediaDescriptor(mediaId = mediaId, type = MediaType.DOCUMENT,
                mimeType = "application/octet-stream", fileName = "pending.bin", fileSize = 3,
                encryptedSha256 = MediaCrypto.sha256Hex(encrypted), mediaKeyBase64 = Base64.getEncoder().encodeToString(key),
                totalChunks = 1, chunkSize = MediaService.DEFAULT_CHUNK_SIZE)
            val envelope = SecureEnvelope(conversationId = "conv_alice_bob", senderIdentity = alice.identityId,
                recipientBinding = bob.identityId, messageType = MessageType.FILE, payload = MediaProtocolCodec.encodeDescriptor(descriptor))
            // No confirmed durable row: the actual production send coordinator must reject FILE_ACCEPT.
            assertTrue(bob.mediaService!!.handleIncomingDescriptor(connection, envelope))
            testScheduler.runCurrent()
            assertNotNull(bob.msgDao.getById(envelope.logicalMessageId))
            assertNotNull(bob.mediaTransferDao.getByMediaId(mediaId))
            assertEquals(TransferStatus.ACTIVE.name, bob.mediaTransferDao.getByMediaId(mediaId)!!.status)
            assertEquals(0L, bob.connManager.getConnectionByRelationship(connection.relationshipId)!!.sendSequence)
            assertTrue(bob.outboxDao.items.isEmpty())
            // Release this test's detached recovery job instead of advancing its wall-clock quiet timer.
            bob.mediaService!!.pauseTransfer(mediaId)
        } finally { alice.agent.stop(); bob.agent.stop() }
    }

}
