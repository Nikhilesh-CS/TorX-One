package com.torxone.app.notifications

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Entity(tableName = "incoming_notifications")
data class IncomingNotification(
    @PrimaryKey val id: String,
    val conversationId: String,
    val groupInvite: Boolean
)

@Dao
interface IncomingNotificationDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun enqueue(event: IncomingNotification)

    @Query("SELECT * FROM incoming_notifications ORDER BY rowid LIMIT 100")
    suspend fun next(): List<IncomingNotification>

    @Query("DELETE FROM incoming_notifications WHERE id = :id")
    suspend fun remove(id: String)
}

class IncomingNotificationQueue(
    private val dao: IncomingNotificationDao,
    private val notifier: TorXNotificationManager,
    private val scope: CoroutineScope
) {
    private val dispatchLock = Mutex()

    suspend fun enqueue(event: IncomingNotification) = dao.enqueue(event)

    fun scheduleDrain() {
        scope.launch {
            try {
                drain()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                android.util.Log.w("IncomingNotifications", "Notification recovery deferred")
            }
        }
    }

    suspend fun drain() = dispatchLock.withLock {
        while (true) {
            val events = dao.next()
            if (events.isEmpty()) break
            for (event in events) {
                try {
                    if (event.groupInvite) notifier.showGroupInvitation(event.conversationId, event.id)
                    else notifier.showCommittedMessage(event.id)
                    dao.remove(event.id)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    android.util.Log.w("IncomingNotifications", "Notification delivery deferred")
                    return@withLock
                }
            }
        }
    }
}
