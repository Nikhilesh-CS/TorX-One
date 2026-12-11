package com.torxone.app.connection

import com.torxone.app.agent.DeliveryPriority
import com.torxone.app.agent.DeliveryStatus
import com.torxone.app.agent.TorXAgent
import com.torxone.app.data.dao.ContactDao
import com.torxone.app.data.dao.FeatureDao
import com.torxone.app.data.dao.OutboxDao
import com.torxone.app.data.entity.OutboxEntity
import com.torxone.app.protocol.MessageType
import com.torxone.app.protocol.PeerFeature
import com.torxone.app.protocol.SecureEnvelope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal sealed interface PeerControl {
    data class ReceiptRequest(val deliveryId: String, val messageId: String, val sequence: Long) : PeerControl
    data class MeshCheck(val requestId: String, val members: List<String>) : PeerControl
    data class MeshResult(val requestId: String, val ready: Boolean) : PeerControl
}

internal object PeerControlCodec {
    private const val VERSION = 1
    private const val MAX_BYTES = 9_000

    fun encode(control: PeerControl): ByteArray = ByteArrayOutputStream().use { bytes ->
        DataOutputStream(bytes).use { output ->
            output.writeByte(VERSION)
            when (control) {
                is PeerControl.ReceiptRequest -> {
                    output.writeByte(1)
                    output.writeUTF(control.deliveryId)
                    output.writeUTF(control.messageId)
                    output.writeLong(control.sequence)
                }
                is PeerControl.MeshCheck -> {
                    output.writeByte(2)
                    output.writeUTF(control.requestId)
                    output.writeByte(control.members.size)
                    control.members.forEach(output::writeUTF)
                }
                is PeerControl.MeshResult -> {
                    output.writeByte(3)
                    output.writeUTF(control.requestId)
                    output.writeBoolean(control.ready)
                }
            }
        }
        bytes.toByteArray()
    }

    fun decode(payload: ByteArray): PeerControl {
        require(payload.size in 3..MAX_BYTES)
        val input = DataInputStream(ByteArrayInputStream(payload))
        fun id(): String = input.readUTF().also { require(it.isNotBlank() && it.length <= 128) }
        require(input.readUnsignedByte() == VERSION)
        val result = when (input.readUnsignedByte()) {
            1 -> PeerControl.ReceiptRequest(id(), id(), input.readLong().also { require(it > 0) })
            2 -> {
                val request = id()
                val count = input.readUnsignedByte()
                require(count in 3..64)
                val members = List(count) { id() }
                require(members.toSet().size == members.size)
                PeerControl.MeshCheck(request, members)
            }
            3 -> PeerControl.MeshResult(id(), input.readBoolean())
            else -> error("Unknown peer control operation")
        }
        require(input.available() == 0)
        return result
    }
}

class PeerControlService(
    private val connections: ConnectionManager,
    private val contacts: ContactDao,
    private val features: FeatureDao,
    private val outbox: OutboxDao,
    private val sender: RelationshipSendCoordinator,
    private val agent: TorXAgent,
    private val localIdentity: () -> String?,
    private val transaction: suspend (suspend () -> Unit) -> Unit
) {
    private data class MeshWait(val relationshipId: String, val result: CompletableDeferred<Boolean>)
    private val meshWaits = ConcurrentHashMap<String, MeshWait>()

    suspend fun supports(relationshipId: String, feature: PeerFeature): Boolean =
        features.capabilities(relationshipId)?.features?.split(',')?.contains(feature.name) == true

    internal suspend fun receiveMeshCheck(connection: Connection, peer: String, check: PeerControl.MeshCheck) {
        val local = localIdentity() ?: return
        if (local !in check.members || peer !in check.members) return
        val ready = check.members.filterNot { it == local }.all { member ->
            val contact = contacts.getByRemoteIdentityId(member)
            contact != null && contact.isRemoteIdentityKnown &&
                connections.getConnectionByRelationship(contact.relationshipId)?.state ==
                com.torxone.app.connection.ConnectionState.ACTIVE
        }
        send(connection, peer, PeerControl.MeshResult(check.requestId, ready))
    }

    internal fun receiveMeshResult(connection: Connection, response: PeerControl.MeshResult) {
        val wait = meshWaits[response.requestId] ?: return
        if (wait.relationshipId == connection.relationshipId) wait.result.complete(response.ready)
    }

    suspend fun requireMesh(members: List<Pair<String, String>>) {
        if (members.size < 2) return
        val local = requireNotNull(localIdentity()) { "Local identity unavailable" }
        val roster = (members.map { it.first } + local).distinct().sorted()
        require(roster.size == members.size + 1 && roster.size <= 64)
        require(members.all { supports(it.second, PeerFeature.PEER_CONTROL_V1) }) {
            "Group creation requires current TorX One versions and authenticated pairings between all selected members."
        }
        val ready = withTimeoutOrNull(25_000) {
            coroutineScope {
                members.map { (peer, relationshipId) ->
                    async {
                        val connection = connections.getConnectionByRelationship(relationshipId) ?: return@async false
                        val request = UUID.randomUUID().toString()
                        val wait = MeshWait(relationshipId, CompletableDeferred())
                        meshWaits[request] = wait
                        try {
                            send(connection, peer, PeerControl.MeshCheck(request, roster))
                            wait.result.await()
                        } finally {
                            meshWaits.remove(request, wait)
                        }
                    }
                }.awaitAll().all { it }
            }
        }
        require(ready == true) { "Group membership could not be confirmed. Each selected member needs an active secure pairing with every other member." }
    }

    suspend fun reconcile(conversationId: String) {
        var attempted = false
        val rows = outbox.getPending().filter { it.applicationSequence != null }
        for (head in rows.groupBy { it.relationshipId }.values.mapNotNull { lane -> lane.minByOrNull { it.applicationSequence!! } }) {
            if (head.conversationId != conversationId ||
                head.status !in setOf(DeliveryStatus.FAILED.name, DeliveryStatus.EXPIRED.name)) continue
            val connection = connections.getConnectionByRelationship(head.relationshipId) ?: continue
            if (connection.connectionId != head.connectionId) continue
            val peer = contacts.getByRelationshipId(head.relationshipId)
            if (peer?.isRemoteIdentityKnown == true && supports(head.relationshipId, PeerFeature.PEER_CONTROL_V1)) {
                send(connection, peer.remoteIdentityId, PeerControl.ReceiptRequest(head.deliveryId,
                    head.logicalMessageId, requireNotNull(head.applicationSequence)))
                attempted = true
            }
            if (head.status == DeliveryStatus.FAILED.name) {
                transaction { agent.retryFailedHead(head.deliveryId, head.relationshipId) }
                agent.triggerImmediateRetry(relationshipId = head.relationshipId)
                attempted = true
            }
        }
        check(attempted) { "A saved receipt is unavailable on this pairing. If the peer cannot confirm it, set up a fresh secure pairing from Contact info." }
    }

    private suspend fun send(connection: Connection, peer: String, control: PeerControl) {
        val local = requireNotNull(localIdentity()) { "Local identity unavailable" }
        // Persisted control frames have their own delivery lane but use the same SessionActor.
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val envelope = SecureEnvelope(logicalMessageId = id, conversationId = "", senderIdentity = local,
            recipientBinding = peer, messageType = MessageType.PEER_CONTROL, timestamp = now,
            payload = PeerControlCodec.encode(control))
        sender.sendDurableUnsequenced(connection.relationshipId, connection, envelope) { _, encrypted ->
            check(outbox.getPending().count {
                it.relationshipId == connection.relationshipId && it.priority == DeliveryPriority.CONTROL && !it.expectsAck
            } < 32) { "Peer control queue is full. Try again when the peer reconnects." }
            outbox.insert(OutboxEntity(
                deliveryId = id, logicalMessageId = id, conversationId = "", connectionId = connection.connectionId,
                queueAddress = connection.sendQueueId, ciphertext = encrypted, queueAuthenticator = connection.sendAuth,
                status = DeliveryStatus.QUEUED.name, priority = DeliveryPriority.CONTROL, expectsAck = false,
                nextAttemptAt = now, createdAt = now, updatedAt = now, relationshipId = connection.relationshipId
            ))
        }
    }
}
