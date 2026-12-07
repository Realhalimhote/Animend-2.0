package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.local.dao.AnimeDao
import com.example.data.local.dao.WatchlistDao
import com.example.data.local.entity.AnimeEntity
import com.example.data.local.entity.AnimeFtsEntity
import com.example.data.local.entity.WatchlistEntryEntity

@Database(
    entities = [AnimeEntity::class, AnimeFtsEntity::class, WatchlistEntryEntity::class],
    version = 2,
    exportSchema = false
)
abstract class AniMendDatabase : RoomDatabase() {
    abstract fun animeDao(): AnimeDao
    abstract fun watchlistDao(): WatchlistDao

    companion object {
        @Volatile
        private var INSTANCE: AniMendDatabase? = null

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `anime` ADD COLUMN `searchNormalized` TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    """
                    UPDATE `anime`
                    SET `searchNormalized` = TRIM(
                        REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(
                            LOWER(COALESCE(`title`, '') || ' ' || COALESCE(`englishTitle`, '') || ' ' || COALESCE(`japaneseTitle`, '')),
                            '×', ' x '),
                            '''', ''),
                            '’', ''),
                            '°', ''),
                            ':', ' '),
                            ';', ' '),
                            '-', ' '),
                            '.', ' '),
                            'fullmetal', 'full metal'),
                            '  ', ' ')
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE VIRTUAL TABLE IF NOT EXISTS `anime_fts` USING FTS4(`title` TEXT NOT NULL, `englishTitle` TEXT, `japaneseTitle` TEXT, `searchNormalized` TEXT NOT NULL, content=`anime`)"
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_anime_fts_BEFORE_UPDATE` BEFORE UPDATE ON `anime` BEGIN DELETE FROM `anime_fts` WHERE `docid`=OLD.`rowid`; END"
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_anime_fts_BEFORE_DELETE` BEFORE DELETE ON `anime` BEGIN DELETE FROM `anime_fts` WHERE `docid`=OLD.`rowid`; END"
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_anime_fts_AFTER_UPDATE` AFTER UPDATE ON `anime` BEGIN INSERT INTO `anime_fts`(`docid`, `title`, `englishTitle`, `japaneseTitle`, `searchNormalized`) VALUES (NEW.`rowid`, NEW.`title`, NEW.`englishTitle`, NEW.`japaneseTitle`, NEW.`searchNormalized`); END"
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_anime_fts_AFTER_INSERT` AFTER INSERT ON `anime` BEGIN INSERT INTO `anime_fts`(`docid`, `title`, `englishTitle`, `japaneseTitle`, `searchNormalized`) VALUES (NEW.`rowid`, NEW.`title`, NEW.`englishTitle`, NEW.`japaneseTitle`, NEW.`searchNormalized`); END"
                )
                db.execSQL("INSERT INTO `anime_fts`(`anime_fts`) VALUES('rebuild')")
            }
        }

        /**
         * Non-destructive migration registry.
         *
         * User-owned `watchlist_entries` (statuses, favourites, personal ratings) live in a
         * separate table from the imported `anime` catalog. Future schema updates MUST add
         * explicit [Migration] entries here rather than enabling destructive fallback so
         * personal library data survives every app update.
         */
        val ALL_MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2)

        @Suppress("unused")
        internal fun createPreserveWatchlistMigration(
            startVersion: Int,
            endVersion: Int,
            sqlStatements: List<String>
        ): Migration = object : Migration(startVersion, endVersion) {
            override fun migrate(db: SupportSQLiteDatabase) {
                sqlStatements.forEach { db.execSQL(it) }
            }
        }

        fun getInstance(context: Context): AniMendDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AniMendDatabase::class.java,
                    "animend_catalog.db"
                )
                    .addMigrations(*ALL_MIGRATIONS)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
