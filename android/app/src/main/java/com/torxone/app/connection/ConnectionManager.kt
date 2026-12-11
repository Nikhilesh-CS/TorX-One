package com.torxone.app.connection

import com.torxone.app.data.dao.ConnectionDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages active pairwise connections.
 * Maps relationshipId -> Connection and queueId -> Connection.
 */
class ConnectionManager(
    var connectionDao: ConnectionDao? = null,
    private val keyProtector: com.torxone.app.crypto.KeyProtector,
    private val scope: kotlinx.coroutines.CoroutineScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
) {

    private val connectionsByRelationship = ConcurrentHashMap<String, Connection>()
    private val connectionsByRecvQueue = ConcurrentHashMap<String, Connection>()
    private val connectionsBySendQueue = ConcurrentHashMap<String, Connection>()

    private val _activeConnectionsFlow = MutableStateFlow<Map<String, Connection>>(emptyMap())
    val activeConnectionsFlow: Flow<Map<String, Connection>> = _activeConnectionsFlow.asStateFlow()

    fun registerConnection(connection: Connection) {
        connectionsByRelationship[connection.relationshipId] = connection
        connectionsByRecvQueue[connection.recvQueueId] = connection
        connectionsBySendQueue[connection.sendQueueId] = connection
        _activeConnectionsFlow.value = HashMap(connectionsByRelationship)
    }

    /**
     * Restore persisted active connections from Room database on startup (Section 6).
     */
    suspend fun restoreFromDatabase(dao: ConnectionDao) {
        this.connectionDao = dao
        val activeEntities = dao.getAllActive()
        for (entity in activeEntities) {
            val rawV1 = entity.cryptoFormatVersion == 1 && entity.sendAuth.size == 32 && entity.recvAuth.size == 32
            val sendAuth = when (entity.cryptoFormatVersion) {
                0 -> entity.sendAuth
                1 -> if (rawV1) entity.sendAuth else keyProtector.unwrap(entity.sendAuth)
                2 -> keyProtector.unwrap(entity.sendAuth)
                3 -> keyProtector.unwrap(entity.sendAuth)
                else -> throw SecurityException("Unsupported connection secret format ${entity.cryptoFormatVersion}")
            }
            val recvAuth = when (entity.cryptoFormatVersion) {
                0 -> entity.recvAuth
                1 -> if (rawV1) entity.recvAuth else keyProtector.unwrap(entity.recvAuth)
                2 -> keyProtector.unwrap(entity.recvAuth)
                3 -> keyProtector.unwrap(entity.recvAuth)
                else -> throw SecurityException("Unsupported connection secret format ${entity.cryptoFormatVersion}")
            }
            if (entity.cryptoFormatVersion < 3) {
                dao.upsert(entity.copy(
                    sendAuth = keyProtector.wrap(sendAuth),
                    recvAuth = keyProtector.wrap(recvAuth),
                    cryptoFormatVersion = 3
                ))
            }
            registerConnection(
                Connection(
                    connectionId = entity.connectionId,
                    relationshipId = entity.relationshipId,
                    generation = entity.generation,
                    sendQueueId = entity.sendQueueId,
                    recvQueueId = entity.recvQueueId,
                    sendAuth = sendAuth,
                    recvAuth = recvAuth,
                    sendSequence = entity.sendSequence,
                    recvSequence = entity.recvSequence
                )
            )
        }
    }

    private val sendSequenceLocks = ConcurrentHashMap<String, kotlinx.coroutines.sync.Mutex>()
    private val recvSequenceReservations = ConcurrentHashMap<String, Long>()

    /**
     * Durably and atomically allocate the next send sequence counter for a relationship.
     * Guaranteed to persist the allocated sequence before returning, ensuring no sequence rewind on crash.
     */
    @Deprecated("All sequenced sends must use RelationshipSendCoordinator")
    internal suspend fun allocateSendSequence(relationshipId: String): Long {
        val mutex = sendSequenceLocks.computeIfAbsent(relationshipId) { kotlinx.coroutines.sync.Mutex() }
        return mutex.withLock {
            val dbSeq = connectionDao?.getByRelationshipId(relationshipId)?.sendSequence ?: 0L
            val inMemorySeq = connectionsByRelationship[relationshipId]?.sendSequence ?: 0L
            val nextSeq = maxOf(dbSeq, inMemorySeq) + 1

            // Persist to database synchronously before proceeding
            connectionDao?.updateSendSequence(relationshipId, nextSeq)

            connectionsByRelationship.compute(relationshipId) { _, existing ->
                if (existing == null) return@compute null
                val updated = existing.copy(sendSequence = nextSeq)
                connectionsByRecvQueue[updated.recvQueueId] = updated
                connectionsBySendQueue[updated.sendQueueId] = updated
                updated
            }
            _activeConnectionsFlow.value = HashMap(connectionsByRelationship)
            nextSeq
        }
    }

    /**
     * Atomically increment the send sequence counter for a relationship.
     * Uses ConcurrentHashMap.compute to prevent lost updates when send and
     * receive sequences are modified concurrently from different threads.
     */
    fun commitSendSequence(relationshipId: String, sequence: Long) {
        var changed = false
        connectionsByRelationship.compute(relationshipId) { _, existing ->
            if (existing == null) return@compute null
            if (sequence <= existing.sendSequence) return@compute existing
            changed = true
            val updated = existing.copy(sendSequence = sequence)
            connectionsByRecvQueue[updated.recvQueueId] = updated
            connectionsBySendQueue[updated.sendQueueId] = updated
            updated
        }
        if (changed) {
            _activeConnectionsFlow.value = HashMap(connectionsByRelationship)
        }
    }

    /**
     * Phase 1 of atomic receive sequence advancement:
     * Validates that the incoming sequence is the next one in this relationship.
     * Does NOT mutate in-memory state or database.
     */
    fun validateRecvSequence(relationshipId: String, sequence: Long): Boolean {
        val conn = connectionsByRelationship[relationshipId] ?: return false
        return conn.recvSequence < Long.MAX_VALUE && sequence == conn.recvSequence + 1 &&
            !recvSequenceReservations.containsKey(relationshipId)
    }

    /** Reserve the lane synchronously before decrypt/dispatch enters the per-session actor. */
    @Synchronized
    fun reserveRecvSequence(relationshipId: String, sequence: Long): Boolean {
        if (recvSequenceReservations.containsKey(relationshipId)) return false
        if (!validateRecvSequence(relationshipId, sequence)) return false
        recvSequenceReservations[relationshipId] = sequence
        return true
    }

    @Synchronized
    fun releaseRecvSequenceReservation(relationshipId: String, expectedSequence: Long) {
        recvSequenceReservations.remove(relationshipId, expectedSequence)
    }

    /**
     * Phase 2 of atomic receive sequence advancement (Memory-only, Phase 4):
     * Commits the validated sequence to in-memory state ONLY AFTER the database transaction has succeeded.
     * The database transaction is the sole persistent authority.
     */
    fun commitRecvSequence(relationshipId: String, sequence: Long) {
        var changed = false
        connectionsByRelationship.compute(relationshipId) { _, existing ->
            if (existing == null) return@compute null
            if (sequence <= existing.recvSequence) return@compute existing
            changed = true
            val updated = existing.copy(recvSequence = sequence)
            connectionsByRecvQueue[updated.recvQueueId] = updated
            connectionsBySendQueue[updated.sendQueueId] = updated
            updated
        }
        if (changed) {
            _activeConnectionsFlow.value = HashMap(connectionsByRelationship)
        }
        recvSequenceReservations.remove(relationshipId, sequence)
    }

    /**
     * Atomically advance the receive sequence counter if the incoming sequence
     * is strictly greater than the current value. Returns false if not accepted
     * (non-monotonic / replay).
     */
    /**
     * Atomically updates and persists both directional sequence counters.
     */
    internal suspend fun updateSequence(relationshipId: String, sendSequence: Long, recvSequence: Long) {
        connectionsByRelationship.compute(relationshipId) { _, existing ->
            if (existing == null) return@compute null
            val updated = existing.copy(sendSequence = sendSequence, recvSequence = recvSequence)
            connectionsByRecvQueue[updated.recvQueueId] = updated
            connectionsBySendQueue[updated.sendQueueId] = updated
            updated
        }
        _activeConnectionsFlow.value = HashMap(connectionsByRelationship)
        connectionDao?.updateSequence(relationshipId, sendSequence, recvSequence)
    }

    fun getConnectionByRelationship(relationshipId: String): Connection? {
        return connectionsByRelationship[relationshipId]
    }

    fun getConnectionByRecvQueue(recvQueueId: String): Connection? {
        return connectionsByRecvQueue[recvQueueId]
    }

    fun getConnectionBySendQueue(sendQueueId: String): Connection? {
        return connectionsBySendQueue[sendQueueId]
    }

    fun getAllActiveConnections(): List<Connection> {
        return connectionsByRelationship.values.toList()
    }

    fun closeConnection(relationshipId: String) {
        val conn = connectionsByRelationship.remove(relationshipId) ?: return
        connectionsByRecvQueue.remove(conn.recvQueueId)
        connectionsBySendQueue.remove(conn.sendQueueId)
        _activeConnectionsFlow.value = HashMap(connectionsByRelationship)
    }
}
