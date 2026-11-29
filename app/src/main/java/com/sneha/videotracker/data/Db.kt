package com.sneha.videotracker.data

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "networks")
data class NetworkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    /** http(s) URL or file:// URI of a picked image */
    val logoUrl: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "sources", indices = [Index(value = ["fetchUrl"], unique = true)])
data class SourceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val inputUrl: String,
    val fetchUrl: String,
    val type: String,
    val name: String,
    val addedAt: Long,
    val lastRefreshedAt: Long? = null,
    val lastError: String? = null,
    /** Network this source is grouped into (cleared in code when the network is deleted). */
    val networkId: Long? = null,
)

@Entity(
    tableName = "videos",
    primaryKeys = ["sourceId", "videoKey"],
    foreignKeys = [ForeignKey(SourceEntity::class, ["id"], ["sourceId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("sortTime")],
)
data class VideoEntity(
    val sourceId: Long,
    val videoKey: String,
    val title: String,
    val link: String,
    val thumbnail: String?,
    val publishedAt: Long?,
    val firstSeenAt: Long,
    /** publishedAt when known, else when we first saw it. Used for newest-first ordering. */
    val sortTime: Long,
    val isNew: Boolean,
    @ColumnInfo(defaultValue = "0") val isFavorite: Boolean = false,
)

data class VideoWithSource(
    @Embedded val video: VideoEntity,
    val sourceName: String,
    val networkId: Long?,
    val networkName: String?,
)

private const val VIDEO_SELECT = """SELECT v.*, s.name AS sourceName, s.networkId AS networkId, n.name AS networkName
    FROM videos v JOIN sources s ON s.id = v.sourceId LEFT JOIN networks n ON n.id = s.networkId"""

@Dao
interface TrackerDao {
    @Query("SELECT * FROM sources ORDER BY name COLLATE NOCASE")
    fun observeSources(): Flow<List<SourceEntity>>

    @Query("SELECT * FROM sources")
    suspend fun allSources(): List<SourceEntity>

    @Query("SELECT * FROM sources WHERE fetchUrl = :fetchUrl LIMIT 1")
    suspend fun sourceByFetchUrl(fetchUrl: String): SourceEntity?

    @Insert
    suspend fun insertSource(s: SourceEntity): Long

    @Update
    suspend fun updateSource(s: SourceEntity)

    @Query("UPDATE sources SET networkId = :networkId WHERE id = :sourceId")
    suspend fun setSourceNetwork(sourceId: Long, networkId: Long?)

    @Query("DELETE FROM sources WHERE id = :id")
    suspend fun deleteSource(id: Long)

    @Query("$VIDEO_SELECT ORDER BY v.sortTime DESC LIMIT 2000")
    fun observeVideos(): Flow<List<VideoWithSource>>

    @Query("$VIDEO_SELECT WHERE v.isFavorite = 1 ORDER BY v.sortTime DESC")
    fun observeFavorites(): Flow<List<VideoWithSource>>

    @Query("$VIDEO_SELECT WHERE v.sourceId = :sourceId AND v.videoKey = :key")
    fun observeVideo(sourceId: Long, key: String): Flow<VideoWithSource?>

    @Query("UPDATE videos SET isFavorite = NOT isFavorite WHERE sourceId = :sourceId AND videoKey = :key")
    suspend fun toggleFavorite(sourceId: Long, key: String)

    /** Returns the row id per video, or -1 for ones we already had. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertVideos(v: List<VideoEntity>): List<Long>

    /** Keeps titles and (often signed, expiring) thumbnail URLs current for videos we already have. */
    @Query("UPDATE videos SET title = :title, thumbnail = COALESCE(:thumbnail, thumbnail) WHERE sourceId = :sourceId AND videoKey = :key")
    suspend fun updateVideoMeta(sourceId: Long, key: String, title: String, thumbnail: String?)

    @Query("UPDATE videos SET isNew = 0 WHERE isNew = 1")
    suspend fun clearNew()

    @Query("SELECT thumbnail FROM videos WHERE sourceId IN (SELECT id FROM sources WHERE networkId = :networkId) AND thumbnail IS NOT NULL ORDER BY sortTime DESC LIMIT 24")
    suspend fun networkThumbnails(networkId: Long): List<String>

    // Networks
    @Query("SELECT * FROM networks ORDER BY name COLLATE NOCASE")
    fun observeNetworks(): Flow<List<NetworkEntity>>

    @Insert
    suspend fun insertNetwork(n: NetworkEntity): Long

    @Update
    suspend fun updateNetwork(n: NetworkEntity)

    @Query("UPDATE sources SET networkId = NULL WHERE networkId = :id")
    suspend fun ungroupNetwork(id: Long)

    @Query("DELETE FROM networks WHERE id = :id")
    suspend fun deleteNetworkRow(id: Long)
}

@Database(entities = [SourceEntity::class, VideoEntity::class, NetworkEntity::class], version = 2, exportSchema = false)
abstract class TrackerDb : RoomDatabase() {
    abstract fun dao(): TrackerDao

    companion object {
        /** v1 -> v2: networks, source grouping, favourites. Keeps every existing source and video. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `networks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `logoUrl` TEXT, `createdAt` INTEGER NOT NULL)")
                db.execSQL("ALTER TABLE `sources` ADD COLUMN `networkId` INTEGER")
                db.execSQL("ALTER TABLE `videos` ADD COLUMN `isFavorite` INTEGER NOT NULL DEFAULT 0")
            }
        }

        fun create(context: Context) =
            Room.databaseBuilder(context, TrackerDb::class.java, "tracker.db").addMigrations(MIGRATION_1_2).build()
    }
}
