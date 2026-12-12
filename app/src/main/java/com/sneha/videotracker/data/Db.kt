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
    /** Cursor for the next older page ("load more"); null = not known yet, "END" = no more pages. */
    val nextCursor: String? = null,
    /** Studio names (comma-separated) to keep for this source; null/blank = every studio. Matched case-insensitively, "contains". */
    val studioFilter: String? = null,
) {
    val studioTerms: List<String> get() = studioTerms(studioFilter)
}

fun studioTerms(filter: String?): List<String> =
    filter.orEmpty().split(',', '\n', ';').map { it.trim().lowercase() }.filter { it.isNotEmpty() }

/** True when [studio] matches one of [terms] (or there are no terms). Unknown studio never matches a filter. */
fun studioMatches(studio: String?, terms: List<String>): Boolean =
    terms.isEmpty() || (studio != null && studio.lowercase().let { s -> terms.any { it in s } })

@Entity(tableName = "downloads")
data class DownloadEntity(
    /** DownloadManager id */
    @PrimaryKey val id: Long,
    val sourceId: Long?,
    val videoKey: String?,
    val title: String,
    val thumbnail: String?,
    val url: String,
    val createdAt: Long,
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
    @ColumnInfo(defaultValue = "0") val isWatched: Boolean = false,
    @ColumnInfo(defaultValue = "0") val watchLater: Boolean = false,
    /** Comma-separated, from the listing or the details page; used by search. */
    val performers: String? = null,
    val tags: String? = null,
    val studio: String? = null,
    /** v5: image-board posts. "image" | "gif" | "video", null = ordinary video page. */
    val mediaType: String? = null,
    val mediaUrl: String? = null,
    val fileUrl: String? = null,
    val info: String? = null,
    val aspect: Float? = null,
) {
    val isPicture: Boolean get() = mediaType == "image" || mediaType == "gif"
}

data class KeyStudio(val videoKey: String, val studio: String)

data class DownloadKey(val sourceId: Long, val videoKey: String)

data class StudioCount(val studio: String, val count: Int)

data class VideoWithSource(
    @Embedded val video: VideoEntity,
    val sourceName: String,
    val networkId: Long?,
    val networkName: String?,
    val studioFilter: String? = null,
) {
    /** Whether the source's studio filter lets this video through. */
    val passesStudioFilter: Boolean get() = studioMatches(video.studio, studioTerms(studioFilter))
}

/** Where playback stopped, per video (page URL or stream URL), so it resumes there next time. */
@Entity(tableName = "positions")
data class PositionEntity(@PrimaryKey val key: String, val positionMs: Long, val durationMs: Long, val updatedAt: Long)

/** "Generate subs" queue: one row per video (key = the video page link). */
@Entity(tableName = "subjobs")
data class SubJobEntity(
    @PrimaryKey val key: String,
    val sourceId: Long,
    val videoKey: String,
    val title: String,
    val thumbnail: String?,
    /** QUEUED, RUNNING, READY, FAILED, CANCELLED */
    val state: String,
    /** "local:SMALL_Q5" or "groq" */
    val engine: String,
    val translate: Boolean,
    val stage: String = "",
    val chunksDone: Int = 0,
    val chunksTotal: Int = 0,
    val durationMs: Long = 0,
    val language: String? = null,
    val error: String? = null,
    val etaMs: Long = 0,
    val createdAt: Long,
    val updatedAt: Long,
)

/** Generated subtitle lines, written chunk by chunk so a killed job resumes where it stopped. */
@Entity(tableName = "subcues", indices = [Index("jobKey")])
data class SubCueEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val jobKey: String,
    val chunk: Int,
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

private const val VIDEO_SELECT = """SELECT v.*, s.name AS sourceName, s.networkId AS networkId, n.name AS networkName, s.studioFilter AS studioFilter
    FROM videos v JOIN sources s ON s.id = v.sourceId LEFT JOIN networks n ON n.id = s.networkId"""

@Dao
interface TrackerDao {
    @Query("SELECT * FROM subjobs ORDER BY createdAt DESC")
    fun observeSubJobs(): Flow<List<SubJobEntity>>
    @Query("SELECT * FROM subjobs WHERE `key` = :key")
    suspend fun subJob(key: String): SubJobEntity?
    @Query("SELECT * FROM subjobs WHERE state IN ('RUNNING','QUEUED') ORDER BY CASE state WHEN 'RUNNING' THEN 0 ELSE 1 END, createdAt LIMIT 1")
    suspend fun nextSubJob(): SubJobEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSubJob(j: SubJobEntity)
    @Query("DELETE FROM subjobs WHERE `key` = :key")
    suspend fun deleteSubJob(key: String)
    @Query("SELECT * FROM subcues WHERE jobKey = :key ORDER BY startMs")
    suspend fun subCues(key: String): List<SubCueEntity>
    @Insert
    suspend fun insertSubCues(c: List<SubCueEntity>)
    @Query("DELETE FROM subcues WHERE jobKey = :key")
    suspend fun deleteSubCues(key: String)
    @Query("DELETE FROM subcues WHERE jobKey = :key AND chunk >= :fromChunk")
    suspend fun deleteSubCuesFrom(key: String, fromChunk: Int)

    @Query("SELECT * FROM positions WHERE `key` = :key")
    suspend fun position(key: String): PositionEntity?
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun savePosition(p: PositionEntity)
    @Query("DELETE FROM positions WHERE `key` = :key")
    suspend fun clearPosition(key: String)
    @Query("DELETE FROM positions WHERE `key` NOT IN (SELECT `key` FROM positions ORDER BY updatedAt DESC LIMIT :keep)")
    suspend fun trimPositions(keep: Int = 2000)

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

    @Query("$VIDEO_SELECT ORDER BY v.sortTime DESC")
    fun observeVideos(): Flow<List<VideoWithSource>>

    @Query("$VIDEO_SELECT WHERE v.isFavorite = 1 ORDER BY v.sortTime DESC")
    fun observeFavorites(): Flow<List<VideoWithSource>>

    @Query("$VIDEO_SELECT WHERE v.sourceId = :sourceId AND v.videoKey = :key")
    fun observeVideo(sourceId: Long, key: String): Flow<VideoWithSource?>

    @Query("UPDATE videos SET isWatched = :watched WHERE sourceId = :sourceId AND videoKey = :key")
    suspend fun setWatched(sourceId: Long, key: String, watched: Boolean)

    @Query("UPDATE videos SET watchLater = NOT watchLater WHERE sourceId = :sourceId AND videoKey = :key")
    suspend fun toggleWatchLater(sourceId: Long, key: String)

    @Query("UPDATE videos SET performers = COALESCE(:performers, performers), tags = COALESCE(:tags, tags) WHERE sourceId = :sourceId AND videoKey = :key")
    suspend fun setPeopleAndTags(sourceId: Long, key: String, performers: String?, tags: String?)

    /** Fills in the real date from the details page for videos whose listing had none. */
    @Query("UPDATE videos SET publishedAt = :t, sortTime = :t WHERE sourceId = :sourceId AND videoKey = :key AND publishedAt IS NULL")
    suspend fun setPublishedIfMissing(sourceId: Long, key: String, t: Long)

    @Query("UPDATE videos SET studio = :studio WHERE sourceId = :sourceId AND videoKey = :key")
    suspend fun setStudio(sourceId: Long, key: String, studio: String)

    @Query("UPDATE videos SET studio = :studio WHERE sourceId = :sourceId AND videoKey = :key AND studio IS NULL")
    suspend fun setStudioIfMissing(sourceId: Long, key: String, studio: String)

    @Query("SELECT videoKey, studio FROM videos WHERE sourceId = :sourceId AND studio IS NOT NULL")
    suspend fun knownStudios(sourceId: Long): List<KeyStudio>

    @Query("SELECT studio, COUNT(*) AS count FROM videos WHERE sourceId = :sourceId AND studio IS NOT NULL GROUP BY studio ORDER BY count DESC, studio COLLATE NOCASE")
    fun observeStudios(sourceId: Long): Flow<List<StudioCount>>

    @Query("UPDATE sources SET studioFilter = :filter WHERE id = :sourceId")
    suspend fun setStudioFilter(sourceId: Long, filter: String?)

    @Query("SELECT MIN(sortTime) FROM videos WHERE sourceId = :sourceId")
    suspend fun oldestSortTime(sourceId: Long): Long?

    @Query("UPDATE sources SET nextCursor = :cursor WHERE id = :sourceId")
    suspend fun setCursor(sourceId: Long, cursor: String?)

    @Query("SELECT * FROM downloads ORDER BY createdAt DESC")
    fun observeDownloads(): Flow<List<DownloadEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDownload(d: DownloadEntity)

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun deleteDownload(id: Long)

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

    @Query("UPDATE videos SET isNew = 0 WHERE isNew = 1 AND sourceId IN (:sourceIds)")
    suspend fun clearNewForSources(sourceIds: List<Long>)

    @Query("SELECT thumbnail FROM videos WHERE sourceId IN (SELECT id FROM sources WHERE networkId = :networkId) AND thumbnail IS NOT NULL ORDER BY sortTime DESC LIMIT 24")
    suspend fun networkThumbnails(networkId: Long): List<String>

    // Networks
    @Query("SELECT * FROM networks ORDER BY name COLLATE NOCASE")
    fun observeNetworks(): Flow<List<NetworkEntity>>

    @Insert
    suspend fun insertNetwork(n: NetworkEntity): Long

    @Query("SELECT * FROM networks")
    suspend fun allNetworks(): List<NetworkEntity>

    // ---- Backup ----
    @Query("SELECT COUNT(*) FROM videos")
    suspend fun videoCount(): Int

    @Query("SELECT sourceId, videoKey FROM downloads WHERE sourceId IS NOT NULL AND videoKey IS NOT NULL")
    suspend fun downloadKeys(): List<DownloadKey>

    @Query("DELETE FROM videos WHERE sourceId = :sourceId AND videoKey IN (:keys)")
    suspend fun deleteVideos(sourceId: Long, keys: List<String>)

    @Query("SELECT * FROM videos")
    suspend fun allVideos(): List<VideoEntity>

    @Query("DELETE FROM videos")
    suspend fun deleteAllVideos()

    @Query("DELETE FROM sources")
    suspend fun deleteAllSources()

    @Query("DELETE FROM networks")
    suspend fun deleteAllNetworks()

    /** Merge-import: keep the union of the flags and fill in what we didn't know. */
    @Query("""UPDATE videos SET isFavorite = (isFavorite OR :fav), isWatched = (isWatched OR :watched), watchLater = (watchLater OR :later),
        isNew = (isNew OR :isNew), studio = COALESCE(studio, :studio), performers = COALESCE(performers, :performers), tags = COALESCE(tags, :tags),
        publishedAt = COALESCE(publishedAt, :publishedAt) WHERE sourceId = :sourceId AND videoKey = :key""")
    suspend fun mergeVideoFlags(sourceId: Long, key: String, fav: Boolean, watched: Boolean, later: Boolean, isNew: Boolean,
                                studio: String?, performers: String?, tags: String?, publishedAt: Long?)

    @Update
    suspend fun updateNetwork(n: NetworkEntity)

    @Query("UPDATE sources SET networkId = NULL WHERE networkId = :id")
    suspend fun ungroupNetwork(id: Long)

    @Query("DELETE FROM networks WHERE id = :id")
    suspend fun deleteNetworkRow(id: Long)
}

@Database(entities = [SourceEntity::class, VideoEntity::class, NetworkEntity::class, DownloadEntity::class, PositionEntity::class, SubJobEntity::class, SubCueEntity::class], version = 7, exportSchema = false)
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

        /** v2 -> v3: watched / watch later, searchable people & tags, paging cursor, downloads. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `videos` ADD COLUMN `isWatched` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `videos` ADD COLUMN `watchLater` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `videos` ADD COLUMN `performers` TEXT")
                db.execSQL("ALTER TABLE `videos` ADD COLUMN `tags` TEXT")
                db.execSQL("ALTER TABLE `sources` ADD COLUMN `nextCursor` TEXT")
                db.execSQL("CREATE TABLE IF NOT EXISTS `downloads` (`id` INTEGER NOT NULL, `sourceId` INTEGER, `videoKey` TEXT, `title` TEXT NOT NULL, `thumbnail` TEXT, `url` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))")
            }
        }

        /** v3 -> v4: studio per video and per-source studio filter. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `videos` ADD COLUMN `studio` TEXT")
                db.execSQL("ALTER TABLE `sources` ADD COLUMN `studioFilter` TEXT")
            }
        }

        /** v4 -> v5: image-board posts (media type, picture / original file URLs, info line, aspect ratio). */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `videos` ADD COLUMN `mediaType` TEXT")
                db.execSQL("ALTER TABLE `videos` ADD COLUMN `mediaUrl` TEXT")
                db.execSQL("ALTER TABLE `videos` ADD COLUMN `fileUrl` TEXT")
                db.execSQL("ALTER TABLE `videos` ADD COLUMN `info` TEXT")
                db.execSQL("ALTER TABLE `videos` ADD COLUMN `aspect` REAL")
            }
        }

        /** v5 -> v6: resume position per video. */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `positions` (`key` TEXT NOT NULL, `positionMs` INTEGER NOT NULL, `durationMs` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`key`))")
            }
        }

        /** v6 -> v7: subtitle generation queue and its cues. */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `subjobs` (`key` TEXT NOT NULL, `sourceId` INTEGER NOT NULL, `videoKey` TEXT NOT NULL, `title` TEXT NOT NULL, `thumbnail` TEXT, `state` TEXT NOT NULL, `engine` TEXT NOT NULL, `translate` INTEGER NOT NULL, `stage` TEXT NOT NULL, `chunksDone` INTEGER NOT NULL, `chunksTotal` INTEGER NOT NULL, `durationMs` INTEGER NOT NULL, `language` TEXT, `error` TEXT, `etaMs` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`key`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `subcues` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `jobKey` TEXT NOT NULL, `chunk` INTEGER NOT NULL, `startMs` INTEGER NOT NULL, `endMs` INTEGER NOT NULL, `text` TEXT NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_subcues_jobKey` ON `subcues` (`jobKey`)")
            }
        }

        fun create(context: Context) =
            Room.databaseBuilder(context, TrackerDb::class.java, "tracker.db").addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7).build()
    }
}
