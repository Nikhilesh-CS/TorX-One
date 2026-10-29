package com.torxone.app.themes

import androidx.room.*
import com.torxone.app.ui.appearance.ChatAppearance
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class SharedThemeChange(val version: Int = 1, val revision: Long,
    val appearance: ChatAppearance, val wallpaperMessageId: String? = null, val wallpaperSha256: String? = null)

object SharedThemePolicy {
    const val WALLPAPER_PURPOSE = "CHAT_WALLPAPER"
    const val WALLPAPER_MESSAGE_TYPE = "CHAT_WALLPAPER_ASSET"
    const val MAX_WALLPAPER_BYTES = 4 * 1024 * 1024
    val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    fun validate(value: SharedThemeChange): SharedThemeChange {
        require(value.version == 1 && value.revision in 1..1_000_000_000_000_000L)
        require(value.appearance.version == 1 && value.appearance.wallpaperAssetId == null)
        require(value.appearance == value.appearance.normalized()) { "Invalid shared theme" }
        if (value.appearance.wallpaperType == "PHOTO") {
            require(value.wallpaperMessageId?.matches(Regex("[a-f0-9-]{36}")) == true)
            require(value.wallpaperSha256?.matches(Regex("[a-f0-9]{64}")) == true)
        } else require(value.wallpaperMessageId == null && value.wallpaperSha256 == null)
        return value
    }
    fun encode(value: SharedThemeChange): ByteArray = json.encodeToString(validate(value)).toByteArray().also { require(it.size <= 8192) }
    fun decode(bytes: ByteArray): SharedThemeChange {
        require(bytes.size in 1..8192)
        return validate(json.decodeFromString<SharedThemeChange>(bytes.toString(Charsets.UTF_8)))
    }
    fun wins(revision: Long, author: String, eventId: String, old: SharedChatThemeEntity?): Boolean =
        old == null || compareValuesBy(Triple(revision, author, eventId), Triple(old.revision, old.authorId, old.eventId),
            { it.first }, { it.second }, { it.third }) > 0
}

@Entity(tableName = "shared_chat_theme")
data class SharedChatThemeEntity(@PrimaryKey val conversationId: String, val revision: Long,
    val authorId: String, val eventId: String, val payload: String, val wallpaperMessageId: String?,
    val wallpaperSha256: String?, val localWallpaperAssetId: String?, val updatedAt: Long,
    @ColumnInfo(defaultValue = "0") val wallpaperRejected: Boolean = false)

@Dao
interface SharedChatThemeDao {
    @Query("SELECT * FROM shared_chat_theme WHERE conversationId = :id") suspend fun get(id: String): SharedChatThemeEntity?
    @Query("SELECT * FROM shared_chat_theme WHERE conversationId = :id") fun observe(id: String): Flow<SharedChatThemeEntity?>
    @Upsert suspend fun save(value: SharedChatThemeEntity)
    @Query("UPDATE shared_chat_theme SET localWallpaperAssetId = :asset WHERE conversationId = :id AND eventId = :event")
    suspend fun setLocalWallpaper(id: String, event: String, asset: String): Int
    @Query("UPDATE shared_chat_theme SET wallpaperRejected = 1 WHERE conversationId = :id AND eventId = :event")
    suspend fun rejectWallpaper(id: String, event: String): Int
    @Query("SELECT localWallpaperAssetId FROM shared_chat_theme WHERE localWallpaperAssetId IS NOT NULL") suspend fun assetReferences(): List<String>
    @Query("SELECT t.* FROM shared_chat_theme t LEFT JOIN messages m ON m.logical_message_id = t.wallpaperMessageId WHERE t.wallpaperRejected = 0 AND t.wallpaperMessageId IS NOT NULL AND (t.localWallpaperAssetId IS NULL OR m.logical_message_id IS NULL) AND (:afterId IS NULL OR t.conversationId > :afterId) ORDER BY t.conversationId LIMIT 16")
    suspend fun pendingWallpapers(afterId: String?): List<SharedChatThemeEntity>
}

object SharedThemeSchema {
    fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) { db.execSQL("""
        CREATE TABLE IF NOT EXISTS shared_chat_theme (conversationId TEXT NOT NULL PRIMARY KEY,
        revision INTEGER NOT NULL, authorId TEXT NOT NULL, eventId TEXT NOT NULL, payload TEXT NOT NULL,
        wallpaperMessageId TEXT, wallpaperSha256 TEXT, localWallpaperAssetId TEXT, updatedAt INTEGER NOT NULL,
        wallpaperRejected INTEGER NOT NULL DEFAULT 0)
    """.trimIndent()) }
}

internal object SharedWallpaperRetryPolicy {
    fun delayMs(attempt: Int): Long {
        require(attempt > 0)
        return minOf(300_000L, 5_000L * (1L shl minOf(attempt - 1, 6)))
    }
}
