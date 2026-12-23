package com.maxspeech.android.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "history", indices = [Index(value = ["cloudId"], unique = true)])
data class HistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val text: String,
    val appName: String,
    val createdAt: Long = System.currentTimeMillis(),
    val enhanced: Boolean = false,
    val edited: Boolean = false,
    /** True when dictation failed — shown with Retry in the feed. */
    val failed: Boolean = false,
    val errorMessage: String = "",
    /** Row id in Supabase `dictation_history` when this entry came from another device. */
    val cloudId: String? = null,
)

@Entity(tableName = "dictionary")
data class DictionaryEntity(
    @PrimaryKey val word: String,
)

@Entity(tableName = "snippets")
data class SnippetEntity(
    @PrimaryKey val trigger: String,
    val expansion: String,
)

/** Learned "heard → meant" pairs (desktop `substitutions` table). */
@Entity(tableName = "substitutions")
data class SubstitutionEntity(
    @PrimaryKey val fromText: String,
    val toText: String,
)

@Entity(tableName = "app_profiles")
data class AppProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val packagePattern: String,
    val titlePattern: String = "",
    val tone: String,
    val enabled: Boolean = true,
)

@Entity(tableName = "usage_events")
data class UsageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val wordCount: Int,
    val createdAt: Long = System.currentTimeMillis(),
)

/** Lifetime numbers, counted in SQL because [HistoryDao.observe] only returns the newest rows. */
data class HistoryTotals(val words: Int = 0, val entries: Int = 0)

@Dao
interface HistoryDao {
    // Same word estimate as desktop get_stats, so both apps show the same numbers.
    @Query(
        "SELECT COALESCE(SUM(CASE WHEN TRIM(text) = '' THEN 0 " +
            "ELSE LENGTH(TRIM(text)) - LENGTH(REPLACE(TRIM(text), ' ', '')) + 1 END), 0) AS words, " +
            "COUNT(*) AS entries FROM history WHERE failed = 0",
    )
    fun observeTotals(): Flow<HistoryTotals>

    /** One timestamp for each day with a finished dictation. */
    @Query(
        "SELECT MAX(createdAt) FROM history WHERE failed = 0 " +
            "GROUP BY date(createdAt / 1000, 'unixepoch', 'localtime')",
    )
    fun observeActiveDays(): Flow<List<Long>>

    // createdAt, not id: rows pulled from desktop arrive later but belong at their own time.
    @Query("SELECT * FROM history ORDER BY createdAt DESC, id DESC LIMIT :limit OFFSET :offset")
    fun observe(limit: Int = 300, offset: Int = 0): Flow<List<HistoryEntity>>

    @Query("SELECT * FROM history ORDER BY id DESC LIMIT :limit")
    suspend fun latest(limit: Int = 20): List<HistoryEntity>

    @Query("SELECT * FROM history WHERE id = :id")
    suspend fun byId(id: Long): HistoryEntity?

    @Query("SELECT * FROM history WHERE text LIKE '%' || :q || '%' ORDER BY id DESC LIMIT 80")
    suspend fun search(q: String): List<HistoryEntity>

    @Insert
    suspend fun insert(row: HistoryEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(row: HistoryEntity): Long

    /** This phone's own finished dictations, newest first — candidates for upload. */
    @Query("SELECT * FROM history WHERE cloudId IS NULL AND failed = 0 ORDER BY id DESC LIMIT :limit")
    suspend fun ownForUpload(limit: Int): List<HistoryEntity>

    @Update
    suspend fun update(row: HistoryEntity)

    @Query("DELETE FROM history WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM history WHERE failed = 0 ORDER BY createdAt DESC, id DESC")
    suspend fun finished(): List<HistoryEntity>

    @Query("SELECT id FROM history WHERE createdAt < :epochMs")
    suspend fun idsBefore(epochMs: Long): List<Long>

    @Query("DELETE FROM history WHERE createdAt < :epochMs")
    suspend fun deleteBefore(epochMs: Long)

    @Query("SELECT COUNT(*) FROM history")
    suspend fun count(): Int

    @Query("SELECT COUNT(DISTINCT appName) FROM history")
    suspend fun distinctApps(): Int

    @Query("SELECT COUNT(DISTINCT appName) FROM history")
    fun observeDistinctApps(): Flow<Int>

    @Query("SELECT COUNT(*) FROM history WHERE enhanced = 1")
    fun observeEnhanced(): Flow<Int>

    @Query("SELECT COUNT(*) FROM history WHERE edited = 1")
    fun observeEdited(): Flow<Int>
}

@Dao
interface DictionaryDao {
    @Query("SELECT word FROM dictionary ORDER BY word")
    fun observe(): Flow<List<String>>

    @Query("SELECT word FROM dictionary ORDER BY word")
    suspend fun all(): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(row: DictionaryEntity)

    @Query("DELETE FROM dictionary WHERE word = :word")
    suspend fun delete(word: String)
}

@Dao
interface SnippetDao {
    @Query("SELECT * FROM snippets ORDER BY trigger")
    fun observe(): Flow<List<SnippetEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: SnippetEntity)

    @Query("DELETE FROM snippets WHERE trigger = :trigger")
    suspend fun delete(trigger: String)
}

@Dao
interface SubstitutionDao {
    @Query("SELECT * FROM substitutions")
    fun observe(): Flow<List<SubstitutionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: SubstitutionEntity)

    @Query("DELETE FROM substitutions")
    suspend fun clear()
}

@Dao
interface ProfileDao {
    @Query("SELECT * FROM app_profiles ORDER BY id")
    fun observe(): Flow<List<AppProfileEntity>>

    @Query("SELECT * FROM app_profiles")
    suspend fun all(): List<AppProfileEntity>

    @Insert
    suspend fun insert(row: AppProfileEntity)

    @Update
    suspend fun update(row: AppProfileEntity)

    @Query("SELECT COUNT(*) FROM app_profiles")
    suspend fun count(): Int
}

@Dao
interface UsageDao {
    @Insert
    suspend fun insert(row: UsageEntity)

    @Query("SELECT COALESCE(SUM(wordCount), 0) FROM usage_events WHERE createdAt >= :since")
    suspend fun wordsSince(since: Long): Int

    @Query("SELECT COALESCE(SUM(wordCount), 0) FROM usage_events WHERE createdAt >= :since")
    fun observeWordsSince(since: Long): Flow<Int>
}

@Database(
    entities = [
        HistoryEntity::class,
        DictionaryEntity::class,
        SnippetEntity::class,
        AppProfileEntity::class,
        UsageEntity::class,
        SubstitutionEntity::class,
    ],
    version = 6,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun historyDao(): HistoryDao
    abstract fun dictionaryDao(): DictionaryDao
    abstract fun snippetDao(): SnippetDao
    abstract fun profileDao(): ProfileDao
    abstract fun usageDao(): UsageDao
    abstract fun substitutionDao(): SubstitutionDao

    companion object {
        /** Additive only — without it the destructive fallback would wipe history/dictionary. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `substitutions` " +
                        "(`fromText` TEXT NOT NULL, `toText` TEXT NOT NULL, PRIMARY KEY(`fromText`))",
                )
            }
        }

        /** Additive: cloud id for rows synced down from other devices. */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `history` ADD COLUMN `cloudId` INTEGER")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_history_cloudId` ON `history` (`cloudId`)")
            }
        }

        /** Supabase ids are UUIDs: rebuild history with cloudId as TEXT, keeping every row. */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE `history_new` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`text` TEXT NOT NULL, `appName` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, " +
                        "`enhanced` INTEGER NOT NULL, `edited` INTEGER NOT NULL, `failed` INTEGER NOT NULL, " +
                        "`errorMessage` TEXT NOT NULL, `cloudId` TEXT)",
                )
                db.execSQL(
                    "INSERT INTO `history_new` (id, text, appName, createdAt, enhanced, edited, failed, errorMessage) " +
                        "SELECT id, text, appName, createdAt, enhanced, edited, failed, errorMessage FROM `history`",
                )
                db.execSQL("DROP TABLE `history`")
                db.execSQL("ALTER TABLE `history_new` RENAME TO `history`")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_history_cloudId` ON `history` (`cloudId`)")
            }
        }
    }
}
