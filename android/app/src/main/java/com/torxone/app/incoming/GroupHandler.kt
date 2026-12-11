package com.torxone.app.incoming

import android.util.Log
import com.torxone.app.connection.Connection
import com.torxone.app.data.dao.ConversationDao
import com.torxone.app.data.dao.ContactDao
import com.torxone.app.data.dao.GroupDao
import com.torxone.app.data.dao.GroupMemberDao
import com.torxone.app.data.entity.*
import com.torxone.app.groups.GroupProtocolCodec
import com.torxone.app.notifications.TorXNotificationManager
import com.torxone.app.protocol.SecureEnvelope

/**
 * Incoming dispatcher handler for group control protocol envelopes:
 * GROUP_CREATE, GROUP_MEMBER_INVITE, GROUP_MEMBER_ACCEPT, GROUP_MEMBER_REMOVE,
 * GROUP_ROLE_CHANGE, GROUP_NAME_CHANGE, GROUP_AVATAR_CHANGE.
 */
class GroupHandler(
    private val groupDao: GroupDao,
    private val groupMemberDao: GroupMemberDao,
    private val conversationDao: ConversationDao,
    private val contactDao: ContactDao,
    private val localIdentityIdProvider: suspend () -> String?,
    private val notificationManager: TorXNotificationManager? = null,
    private val transactionRunner: suspend (suspend () -> Unit) -> Unit
) {
    companion object {
        private const val TAG = "GroupHandler"
    }

    /**
     * Handles incoming GROUP_CREATE or GROUP_MEMBER_INVITE envelope.
     */
    suspend fun handleGroupCreateOrInvite(
        connection: Connection,
        envelope: SecureEnvelope
    ): Boolean {
        return try {
            val payload = GroupProtocolCodec.decodeInvite(envelope.payload)
            val localIdentityId = localIdentityIdProvider() ?: return false
            val metadata = envelope.groupMetadata ?: return false
            if (metadata.groupId != payload.groupId || envelope.conversationId != payload.groupId) return false
            if (payload.inviterIdentity != envelope.senderIdentity || payload.epoch <= 0L) return false
            if (payload.members.map { it.identityId }.distinct().size != payload.members.size) return false
            val senderSnapshot = payload.members.firstOrNull { it.identityId == envelope.senderIdentity } ?: return false
            if (senderSnapshot.state != GroupMemberState.ACTIVE ||
                (senderSnapshot.role != GroupMemberRole.OWNER && senderSnapshot.role != GroupMemberRole.ADMIN)
            ) return false
            val localSnapshot = payload.members.firstOrNull { it.identityId == localIdentityId } ?: return false
            if (localSnapshot.state != GroupMemberState.ACTIVE || localSnapshot.role == GroupMemberRole.OWNER) return false

            val existingGroup = groupDao.getById(payload.groupId)
            val creating = envelope.messageType == com.torxone.app.protocol.MessageType.GROUP_CREATE
            val rejoin = payload.rejoin
            if (rejoin != null) {
                if (creating || existingGroup == null || existingGroup.creatorIdentityId != payload.creatorIdentity ||
                    payload.creatorIdentity != envelope.senderIdentity || senderSnapshot.role != GroupMemberRole.OWNER ||
                    payload.epoch != rejoin.previousEpoch + 1 || payload.epoch <= existingGroup.epoch) return false
                val former = groupMemberDao.getMember(payload.groupId, localIdentityId) ?: return false
                val issuer = groupMemberDao.getMember(payload.groupId, envelope.senderIdentity) ?: return false
                if (former.state !in setOf(GroupMemberState.LEFT.name, GroupMemberState.REMOVED.name) ||
                    former.removedEpoch != rejoin.removalEpoch || issuer.relationshipId != connection.relationshipId) return false
                val known = groupMemberDao.getMembers(payload.groupId).map { it.memberIdentityId }
                if (!payload.members.map { it.identityId }.containsAll(known)) return false
            } else if (creating) {
                if (existingGroup != null || payload.epoch != 1L || payload.creatorIdentity != envelope.senderIdentity ||
                    senderSnapshot.role != GroupMemberRole.OWNER ||
                    payload.members.any { it.role == GroupMemberRole.OWNER && it.identityId != payload.creatorIdentity }
                ) return false
            } else {
                if (existingGroup == null) {
                    // A peer without prior group state cannot authenticate an admin roster snapshot.
                    // Until invitations carry an owner-signed authorization chain, only creator-issued
                    // first invitations can bootstrap local group state.
                    if (payload.creatorIdentity != envelope.senderIdentity || senderSnapshot.role != GroupMemberRole.OWNER) return false
                } else {
                    if (existingGroup.creatorIdentityId != payload.creatorIdentity ||
                        payload.epoch != existingGroup.epoch + 1L ||
                        payload.title != existingGroup.title || payload.avatarHash != existingGroup.avatarHash
                    ) return false
                    val sender = groupMemberDao.getMember(payload.groupId, envelope.senderIdentity) ?: return false
                    if (sender.state != GroupMemberState.ACTIVE.name ||
                        (GroupMemberRole.fromString(sender.role) != GroupMemberRole.OWNER &&
                            GroupMemberRole.fromString(sender.role) != GroupMemberRole.ADMIN)
                    ) return false
                    val currentMembers = groupMemberDao.getMembers(payload.groupId).associateBy { it.memberIdentityId }
                    val incomingMembers = payload.members.associateBy { it.identityId }
                    if (currentMembers.any { (identity, member) ->
                            val incoming = incomingMembers[identity]
                            incoming == null || incoming.role.name != member.role || incoming.state.name != member.state
                        }
                    ) return false
                    if (incomingMembers.keys - currentMembers.keys != setOf(localIdentityId)) return false
                }
            }
            val now = System.currentTimeMillis()

            Log.i(TAG, "[GROUP INVITE] Received authenticated invitation")

            val conversation = ConversationEntity(
                conversationId = payload.groupId,
                type = ConversationType.GROUP,
                title = payload.title,
                avatarHash = payload.avatarHash,
                createdAt = now
            )

            val group = GroupEntity(
                groupId = payload.groupId,
                conversationId = payload.groupId,
                title = payload.title,
                avatarHash = payload.avatarHash,
                creatorIdentityId = payload.creatorIdentity,
                epoch = payload.epoch,
                createdAt = now,
                updatedAt = now
            )

            val contactsByIdentity = contactDao.getAll()
                .filter { it.remoteIdentityId.isNotBlank() && it.remoteIdentityId != ContactEntity.REMOTE_IDENTITY_UNKNOWN }
                .associateBy { it.remoteIdentityId }
            val memberEntities = payload.members.map { m ->
                val (contactId, relationshipId) = if (m.identityId == localIdentityId) {
                    "self" to "self"
                } else {
                    val contact = contactsByIdentity[m.identityId]
                    if (m.state == GroupMemberState.ACTIVE &&
                        (contact == null || contact.relationshipId.isBlank())) {
                        Log.w(TAG, "Rejecting group roster: no pairwise relationship")
                        return false
                    }
                    if (m.identityId == envelope.senderIdentity &&
                        contact?.relationshipId != connection.relationshipId) {
                        Log.w(TAG, "Rejecting group roster: authenticated sender relationship does not match contact")
                        return false
                    }
                    (contact?.contactId ?: "") to (contact?.relationshipId ?: "")
                }
                GroupMemberEntity(
                    groupId = payload.groupId,
                    memberIdentityId = m.identityId,
                    contactId = contactId,
                    relationshipId = relationshipId,
                    role = m.role.name,
                    state = m.state.name,
                    joinedEpoch = payload.epoch,
                    joinedAt = now
                )
            }

            transactionRunner {
                if (existingGroup == null) {
                    conversationDao.upsert(conversation)
                    groupDao.upsert(group)
                    groupMemberDao.upsertAll(memberEntities)
                } else if (rejoin != null) {
                    conversationDao.upsert(conversationDao.getById(payload.groupId)?.copy(
                        title = payload.title, avatarHash = payload.avatarHash) ?: conversation)
                    groupDao.upsert(group.copy(createdAt = existingGroup.createdAt))
                    val previous = groupMemberDao.getMembers(payload.groupId).associateBy { it.memberIdentityId }
                    val merged = memberEntities.map { member ->
                        val saved = previous[member.memberIdentityId]
                        if (member.memberIdentityId == localIdentityId || saved == null || saved.state != member.state ||
                            saved.role != member.role || saved.relationshipId != member.relationshipId) member else saved
                    }
                    groupMemberDao.upsertAll(merged)
                } else {
                    groupDao.updateEpoch(payload.groupId, payload.epoch, now)
                    groupMemberDao.upsert(memberEntities.single { it.memberIdentityId == localIdentityId })
                }
            }

            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to handle group create/invite")
            false
        }
    }

    /**
     * Handles incoming GROUP_MEMBER_ACCEPT when an invited peer joins.
     */
    suspend fun handleMemberJoined(
        connection: Connection,
        envelope: SecureEnvelope
    ): Boolean {
        return try {
            val payload = GroupProtocolCodec.decodeJoined(envelope.payload)
            if (!matchesGroupBinding(envelope, payload.groupId)) return false
            val group = groupDao.getById(payload.groupId) ?: return false

            if (payload.memberIdentity.isBlank() || payload.memberIdentity == ContactEntity.REMOTE_IDENTITY_UNKNOWN) {
                Log.w(TAG, "Rejecting member joined: invalid member identity")
                return false
            }

            // Strict epoch progression: epoch must be current + 1
            if (payload.epoch != group.epoch + 1L) {
                Log.w(TAG, "Rejecting member joined: non-sequential epoch")
                return false
            }

            if (payload.role == GroupMemberRole.OWNER) return false
            val existingMember = groupMemberDao.getMember(payload.groupId, payload.memberIdentity)
            val rejoin = payload.rejoin
            if (rejoin != null) {
                if (existingMember == null || existingMember.state !in setOf(GroupMemberState.LEFT.name, GroupMemberState.REMOVED.name) ||
                    existingMember.removedEpoch != rejoin.removalEpoch || group.epoch != rejoin.previousEpoch ||
                    payload.actorIdentity != group.creatorIdentityId || envelope.senderIdentity != payload.actorIdentity) return false
            } else if (existingMember != null &&
                (existingMember.state != GroupMemberState.INVITED.name || existingMember.role != payload.role.name)) return false
            val isSelfJoin = payload.actorIdentity.isBlank() || payload.actorIdentity == payload.memberIdentity
            if (isSelfJoin) {
                // Self-join: sender MUST match member identity
                if (envelope.senderIdentity != payload.memberIdentity) {
                    Log.w(TAG, "Rejecting self-join: sender != member")
                    return false
                }
                if (existingMember == null) {
                    Log.w(TAG, "Rejecting self-join: member is not invited")
                    return false
                }
            } else {
                // Admin broadcast: sender MUST match actor identity
                if (envelope.senderIdentity != payload.actorIdentity) {
                    Log.w(TAG, "Rejecting admin broadcast: sender != actor")
                    return false
                }
                val isActorOwnerOrAdmin = (group.creatorIdentityId == payload.actorIdentity) || run {
                    val actor = groupMemberDao.getMember(payload.groupId, payload.actorIdentity)
                    actor != null && actor.state == GroupMemberState.ACTIVE.name &&
                        (actor.role == GroupMemberRole.OWNER.name || actor.role == GroupMemberRole.ADMIN.name)
                }
                if (!isActorOwnerOrAdmin) {
                    Log.w(TAG, "Rejecting member joined: actor is not an active OWNER or ADMIN")
                    return false
                }
            }

            val now = System.currentTimeMillis()

            val memberContact = contactDao.getByRemoteIdentityId(payload.memberIdentity)
            if (memberContact == null || memberContact.relationshipId.isBlank() ||
                (rejoin != null && existingMember?.relationshipId != memberContact.relationshipId)) {
                Log.w(TAG, "Rejecting member joined: no matching pairwise relationship")
                return false
            }
            if (payload.memberIdentity == envelope.senderIdentity &&
                memberContact.relationshipId != connection.relationshipId) {
                Log.w(TAG, "Rejecting member joined: authenticated relationship does not match contact")
                return false
            }

            val memberEntity = GroupMemberEntity(
                groupId = payload.groupId,
                memberIdentityId = payload.memberIdentity,
                contactId = memberContact.contactId,
                relationshipId = memberContact.relationshipId,
                role = payload.role.name,
                state = GroupMemberState.ACTIVE.name,
                joinedEpoch = payload.epoch,
                joinedAt = now
            )

            transactionRunner {
                groupDao.updateEpoch(payload.groupId, payload.epoch, now)
                groupMemberDao.upsert(memberEntity)
            }

            Log.i(TAG, "[GROUP JOINED] Member join recorded")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to handle member joined")
            false
        }
    }

    /**
     * Handles incoming GROUP_MEMBER_REMOVE when an owner/admin removes a member or a member leaves.
     */
    suspend fun handleMemberRemove(
        connection: Connection,
        envelope: SecureEnvelope
    ): Boolean {
        return try {
            val payload = GroupProtocolCodec.decodeRemove(envelope.payload)
            if (!matchesGroupBinding(envelope, payload.groupId)) return false
            val group = groupDao.getById(payload.groupId) ?: return false

            // Phase 10: Verify actor identity matches authenticated envelope sender identity BEFORE role lookup
            if (payload.actorIdentity != envelope.senderIdentity) {
                Log.w(TAG, "Rejecting member remove: actorIdentity != envelope sender")
                return false
            }

            // Phase 11: Strict epoch progression (must be current epoch + 1)
            if (payload.newEpoch != group.epoch + 1L) {
                Log.w(TAG, "Rejecting member remove: non-sequential epoch")
                return false
            }

            // Authorization check
            val actor = groupMemberDao.getMember(payload.groupId, payload.actorIdentity)
            val actorRole = if (actor != null) GroupMemberRole.fromString(actor.role) else null

            // If actor is removing self (leave), or actor is OWNER/ADMIN removing a member
            val isSelfLeave = payload.actorIdentity == payload.targetIdentity
            val isAuthorizedAdmin = actorRole == GroupMemberRole.OWNER || actorRole == GroupMemberRole.ADMIN

            val target = groupMemberDao.getMember(payload.groupId, payload.targetIdentity)
            val targetRole = if (target != null) GroupMemberRole.fromString(target.role) else null

            if (!isSelfLeave) {
                if (!isAuthorizedAdmin) {
                    Log.w(TAG, "Rejecting unauthorized member remove by non-admin")
                    return false
                }
                // Nobody removes OWNER
                if (targetRole == GroupMemberRole.OWNER) {
                    Log.w(TAG, "Rejecting remove: target is OWNER")
                    return false
                }
                // Admin cannot remove Admin
                if (actorRole == GroupMemberRole.ADMIN && targetRole == GroupMemberRole.ADMIN) {
                    Log.w(TAG, "Rejecting remove: admin cannot remove admin")
                    return false
                }
            }

            val now = System.currentTimeMillis()
            val newState = if (isSelfLeave) GroupMemberState.LEFT.name else GroupMemberState.REMOVED.name

            transactionRunner {
                groupDao.updateEpoch(payload.groupId, payload.newEpoch, now)
                groupMemberDao.updateState(
                    groupId = payload.groupId,
                    memberIdentityId = payload.targetIdentity,
                    state = newState,
                    removedEpoch = payload.newEpoch,
                    removedAt = now
                )
            }

            Log.i(TAG, "[GROUP REMOVE] Member removal recorded")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to handle member remove")
            false
        }
    }

    /**
     * Handles incoming GROUP_ROLE_CHANGE.
     */
    suspend fun handleRoleChange(
        connection: Connection,
        envelope: SecureEnvelope
    ): Boolean {
        return try {
            val payload = GroupProtocolCodec.decodeRoleChange(envelope.payload)
            if (!matchesGroupBinding(envelope, payload.groupId)) return false
            val group = groupDao.getById(payload.groupId) ?: return false

            // Phase 10: Verify actor identity matches authenticated envelope sender identity BEFORE role lookup
            if (payload.actorIdentity != envelope.senderIdentity) {
                Log.w(TAG, "Rejecting role change: actorIdentity != envelope sender")
                return false
            }

            // Phase 11: Strict epoch progression (must be current epoch + 1)
            if (payload.newEpoch != group.epoch + 1L) {
                Log.w(TAG, "Rejecting role change: non-sequential epoch")
                return false
            }

            // Authorization: actor must be OWNER in local state
            val actor = groupMemberDao.getMember(payload.groupId, payload.actorIdentity)
            if (actor == null || GroupMemberRole.fromString(actor.role) != GroupMemberRole.OWNER) {
                Log.w(TAG, "Rejecting role change: actor is not OWNER")
                return false
            }

            val now = System.currentTimeMillis()
            transactionRunner {
                groupDao.updateEpoch(payload.groupId, payload.newEpoch, now)
                groupMemberDao.updateRole(payload.groupId, payload.targetIdentity, payload.newRole.name)
            }

            Log.i(TAG, "[GROUP ROLE] Member role updated")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to handle role change")
            false
        }
    }

    /**
     * Handles incoming GROUP_NAME_CHANGE.
     */
    suspend fun handleNameChange(
        connection: Connection,
        envelope: SecureEnvelope
    ): Boolean {
        return try {
            val payload = GroupProtocolCodec.decodeNameChange(envelope.payload)
            if (!matchesGroupBinding(envelope, payload.groupId)) return false
            val group = groupDao.getById(payload.groupId) ?: return false

            // Phase 10: Verify actor identity matches authenticated envelope sender identity BEFORE role lookup
            if (payload.actorIdentity != envelope.senderIdentity) {
                Log.w(TAG, "Rejecting name change: actorIdentity != envelope sender")
                return false
            }

            // Phase 11: Strict epoch progression (must be current epoch + 1)
            if (payload.newEpoch != group.epoch + 1L) {
                Log.w(TAG, "Rejecting name change: non-sequential epoch")
                return false
            }

            val actor = groupMemberDao.getMember(payload.groupId, payload.actorIdentity)
            val role = if (actor != null) GroupMemberRole.fromString(actor.role) else null
            if (role != GroupMemberRole.OWNER && role != GroupMemberRole.ADMIN) {
                Log.w(TAG, "Rejecting name change: actor is not admin/owner")
                return false
            }

            val now = System.currentTimeMillis()
            transactionRunner {
                groupDao.updateEpoch(payload.groupId, payload.newEpoch, now)
                groupDao.updateTitle(payload.groupId, payload.newTitle, now)
                conversationDao.getById(payload.groupId)?.let { conv ->
                    conversationDao.upsert(conv.copy(title = payload.newTitle))
                }
            }

            Log.i(TAG, "[GROUP NAME] Title updated")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to handle name change")
            false
        }
    }

    /**
     * Handles incoming GROUP_AVATAR_CHANGE.
     */
    suspend fun handleAvatarChange(
        connection: Connection,
        envelope: SecureEnvelope
    ): Boolean {
        return try {
            val payload = GroupProtocolCodec.decodeAvatarChange(envelope.payload)
            if (!matchesGroupBinding(envelope, payload.groupId)) return false
            val group = groupDao.getById(payload.groupId) ?: return false

            // Phase 10: Verify actor identity matches authenticated envelope sender identity BEFORE role lookup
            if (payload.actorIdentity != envelope.senderIdentity) {
                Log.w(TAG, "Rejecting avatar change: actorIdentity != envelope sender")
                return false
            }

            // Phase 11: Strict epoch progression (must be current epoch + 1)
            if (payload.newEpoch != group.epoch + 1L) {
                Log.w(TAG, "Rejecting avatar change: non-sequential epoch")
                return false
            }

            val actor = groupMemberDao.getMember(payload.groupId, payload.actorIdentity)
            val role = if (actor != null) GroupMemberRole.fromString(actor.role) else null
            if (role != GroupMemberRole.OWNER && role != GroupMemberRole.ADMIN) {
                Log.w(TAG, "Rejecting avatar change: actor is not admin/owner")
                return false
            }

            val now = System.currentTimeMillis()
            transactionRunner {
                groupDao.updateEpoch(payload.groupId, payload.newEpoch, now)
                groupDao.updateAvatar(payload.groupId, payload.newAvatarHash, now)
                conversationDao.getById(payload.groupId)?.let { conv ->
                    conversationDao.upsert(conv.copy(avatarHash = payload.newAvatarHash))
                }
            }

            Log.i(TAG, "[GROUP AVATAR] Avatar updated")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to handle avatar change")
            false
        }
    }

    private fun matchesGroupBinding(envelope: SecureEnvelope, payloadGroupId: String): Boolean =
        envelope.groupMetadata?.groupId == payloadGroupId && envelope.conversationId == payloadGroupId
}
