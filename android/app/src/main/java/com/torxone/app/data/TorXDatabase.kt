package com.torxone.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.torxone.app.data.dao.*
import com.torxone.app.data.entity.*
import com.torxone.app.calls.CallHistoryEntity
import com.torxone.app.calls.CallHistoryDao

@Database(
    entities = [
        com.torxone.app.themes.SharedChatThemeEntity::class,
        ConversationEntity::class,
        MessageEntity::class,
        ContactEntity::class,
        OutboxEntity::class,
        ProcessedEnvelopeEntity::class,
        PairRelationshipEntity::class,
        ConnectionDbEntity::class,
        SessionDbEntity::class,
        SkippedKeyEntity::class,
        PendingInviteEntity::class,
        ReactionEntity::class,
        LocalMessageStateEntity::class,
        MediaEntity::class,
        MediaTransferEntity::class,
        GroupEntity::class,
        GroupMemberEntity::class,
        GroupMessageDeliveryEntity::class,
        GroupControlOperationEntity::class,
        GroupControlDeliveryEntity::class,
        CallHistoryEntity::class,
        ConsumedInviteEntity::class,
        BootstrapStateEntity::class,
        RelayPacketEntity::class,
        RelayReceiptEntity::class,
        PeerTorEndpointEntity::class,
        PeerCapabilitiesEntity::class, ConversationDraftEntity::class, StarredMessageEntity::class,
        ContactAliasEntity::class, ConversationAppearanceEntity::class, MessageFtsEntity::class,
        MessageLinkEntity::class, PendingLinkIndexEntity::class,
        com.torxone.app.privacy.ConversationSecurityPolicy::class,
        com.torxone.app.privacy.ExpiredMediaTombstone::class,
        com.torxone.app.privacy.PrivacyFileCleanup::class,
        com.torxone.app.privacy.PendingMediaFile::class,
        com.torxone.app.scheduling.ScheduledMessageEntity::class,
        com.torxone.app.notifications.IncomingNotification::class
    ],
    version = 22,
    exportSchema = true
)
abstract class TorXDatabase : RoomDatabase() {
    abstract fun sharedChatThemeDao(): com.torxone.app.themes.SharedChatThemeDao
    abstract fun incomingNotificationDao(): com.torxone.app.notifications.IncomingNotificationDao
    abstract fun conversationDao(): ConversationDao
    abstract fun messageDao(): MessageDao
    abstract fun chatTimelineDao(): ChatTimelineDao
    abstract fun reactionDao(): ReactionDao
    abstract fun localMessageStateDao(): LocalMessageStateDao
    abstract fun mediaDao(): MediaDao
    abstract fun mediaTransferDao(): MediaTransferDao
    abstract fun contactDao(): ContactDao
    abstract fun outboxDao(): OutboxDao
    abstract fun processedEnvelopeDao(): ProcessedEnvelopeDao
    abstract fun pairRelationshipDao(): PairRelationshipDao
    abstract fun connectionDao(): ConnectionDao
    abstract fun sessionDao(): SessionDao
    abstract fun skippedKeyDao(): SkippedKeyDao
    abstract fun pendingInviteDao(): PendingInviteDao
    abstract fun groupDao(): GroupDao
    abstract fun groupMemberDao(): GroupMemberDao
    abstract fun groupMessageDeliveryDao(): GroupMessageDeliveryDao
    abstract fun groupControlDao(): GroupControlDao
    abstract fun callHistoryDao(): CallHistoryDao
    abstract fun consumedInviteDao(): ConsumedInviteDao
    abstract fun bootstrapStateDao(): BootstrapStateDao
    abstract fun relayQueueDao(): RelayQueueDao
    abstract fun peerTorEndpointDao(): PeerTorEndpointDao
    abstract fun featureDao(): FeatureDao
    abstract fun scheduledMessageDao(): com.torxone.app.scheduling.SchedulingDao
    abstract fun securityPolicyDao(): com.torxone.app.privacy.SecurityPolicyDao

    companion object {
        @Volatile
        private var INSTANCE: TorXDatabase? = null

        val MIGRATION_6_7 = object : androidx.room.migration.Migration(6, 7) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `call_history` (
                        `callId` TEXT NOT NULL,
                        `conversationId` TEXT NOT NULL,
                        `peerIdentityId` TEXT NOT NULL,
                        `direction` TEXT NOT NULL,
                        `type` TEXT NOT NULL,
                        `outcome` TEXT NOT NULL,
                        `startedAt` INTEGER NOT NULL,
                        `connectedAt` INTEGER,
                        `endedAt` INTEGER,
                        `durationMs` INTEGER,
                        PRIMARY KEY(`callId`)
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_call_history_conversationId` ON `call_history` (`conversationId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_call_history_peerIdentityId` ON `call_history` (`peerIdentityId`)")
            }
        }

        val MIGRATION_7_8 = object : androidx.room.migration.Migration(7, 8) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `contacts` ADD COLUMN `remote_identity_id` TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_8_9 = object : androidx.room.migration.Migration(8, 9) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `consumed_invites` (
                        `invite_id` TEXT NOT NULL,
                        `consumed_at` INTEGER NOT NULL,
                        PRIMARY KEY(`invite_id`)
                    )
                """.trimIndent())
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `bootstrap_states` (
                        `relationship_id` TEXT NOT NULL,
                        `invite_id` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `is_initiator` INTEGER NOT NULL,
                        `created_at` INTEGER NOT NULL,
                        `updated_at` INTEGER NOT NULL,
                        `error_message` TEXT,
                        PRIMARY KEY(`relationship_id`)
                    )
                """.trimIndent())
            }
        }

        val MIGRATION_9_10 = object : androidx.room.migration.Migration(9, 10) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `outbox` ADD COLUMN `application_sequence` INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE `sessions` ADD COLUMN `crypto_format_version` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `skipped_message_keys` ADD COLUMN `crypto_format_version` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `pair_relationships` ADD COLUMN `crypto_format_version` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `connections` ADD COLUMN `crypto_format_version` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `pending_invites` ADD COLUMN `crypto_format_version` INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_10_11 = object : androidx.room.migration.Migration(10, 11) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `outbox` ADD COLUMN `relationship_id` TEXT NOT NULL DEFAULT ''")
                db.execSQL("UPDATE `outbox` SET `relationship_id` = COALESCE((SELECT `relationship_id` FROM `connections` WHERE `connections`.`connection_id` = `outbox`.`connection_id`), '') WHERE `application_sequence` IS NOT NULL")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_outbox_relationship_id_application_sequence` ON `outbox` (`relationship_id`, `application_sequence`)")
            }
        }

        val MIGRATION_11_12 = object : androidx.room.migration.Migration(11, 12) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `relay_packets` (
                        `packet_id` TEXT NOT NULL, `source_node_id` TEXT NOT NULL,
                        `destination_node_id` TEXT NOT NULL, `ingress_peer_node_id` TEXT NOT NULL,
                        `encoded_packet` BLOB NOT NULL, `packet_bytes` INTEGER NOT NULL,
                        `priority` INTEGER NOT NULL, `remaining_ttl` INTEGER NOT NULL,
                        `status` TEXT NOT NULL, `attempt_count` INTEGER NOT NULL,
                        `next_attempt_at` INTEGER NOT NULL, `created_at` INTEGER NOT NULL,
                        `expires_at` INTEGER NOT NULL, `last_error` TEXT,
                        `last_next_hop_node_id` TEXT,
                        PRIMARY KEY(`packet_id`)
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_relay_packets_destination_node_id` ON `relay_packets` (`destination_node_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_relay_packets_source_node_id` ON `relay_packets` (`source_node_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_relay_packets_status_next_attempt_at_priority` ON `relay_packets` (`status`, `next_attempt_at`, `priority`)")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `relay_receipts` (
                        `packet_id` TEXT NOT NULL, `delivered_at` INTEGER NOT NULL,
                        `expires_at` INTEGER NOT NULL, PRIMARY KEY(`packet_id`)
                    )
                """.trimIndent())
            }
        }

        val MIGRATION_12_13 = object : androidx.room.migration.Migration(12, 13) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `group_control_operations` (
                        `operation_id` TEXT NOT NULL, `group_id` TEXT NOT NULL,
                        `previous_epoch` INTEGER NOT NULL, `new_epoch` INTEGER NOT NULL,
                        `status` TEXT NOT NULL, `created_at` INTEGER NOT NULL,
                        `updated_at` INTEGER NOT NULL, PRIMARY KEY(`operation_id`)
                    )
                """.trimIndent())
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_group_control_operations_group_id_new_epoch` ON `group_control_operations` (`group_id`, `new_epoch`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_group_control_operations_status_created_at` ON `group_control_operations` (`status`, `created_at`)")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `group_control_deliveries` (
                        `operation_id` TEXT NOT NULL, `recipient_identity_id` TEXT NOT NULL,
                        `relationship_id` TEXT NOT NULL, `message_type` TEXT NOT NULL,
                        `payload` BLOB NOT NULL, `envelope_epoch` INTEGER NOT NULL,
                        `status` TEXT NOT NULL, `outbox_delivery_id` TEXT,
                        `attempt_count` INTEGER NOT NULL, `last_error` TEXT,
                        `updated_at` INTEGER NOT NULL,
                        PRIMARY KEY(`operation_id`, `recipient_identity_id`),
                        FOREIGN KEY(`operation_id`) REFERENCES `group_control_operations`(`operation_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_group_control_deliveries_relationship_id` ON `group_control_deliveries` (`relationship_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_group_control_deliveries_operation_id_status` ON `group_control_deliveries` (`operation_id`, `status`)")
            }
        }

        val MIGRATION_13_14 = object : androidx.room.migration.Migration(13, 14) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `peer_tor_endpoints` (
                        `relationship_id` TEXT NOT NULL, `onion_address` TEXT NOT NULL,
                        `port` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `source` TEXT NOT NULL,
                        PRIMARY KEY(`relationship_id`),
                        FOREIGN KEY(`relationship_id`) REFERENCES `pair_relationships`(`relationship_id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                """.trimIndent())
                // Repair pending legacy bootstrap IDs while retaining the exact wire delivery ID.
                db.execSQL("UPDATE outbox SET logical_message_id = substr(queue_address, 8), expects_ack = 1, relationship_id = COALESCE((SELECT relationship_id FROM connections WHERE connections.connection_id = outbox.connection_id), relationship_id) WHERE queue_address LIKE 'invite-%'")
            }
        }

        val MIGRATION_14_15 = object : androidx.room.migration.Migration(14, 15) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE contacts ADD COLUMN about TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE contacts ADD COLUMN profile_updated_at INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_15_16 = object : androidx.room.migration.Migration(15, 16) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) = FeatureSchema.migrate(db)
        }

        val MIGRATION_16_17 = object : androidx.room.migration.Migration(16, 17) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) = LinkSchema.migrate(db)
        }

        val MIGRATION_17_18 = object : androidx.room.migration.Migration(17, 18) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) = com.torxone.app.privacy.SecurityPolicySchema.migrate(db)
        }
        val MIGRATION_18_19 = object : androidx.room.migration.Migration(18, 19) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) = com.torxone.app.scheduling.SchedulingSchema.migrate(db)
        }
        val MIGRATION_19_20 = object : androidx.room.migration.Migration(19, 20) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) = com.torxone.app.privacy.MediaFileSchema.migrate(db)
        }

        val MIGRATION_20_21 = object : androidx.room.migration.Migration(20, 21) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) = com.torxone.app.themes.SharedThemeSchema.migrate(db)
        }

        val MIGRATION_21_22 = object : androidx.room.migration.Migration(21, 22) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE processed_envelopes ADD COLUMN relationship_id TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE processed_envelopes ADD COLUMN application_sequence INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE processed_envelopes ADD COLUMN receipt_requested INTEGER NOT NULL DEFAULT 1")
                db.execSQL("CREATE TABLE IF NOT EXISTS incoming_notifications (id TEXT NOT NULL PRIMARY KEY, conversationId TEXT NOT NULL, groupInvite INTEGER NOT NULL)")
            }
        }

        fun getInstance(
            context: Context,
            passphraseProvider: DatabasePassphraseProvider
        ): TorXDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: buildDatabase(context, passphraseProvider).also { INSTANCE = it }
            }
        }

        private fun buildDatabase(
            context: Context,
            passphraseProvider: DatabasePassphraseProvider
        ): TorXDatabase {
            val builder = Room.databaseBuilder(
                context.applicationContext,
                TorXDatabase::class.java,
                "torxone.db"
            ).addMigrations(MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21, MIGRATION_21_22)
                .addCallback(object : RoomDatabase.Callback() {
                    override fun onOpen(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        FeatureSchema.installSearchTriggers(db)
                        LinkSchema.installTriggers(db)
                    }
                })

            val provider = passphraseProvider
            try {
                val passphrase = provider.getOrCreatePassphrase()
                migratePlaintextIfNeeded(context.applicationContext, passphrase)
                System.loadLibrary("sqlcipher")
                val factory = net.zetetic.database.sqlcipher.SupportOpenHelperFactory(passphrase)
                builder.openHelperFactory(factory)
            } catch (e: Exception) {
                if (provider.allowInsecureFallback) {
                    android.util.Log.w("TorXDatabase", "Warning: Running database with insecure fallback openHelperFactory")
                } else {
                    throw SecurityException("Failed to configure encrypted database SQLite factory", e)
                }
            }

            return builder.build()
        }

        private fun migratePlaintextIfNeeded(context: Context, passphrase: ByteArray) {
            val dbFile = context.getDatabasePath("torxone.db")
            if (!dbFile.exists() || dbFile.length() < 16) return

            val header = ByteArray(16)
            try {
                java.io.FileInputStream(dbFile).use { fis ->
                    val read = fis.read(header)
                    if (read < 16) return
                }
            } catch (_: Exception) {
                return
            }

            val expectedPlainHeader = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
            if (header.contentEquals(expectedPlainHeader)) {
                android.util.Log.i("TorXDatabase", "Detected legacy plaintext SQLite database. Migrating to SQLCipher...")
                try {
                    System.loadLibrary("sqlcipher")
                    val tempEncryptedFile = java.io.File(dbFile.parentFile, "torxone_encrypted.db")
                    if (tempEncryptedFile.exists()) tempEncryptedFile.delete()

                    val hexKey = passphrase.joinToString("") { "%02x".format(it) }
                    net.zetetic.database.sqlcipher.SQLiteDatabase.openOrCreateDatabase(
                        dbFile, ByteArray(0), null, null, null
                    ).use { plaintextDb ->
                        val checkpoint = plaintextDb.rawQuery("PRAGMA wal_checkpoint(TRUNCATE);", null)
                        try {
                            if (!checkpoint.moveToFirst() || checkpoint.getInt(0) != 0) {
                                throw java.io.IOException("Could not checkpoint legacy database WAL before encryption")
                            }
                        } finally {
                            checkpoint.close()
                        }
                        plaintextDb.execSQL("ATTACH DATABASE '${tempEncryptedFile.absolutePath}' AS encrypted KEY \"x'$hexKey'\";")
                        plaintextDb.rawQuery("SELECT sqlcipher_export('encrypted');", null).use { it.moveToFirst() }
                        plaintextDb.execSQL("DETACH DATABASE encrypted;")
                    }

                    // Reopen encrypted temp DB using the intended key and verify
                    val encryptedDb = net.zetetic.database.sqlcipher.SQLiteDatabase.openOrCreateDatabase(
                        tempEncryptedFile, passphrase, null, null, null
                    )
                    try {
                        val cursor = encryptedDb.rawQuery("PRAGMA integrity_check;", null)
                        var integrityOk = false
                        if (cursor.moveToFirst()) {
                            val res = cursor.getString(0)
                            integrityOk = res.equals("ok", ignoreCase = true)
                        }
                        cursor.close()
                        if (!integrityOk) {
                            throw SecurityException("SQLCipher exported database failed PRAGMA integrity_check")
                        }
                        val versionCursor = encryptedDb.rawQuery("PRAGMA user_version;", null)
                        var userVersion = -1
                        if (versionCursor.moveToFirst()) {
                            userVersion = versionCursor.getInt(0)
                        }
                        versionCursor.close()
                        if (userVersion <= 0) {
                            throw SecurityException("Invalid user_version in migrated database")
                        }
                    } finally {
                        encryptedDb.close()
                    }

                    // Sidecar handling
                    val walFile = java.io.File(dbFile.parentFile, "torxone.db-wal")
                    val shmFile = java.io.File(dbFile.parentFile, "torxone.db-shm")
                    val journalFile = java.io.File(dbFile.parentFile, "torxone.db-journal")

                    java.io.FileOutputStream(tempEncryptedFile, true).use { it.fd.sync() }
                    // Replace atomically after verification. Keeping a plaintext backup would
                    // leave a second, unencrypted copy of all account data on the device.
                    java.nio.file.Files.move(
                        tempEncryptedFile.toPath(),
                        dbFile.toPath(),
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING
                    )
                    if (walFile.exists() && !walFile.delete()) throw java.io.IOException("Failed to remove legacy WAL sidecar")
                    if (shmFile.exists() && !shmFile.delete()) throw java.io.IOException("Failed to remove legacy SHM sidecar")
                    if (journalFile.exists() && !journalFile.delete()) throw java.io.IOException("Failed to remove legacy journal sidecar")
                    android.util.Log.i("TorXDatabase", "Plaintext SQLite database successfully migrated to encrypted SQLCipher.")
                } catch (e: Exception) {
                    android.util.Log.e("TorXDatabase", "Failed to migrate plaintext database to SQLCipher")
                    throw SecurityException("Database encryption migration failed closed to prevent data compromise or corruption", e)
                }
            }
        }
    }
}

/**
 * Provides the hardware Keystore-backed database encryption passphrase.
 *
 * Uses EncryptedSharedPreferences backed by Android Keystore MasterKey (AES-256-GCM)
 * to persist a 256-bit cryptographic passphrase for SQLCipher.
 */
class DatabasePassphraseProvider(
    private val context: Context,
    private val securityRepository: com.torxone.app.security.SecurityRepository,
    val allowInsecureFallback: Boolean = false
) {
    fun getOrCreatePassphrase(): ByteArray {
        val prefs = try {
            val masterKey = androidx.security.crypto.MasterKey.Builder(context)
                .setKeyScheme(androidx.security.crypto.MasterKey.KeyScheme.AES256_GCM)
                .build()

            androidx.security.crypto.EncryptedSharedPreferences.create(
                context,
                "torx_db_secure_prefs",
                masterKey,
                androidx.security.crypto.EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                androidx.security.crypto.EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (e: Exception) {
            if (allowInsecureFallback) {
                context.getSharedPreferences("torx_db_fallback_prefs", Context.MODE_PRIVATE)
            } else {
                throw SecurityException("Database hardware Keystore initialization failed. Plaintext fallback rejected.", e)
            }
        }

        val existingBase64 = prefs.getString("db_passphrase", null)
        if (existingBase64 != null) {
            val stored = java.util.Base64.getDecoder().decode(existingBase64)
            val format = prefs.getInt(
                "db_passphrase_crypto_format",
                com.torxone.app.security.VersionedSecurityRepository.FORMAT_V1_RAW
            )
            val passphrase = securityRepository.reveal(
                com.torxone.app.security.ProtectedSecret(format, stored),
                com.torxone.app.security.SecretPurpose.DATABASE_PASSPHRASE
            )
            if (format != securityRepository.currentCryptoFormatVersion) {
                persistPassphrase(prefs, passphrase)
            }
            return passphrase
        }

        val newPassphrase = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        persistPassphrase(prefs, newPassphrase)
        return newPassphrase
    }

    private fun persistPassphrase(prefs: android.content.SharedPreferences, passphrase: ByteArray) {
        val protected = securityRepository.protect(
            passphrase,
            com.torxone.app.security.SecretPurpose.DATABASE_PASSPHRASE
        )
        val committed = prefs.edit()
            .putString("db_passphrase", java.util.Base64.getEncoder().encodeToString(protected.bytes))
            .putInt("db_passphrase_crypto_format", protected.cryptoFormatVersion)
            .commit()
        if (!committed) {
            throw SecurityException("Failed to durably commit database encryption passphrase to Keystore-backed storage")
        }
    }
}
