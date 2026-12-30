package app.snaptok.data

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

object JobStatus {
    const val QUEUED = "Queued"
    const val DOWNLOADING = "Downloading"
    const val SAVING = "Saving"
    const val RETRYING = "Retrying"
    const val SAVED = "Saved"
    const val FAILED = "Failed"
    const val CANCELLED = "Cancelled"
    const val DELETING = "Deleting"
}

@Entity(tableName = "downloads", indices = [
    Index(value = ["requestKey"], unique = true),
    Index(value = ["createdAt"]), Index(value = ["status", "createdAt"]),
    Index(value = ["sourceId", "status"]), Index(value = ["collection"]), Index(value = ["mediaUri"]),
])
data class DownloadJob(
    @PrimaryKey val id: String,
    val url: String,
    val createdAt: Long = System.currentTimeMillis(),
    val title: String = "Video",
    val status: String = JobStatus.QUEUED,
    val progress: Int = 0,
    val attempts: Int = 0,
    val error: String? = null,
    val mediaUri: String? = null,
    @ColumnInfo(defaultValue = "0") val qualityHeight: Int = 0,
    val destinationTreeUri: String? = null,
    @ColumnInfo(defaultValue = "'Gallery · Movies/SnapTok'") val destinationLabel: String = DEFAULT_DESTINATION,
    @ColumnInfo(defaultValue = "''") val requestKey: String = downloadRequestKey(url, DownloadOptions(qualityHeight, destinationTreeUri, destinationLabel)),
    @ColumnInfo(defaultValue = "0") val unmetered: Boolean = false,
    @ColumnInfo(defaultValue = "0") val charging: Boolean = false,
    @ColumnInfo(defaultValue = "1024") val maxSizeMb: Int = 1024,
    @ColumnInfo(defaultValue = "1") val itemIndex: Int = 1,
    @ColumnInfo(defaultValue = "0") val audioOnly: Boolean = false,
    @ColumnInfo(defaultValue = "0") val favourite: Boolean = false,
    @ColumnInfo(defaultValue = "''") val collection: String = "",
    @ColumnInfo(defaultValue = "''") val creator: String = "",
    @ColumnInfo(defaultValue = "''") val caption: String = "",
    @ColumnInfo(defaultValue = "''") val sourceId: String = "",
    @ColumnInfo(defaultValue = "'images'") val photoMode: String = "images",
    @ColumnInfo(defaultValue = "3") val slideSeconds: Int = 3,
    @ColumnInfo(defaultValue = "1") val slideMusic: Boolean = true,
    @ColumnInfo(defaultValue = "'[]'") val outputsJson: String = "[]",
    @ColumnInfo(defaultValue = "'mp4'") val container: String = "mp4",
    @ColumnInfo(defaultValue = "'m4a'") val audioFormat: String = "m4a",
    @ColumnInfo(defaultValue = "'none'") val subfolderMode: String = "none",
    @ColumnInfo(defaultValue = "'id'") val filenameTemplate: String = "id",
    @ColumnInfo(defaultValue = "1") val embedMetadata: Boolean = true,
    @ColumnInfo(defaultValue = "0") val downloadSubtitles: Boolean = false,
    @ColumnInfo(defaultValue = "0") val useCookies: Boolean = false,
    @ColumnInfo(defaultValue = "''") val customArgs: String = "",
    val diagnostic: String? = null,
)

/** Separate from downloads so refreshing lengths does not invalidate every Library card. */
@Entity(tableName = "media_stats")
data class MediaStats(@PrimaryKey val uri: String, val sizeBytes: Long?, val durationMs: Long?, val modified: Long?)

data class JobProgressRow(val id: String, val status: String, val progress: Int)

data class JobOutputProjection(
    val id: String,
    val status: String,
    val mediaUri: String?,
    val outputsJson: String,
    val requestKey: String,
    val audioOnly: Boolean,
    val title: String,
    val container: String,
    val audioFormat: String,
) {
    fun outputs(): List<MediaOutput> = parseMediaOutputs(
        requestKey = requestKey,
        outputsJson = outputsJson,
        mediaUri = mediaUri,
        audioOnly = audioOnly,
        title = title,
        container = container,
        audioFormat = audioFormat,
    )
}

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY createdAt DESC") fun observeAll(): Flow<List<DownloadJob>>
    @Query("SELECT * FROM media_stats") suspend fun mediaStats(): List<MediaStats>
    @Upsert suspend fun storeStats(rows: List<MediaStats>)
    @Query("DELETE FROM media_stats WHERE NOT EXISTS (SELECT 1 FROM downloads WHERE mediaUri = media_stats.uri)")
    suspend fun pruneStats()
    @Query(
        "SELECT id, status, progress FROM downloads " +
            "WHERE status IN ('Queued', 'Downloading', 'Saving', 'Retrying') OR createdAt >= :since " +
            "ORDER BY createdAt DESC LIMIT 25",
    )
    fun observeFloatingSummary(since: Long): Flow<List<JobProgressRow>>
    @Query("SELECT * FROM downloads WHERE id = :id") fun observe(id: String): Flow<DownloadJob?>
    @Query("SELECT * FROM downloads WHERE id = :id") suspend fun get(id: String): DownloadJob?
    @Query("SELECT * FROM downloads WHERE url = :url") suspend fun findUrl(url: String): DownloadJob?
    @Query("SELECT * FROM downloads WHERE requestKey = :key") suspend fun findRequest(key: String): DownloadJob?
    @Query("DELETE FROM downloads WHERE id = :id AND status IN ('Saved', 'Failed', 'Cancelled', 'Deleting') AND (status = 'Saved' OR (mediaUri IS NULL AND outputsJson = '[]'))")
    suspend fun removeFinished(id: String): Int
    @Query("SELECT * FROM downloads") suspend fun all(): List<DownloadJob>
    @Query("SELECT * FROM downloads WHERE status = 'Saved' AND id != :excludeId AND sourceId = :sourceId")
    suspend fun savedBySourceId(excludeId: String, sourceId: String): List<DownloadJob>
    @Query("SELECT id, status, mediaUri, outputsJson, requestKey, audioOnly, title, container, audioFormat FROM downloads WHERE id != :excludeId AND (mediaUri IS NOT NULL OR outputsJson != '[]')")
    suspend fun outputRefsExcept(excludeId: String): List<JobOutputProjection>
    @Query("SELECT id, status, mediaUri, outputsJson, requestKey, audioOnly, title, container, audioFormat FROM downloads WHERE mediaUri IS NOT NULL OR outputsJson != '[]'")
    suspend fun outputRefs(): List<JobOutputProjection>
    @Query("UPDATE downloads SET favourite = :value WHERE id = :id") suspend fun favourite(id: String, value: Boolean)
    @Query("UPDATE downloads SET collection = :value WHERE id = :id") suspend fun collection(id: String, value: String)
    @Query("UPDATE downloads SET collection = :newName WHERE collection = :oldName") suspend fun renameCollection(oldName: String, newName: String): Int
    @Query("UPDATE downloads SET collection = '' WHERE collection = :name") suspend fun clearCollection(name: String): Int
    @Query("UPDATE downloads SET collection = :name WHERE id IN (:ids)") suspend fun setCollectionForIds(ids: List<String>, name: String): Int
    @Query("UPDATE downloads SET favourite = :value WHERE id IN (:ids)") suspend fun setFavouriteForIds(ids: List<String>, value: Boolean): Int
    @Query("UPDATE downloads SET creator = :creator, caption = :caption, sourceId = :sourceId WHERE id = :id")
    suspend fun metadata(id: String, creator: String, caption: String, sourceId: String)
    @Query("UPDATE downloads SET outputsJson = :outputs, mediaUri = CASE WHEN status = 'Saved' THEN mediaUri ELSE NULL END WHERE id = :id") suspend fun outputs(id: String, outputs: String)
    /** Records what is left while an entry's files are deleted. Only a Saved entry has a primary file. */
    @Query("UPDATE downloads SET outputsJson = :outputs, mediaUri = CASE WHEN status = 'Saved' THEN :primary ELSE NULL END WHERE id = :id")
    suspend fun remainingOutputs(id: String, outputs: String, primary: String?)
    @Query("UPDATE downloads SET status = 'Deleting', outputsJson = :outputs WHERE id = :id AND status = 'Saved'")
    suspend fun beginDeletion(id: String, outputs: String): Int
    @Query("UPDATE downloads SET status = 'Saved', outputsJson = :original WHERE id = :id AND status = 'Deleting'")
    suspend fun abortDeletion(id: String, original: String)
    @Query("""UPDATE downloads SET status = 'Failed',
        mediaUri = CASE WHEN requestKey LIKE 'export:%' THEN mediaUri ELSE NULL END,
        error = :message WHERE status = 'Deleting'""")
    suspend fun recoverDeletions(message: String): Int
    @Query("UPDATE downloads SET status = 'Failed', mediaUri = NULL, outputsJson = :outputs, error = :error WHERE id = :id AND status IN ('Deleting', 'Failed', 'Cancelled')")
    suspend fun deleteInterrupted(id: String, outputs: String, error: String): Int
    @Query("UPDATE downloads SET status = 'Queued', mediaUri = NULL, progress = 0, attempts = 0 WHERE id = :id AND status = 'Saved'") suspend fun missing(id: String): Int
    // A new submission may match an older request key. Plain Retry never changes the saved options.
    suspend fun requestOptions(id: String, options: DownloadOptions) = updateRequestOptions(
        id, options.unmetered, options.charging, options.maxSizeMb, options.subfolderMode,
        options.filenameTemplate, options.embedMetadata, options.destinationLabel,
    )

    @Query("""
        UPDATE downloads SET unmetered = :unmetered, charging = :charging, maxSizeMb = :limit,
            subfolderMode = :folder, filenameTemplate = :template, embedMetadata = :metadata, destinationLabel = :label
        WHERE id = :id AND status IN ('Failed', 'Cancelled', 'Saved')
    """)
    suspend fun updateRequestOptions(
        id: String, unmetered: Boolean, charging: Boolean, limit: Int, folder: String,
        template: String, metadata: Boolean, label: String,
    )
    @Query("UPDATE downloads SET status = 'Queued', error = NULL WHERE id = :id AND status = 'Downloading'")
    suspend fun interrupted(id: String)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(job: DownloadJob): Long
    @Query("SELECT * FROM downloads WHERE status IN ('Queued', 'Downloading', 'Saving', 'Retrying') ORDER BY createdAt")
    suspend fun incomplete(): List<DownloadJob>
    @Query("UPDATE downloads SET status = 'Downloading', error = NULL, diagnostic = NULL, progress = 0, attempts = :attempt WHERE id = :id AND status IN ('Queued', 'Retrying', 'Downloading', 'Saving')")
    suspend fun start(id: String, attempt: Int): Int
    @Query("UPDATE downloads SET progress = :progress WHERE id = :id AND status = 'Downloading'")
    suspend fun progress(id: String, progress: Int)
    @Query("UPDATE downloads SET status = 'Saving' WHERE id = :id AND status = 'Downloading'")
    suspend fun saving(id: String): Int
    @Query("UPDATE downloads SET status = 'Saved', progress = 100, title = :title, mediaUri = :uri, error = NULL WHERE id = :id")
    suspend fun saved(id: String, title: String, uri: String)
    @Query("UPDATE downloads SET status = 'Saved', progress = 100, title = :title, mediaUri = :uri, outputsJson = :outputs, destinationLabel = :destination, error = NULL WHERE id = :id AND status = 'Saving'")
    suspend fun savedOutputs(id: String, title: String, uri: String, outputs: String, destination: String): Int
    @Query("UPDATE downloads SET status = :status, error = :error, diagnostic = :diagnostic WHERE id = :id AND status != 'Cancelled'")
    suspend fun failed(id: String, status: String, error: String, diagnostic: String? = null)
    @Query("UPDATE downloads SET status = 'Failed', error = :error WHERE id = :id AND status IN ('Queued', 'Downloading', 'Saving', 'Retrying')")
    suspend fun failUnfinished(id: String, error: String): Int
    @Query("UPDATE downloads SET status = 'Cancelled', error = NULL WHERE id = :id AND status IN ('Queued', 'Retrying', 'Downloading')")
    suspend fun cancel(id: String): Int
    @Query("UPDATE downloads SET status = 'Queued', progress = 0, attempts = 0, error = NULL, diagnostic = NULL WHERE id = :id AND status IN ('Failed', 'Cancelled')")
    suspend fun reset(id: String): Int
    @Query("""
        UPDATE downloads SET status = 'Queued', progress = 0, attempts = 0, error = NULL, diagnostic = NULL,
            destinationTreeUri = :tree, destinationLabel = :label, maxSizeMb = :limit, slideMusic = :music, requestKey = :key
        WHERE id = :id AND status = 'Failed' AND mediaUri IS NULL AND outputsJson = '[]'
            AND requestKey NOT LIKE 'export:%'
    """)
    suspend fun resetWithRecoveryOptions(id: String, tree: String?, label: String, limit: Int, music: Boolean, key: String): Int
}

const val DOWNLOAD_DATABASE = "downloads.db"

@Database(entities = [DownloadJob::class, MediaStats::class], version = 6, exportSchema = true)
abstract class DownloadDatabase : RoomDatabase() { abstract fun downloads(): DownloadDao }

val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE downloads ADD COLUMN qualityHeight INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE downloads ADD COLUMN destinationTreeUri TEXT")
        db.execSQL("ALTER TABLE downloads ADD COLUMN destinationLabel TEXT NOT NULL DEFAULT 'Gallery · Movies/SnapTok'")
        db.execSQL("ALTER TABLE downloads ADD COLUMN requestKey TEXT NOT NULL DEFAULT ''")
        db.execSQL("UPDATE downloads SET requestKey = url || '|0|'")
        db.execSQL("DROP INDEX index_downloads_url")
        db.execSQL("CREATE UNIQUE INDEX index_downloads_requestKey ON downloads(requestKey)")
    }
}

val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        listOf("unmetered" to "0", "charging" to "0", "maxSizeMb" to "1024", "itemIndex" to "1", "audioOnly" to "0", "favourite" to "0").forEach { (name, default) ->
            db.execSQL("ALTER TABLE downloads ADD COLUMN $name INTEGER NOT NULL DEFAULT $default")
        }
        listOf("collection", "creator", "caption", "sourceId").forEach {
            db.execSQL("ALTER TABLE downloads ADD COLUMN $it TEXT NOT NULL DEFAULT ''")
        }
    }
}

val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE downloads ADD COLUMN photoMode TEXT NOT NULL DEFAULT 'images'")
        db.execSQL("ALTER TABLE downloads ADD COLUMN slideSeconds INTEGER NOT NULL DEFAULT 3")
        db.execSQL("ALTER TABLE downloads ADD COLUMN slideMusic INTEGER NOT NULL DEFAULT 1")
        db.execSQL("ALTER TABLE downloads ADD COLUMN outputsJson TEXT NOT NULL DEFAULT '[]'")
    }
}

val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE downloads ADD COLUMN container TEXT NOT NULL DEFAULT 'mp4'")
        db.execSQL("ALTER TABLE downloads ADD COLUMN audioFormat TEXT NOT NULL DEFAULT 'm4a'")
        db.execSQL("ALTER TABLE downloads ADD COLUMN subfolderMode TEXT NOT NULL DEFAULT 'none'")
        db.execSQL("ALTER TABLE downloads ADD COLUMN filenameTemplate TEXT NOT NULL DEFAULT 'id'")
        db.execSQL("ALTER TABLE downloads ADD COLUMN embedMetadata INTEGER NOT NULL DEFAULT 1")
        db.execSQL("ALTER TABLE downloads ADD COLUMN downloadSubtitles INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE downloads ADD COLUMN useCookies INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE downloads ADD COLUMN customArgs TEXT NOT NULL DEFAULT ''")
    }
}

val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE downloads ADD COLUMN diagnostic TEXT")
        db.execSQL("CREATE TABLE media_stats (uri TEXT NOT NULL PRIMARY KEY, sizeBytes INTEGER, durationMs INTEGER, modified INTEGER)")
        db.execSQL("CREATE INDEX index_downloads_createdAt ON downloads(createdAt)")
        db.execSQL("CREATE INDEX index_downloads_status_createdAt ON downloads(status,createdAt)")
        db.execSQL("CREATE INDEX index_downloads_sourceId_status ON downloads(sourceId,status)")
        db.execSQL("CREATE INDEX index_downloads_collection ON downloads(collection)")
        db.execSQL("CREATE INDEX index_downloads_mediaUri ON downloads(mediaUri)")
    }
}
