package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.local.dao.AnimeDao
import com.example.data.local.dao.CatalogSyncDao
import com.example.data.local.dao.WatchlistDao
import com.example.data.local.entity.AnimeEntity
import com.example.data.local.entity.AnimeFtsEntity
import com.example.data.local.entity.AnimeRelationEntity
import com.example.data.local.entity.AppliedCatalogPackageEntity
import com.example.data.local.entity.CatalogSyncStateEntity
import com.example.data.local.entity.WatchlistEntryEntity

@Database(
    entities = [
        AnimeEntity::class,
        AnimeFtsEntity::class,
        WatchlistEntryEntity::class,
        AnimeRelationEntity::class,
        CatalogSyncStateEntity::class,
        AppliedCatalogPackageEntity::class
    ],
    version = 3,
    exportSchema = true
)
abstract class AniMendDatabase : RoomDatabase() {
    abstract fun animeDao(): AnimeDao
    abstract fun watchlistDao(): WatchlistDao
    abstract fun catalogSyncDao(): CatalogSyncDao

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
         * Non-destructive Schema v2 -> v3 migration:
         * - Appends nullable/defaulted structured metadata columns and indices to `anime` without
         *   recreating `anime`, `anime_fts`, FTS4 triggers, `coverUrl`, or `watchlist_entries`.
         * - Creates `anime_relations`, `catalog_sync_state`, and `applied_catalog_packages`.
         * - Initializes `catalog_sync_state` row as uninitialized (`0 / 0 / false`) so baseline
         *   promotion only runs after repository verification against DataStore and DB integrity.
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `anime` ADD COLUMN `franchiseId` TEXT")
                db.execSQL("ALTER TABLE `anime` ADD COLUMN `installmentOrder` INTEGER")
                db.execSQL("ALTER TABLE `anime` ADD COLUMN `isActive` INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE `anime` ADD COLUMN `supersededByAnimeId` INTEGER")
                db.execSQL("ALTER TABLE `anime` ADD COLUMN `metadataSource` TEXT")
                db.execSQL("ALTER TABLE `anime` ADD COLUMN `metadataUpdatedAt` INTEGER")

                db.execSQL("CREATE INDEX IF NOT EXISTS `index_anime_franchiseId` ON `anime` (`franchiseId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_anime_isActive` ON `anime` (`isActive`)")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `anime_relations` (`sourceAnimeId` INTEGER NOT NULL, `targetAnimeId` INTEGER NOT NULL, `relationType` TEXT NOT NULL, `franchiseId` TEXT, `relationOrder` INTEGER, `metadataSource` TEXT NOT NULL, `metadataUpdatedAt` INTEGER NOT NULL, PRIMARY KEY(`sourceAnimeId`, `targetAnimeId`, `relationType`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_anime_relations_sourceAnimeId` ON `anime_relations` (`sourceAnimeId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_anime_relations_targetAnimeId` ON `anime_relations` (`targetAnimeId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_anime_relations_franchiseId` ON `anime_relations` (`franchiseId`)")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `catalog_sync_state` (`id` INTEGER NOT NULL, `baseCatalogVersion` INTEGER NOT NULL, `currentCatalogVersion` INTEGER NOT NULL, `baselineInitialized` INTEGER NOT NULL, `lastPatchId` TEXT, `baselineInitializedAtMs` INTEGER, `lastUpdatedAtMs` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                )
                db.execSQL(
                    "INSERT OR IGNORE INTO `catalog_sync_state` (`id`, `baseCatalogVersion`, `currentCatalogVersion`, `baselineInitialized`, `lastPatchId`, `baselineInitializedAtMs`, `lastUpdatedAtMs`) VALUES (${CatalogSyncStateEntity.SINGLETON_ID}, 0, 0, 0, NULL, NULL, 0)"
                )

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `applied_catalog_packages` (`packageId` TEXT NOT NULL, `packageVersion` INTEGER NOT NULL, `requiredBaseCatalogVersion` INTEGER NOT NULL, `targetCatalogVersion` INTEGER NOT NULL, `payloadSha256` TEXT NOT NULL, `appliedAtMs` INTEGER NOT NULL, PRIMARY KEY(`packageId`, `packageVersion`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_applied_catalog_packages_packageId` ON `applied_catalog_packages` (`packageId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_applied_catalog_packages_targetCatalogVersion` ON `applied_catalog_packages` (`targetCatalogVersion`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_applied_catalog_packages_appliedAtMs` ON `applied_catalog_packages` (`appliedAtMs`)")
            }
        }

        val BASELINE_INIT_CALLBACK: Callback = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                db.execSQL(
                    "INSERT OR IGNORE INTO `catalog_sync_state` (`id`, `baseCatalogVersion`, `currentCatalogVersion`, `baselineInitialized`, `lastPatchId`, `baselineInitializedAtMs`, `lastUpdatedAtMs`) VALUES (${CatalogSyncStateEntity.SINGLETON_ID}, 0, 0, 0, NULL, NULL, 0)"
                )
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
        val ALL_MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3)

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
                    .addCallback(BASELINE_INIT_CALLBACK)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
