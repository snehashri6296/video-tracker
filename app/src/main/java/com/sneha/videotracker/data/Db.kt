package com.sneha.videotracker.data

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.flow.Flow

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
)

data class VideoWithSource(
    @Embedded val video: VideoEntity,
    val sourceName: String,
)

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

    @Query("DELETE FROM sources WHERE id = :id")
    suspend fun deleteSource(id: Long)

    @Query(
        """SELECT v.*, s.name AS sourceName FROM videos v JOIN sources s ON s.id = v.sourceId
           ORDER BY v.sortTime DESC LIMIT 1000"""
    )
    fun observeVideos(): Flow<List<VideoWithSource>>

    /** Returns the row id per video, or -1 for ones we already had. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertVideos(v: List<VideoEntity>): List<Long>

    /** Keeps titles and (often signed, expiring) thumbnail URLs current for videos we already have. */
    @Query("UPDATE videos SET title = :title, thumbnail = COALESCE(:thumbnail, thumbnail) WHERE sourceId = :sourceId AND videoKey = :key")
    suspend fun updateVideoMeta(sourceId: Long, key: String, title: String, thumbnail: String?)

    @Query("UPDATE videos SET isNew = 0 WHERE isNew = 1")
    suspend fun clearNew()
}

@Database(entities = [SourceEntity::class, VideoEntity::class], version = 1, exportSchema = false)
abstract class TrackerDb : RoomDatabase() {
    abstract fun dao(): TrackerDao

    companion object {
        fun create(context: Context) =
            Room.databaseBuilder(context, TrackerDb::class.java, "tracker.db").build()
    }
}
