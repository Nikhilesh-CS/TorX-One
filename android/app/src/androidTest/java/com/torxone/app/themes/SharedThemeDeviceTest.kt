package com.torxone.app.themes

import android.graphics.Bitmap
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.torxone.app.connection.Connection
import com.torxone.app.data.TorXDatabase
import com.torxone.app.data.entity.*
import com.torxone.app.incoming.ActiveConversationTracker
import com.torxone.app.incoming.ChatReceiver
import com.torxone.app.protocol.*
import com.torxone.app.ui.appearance.ChatAppearance
import com.torxone.app.ui.appearance.WallpaperAssetStorage
import java.io.File
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SharedThemeDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val connection = Connection(relationshipId = "theme-test-rel", sendQueueId = "send", recvQueueId = "receive")
    private suspend fun seed(db: TorXDatabase) {
        db.conversationDao().upsert(ConversationEntity("receiver-local", title = "Synthetic peer"))
        db.contactDao().upsert(ContactEntity("contact", connection.relationshipId, "Synthetic peer", signingPublicKey = ByteArray(32),
            conversationId = "receiver-local", remoteIdentityId = "alice"))
    }
    private fun receiver(db: TorXDatabase) = SharedThemeReceiver(db, ChatReceiver(db.messageDao(), db.conversationDao(),
        ActiveConversationTracker(), contactDao = db.contactDao()))
    private fun envelope(revision: Long, id: String = UUID.randomUUID().toString()) = SecureEnvelope(
        logicalMessageId = id, conversationId = "untrusted-sender-local-chat", senderIdentity = "alice", recipientBinding = "bob",
        messageType = MessageType.CHAT_THEME, timestamp = System.currentTimeMillis(), directionSequence = revision,
        payload = SharedThemePolicy.encode(SharedThemeChange(revision = revision, appearance = ChatAppearance(preset = "OCEAN"))))

    @Test fun authenticatedThemeUsesLocalChatAndReplayDoesNotDuplicateNotice() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, TorXDatabase::class.java).build()
        try {
            seed(db); val handler = receiver(db); val first = envelope(1)
            db.withTransaction { assertEquals(first.logicalMessageId, handler.receive(connection, first)) }
            assertNotNull(db.sharedChatThemeDao().get("receiver-local"))
            assertNull(db.sharedChatThemeDao().get("untrusted-sender-local-chat"))
            assertEquals(MessageType.CHAT_THEME.name, db.messageDao().getById(first.logicalMessageId)?.type)
            assertEquals(1, db.conversationDao().getById("receiver-local")?.unreadCount)
            db.withTransaction { assertNull(handler.receive(connection, first)) }
            assertEquals(1, db.conversationDao().getById("receiver-local")?.unreadCount)
            val newer = envelope(2); db.withTransaction { handler.receive(connection, newer) }
            val stale = envelope(1); db.withTransaction { assertNull(handler.receive(connection, stale)) }
            assertEquals(newer.logicalMessageId, db.sharedChatThemeDao().get("receiver-local")?.eventId)
            assertNull(db.messageDao().getById(stale.logicalMessageId))
        } finally { db.close() }
    }
    @Test fun invalidPeerAndTransactionRollbackCannotChangeSharedState() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, TorXDatabase::class.java).build()
        try {
            seed(db); val handler = receiver(db); val event = envelope(1)
            assertTrue(runCatching { db.withTransaction { handler.receive(connection, event.copy(senderIdentity = "mallory")) } }.isFailure)
            assertNull(db.sharedChatThemeDao().get("receiver-local"))
            assertTrue(runCatching { db.withTransaction { handler.receive(connection, event); error("Simulated commit failure") } }.isFailure)
            assertNull(db.sharedChatThemeDao().get("receiver-local")); assertNull(db.messageDao().getById(event.logicalMessageId))
            assertEquals(0, db.conversationDao().getById("receiver-local")?.unreadCount)
        } finally { db.close() }
    }
    @Test fun migrationTwentyToTwentyOnePreservesExistingChats() = runBlocking {
        val name = "theme-migration-${UUID.randomUUID()}.db"
        fun open(migrate: Boolean): TorXDatabase {
            val builder = Room.databaseBuilder(context, TorXDatabase::class.java, name)
            if (migrate) builder.addMigrations(TorXDatabase.MIGRATION_20_21, TorXDatabase.MIGRATION_21_22)
            return builder.build()
        }
        try {
            open(false).let { db -> try { seed(db) } finally { db.close() } }
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { raw ->
                raw.execSQL("DROP TABLE shared_chat_theme")
                raw.execSQL("DROP TABLE incoming_notifications")
                raw.execSQL("CREATE TABLE old_processed (envelope_id TEXT NOT NULL PRIMARY KEY, logical_message_id TEXT NOT NULL, processed_at INTEGER NOT NULL)")
                raw.execSQL("INSERT INTO old_processed SELECT envelope_id, logical_message_id, processed_at FROM processed_envelopes")
                raw.execSQL("DROP TABLE processed_envelopes")
                raw.execSQL("ALTER TABLE old_processed RENAME TO processed_envelopes")
                raw.execSQL("CREATE INDEX index_processed_envelopes_logical_message_id ON processed_envelopes(logical_message_id)")
                raw.version = 20
            }
            open(true).let { db -> try {
                assertNotNull(db.conversationDao().getById("receiver-local"))
                assertEquals("alice", db.contactDao().getById("contact")?.remoteIdentityId)
                assertNull(db.sharedChatThemeDao().get("receiver-local"))
            } finally { db.close() } }
        } finally { context.deleteDatabase(name) }
    }
    @Test fun receivedWallpaperIsHashVerifiedAndCopiedWithoutRecompression() = runBlocking {
        val file = File.createTempFile("theme-fixture", ".jpg", context.cacheDir)
        val assets = WallpaperAssetStorage(context)
        var received: String? = null
        try {
            val bitmap = Bitmap.createBitmap(128, 512, Bitmap.Config.ARGB_8888)
            val bytes = try { ByteArrayOutputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.JPEG, 91, out); out.toByteArray() } }
                finally { bitmap.recycle() }
            file.writeBytes(bytes)
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            assertTrue(runCatching { assets.importReceived(file, "0".repeat(64)) }.isFailure)
            received = assets.importReceived(file, hash)
            assertArrayEquals(bytes, assets.resolve(received)!!.readBytes())
            file.writeBytes("Not a JPEG".toByteArray())
            val badHash = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
            assertTrue(runCatching { assets.importReceived(file, badHash) }.isFailure)
        } finally { received?.let { assets.resolve(it)?.delete() }; file.delete() }
    }
}
