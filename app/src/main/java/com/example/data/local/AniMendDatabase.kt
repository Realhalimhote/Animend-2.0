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
import com.example.data.local.entity.WatchlistEntryEntity

@Database(
    entities = [AnimeEntity::class, WatchlistEntryEntity::class],
    version = 1,
    exportSchema = false
)
abstract class AniMendDatabase : RoomDatabase() {
    abstract fun animeDao(): AnimeDao
    abstract fun watchlistDao(): WatchlistDao

    companion object {
        @Volatile
        private var INSTANCE: AniMendDatabase? = null

        /**
         * Non-destructive migration registry.
         *
         * User-owned `watchlist_entries` (statuses, favourites, personal ratings) live in a
         * separate table from the imported `anime` catalog. Future schema updates MUST add
         * explicit [Migration] entries here rather than enabling destructive fallback so
         * personal library data survives every app update.
         */
        val ALL_MIGRATIONS: Array<Migration> = emptyArray()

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
