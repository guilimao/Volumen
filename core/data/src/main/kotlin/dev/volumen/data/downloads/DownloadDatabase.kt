package dev.volumen.data.downloads

import androidx.room.Database
import androidx.room.migration.Migration
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [DownloadRecordEntity::class], version = 2, exportSchema = true)
abstract class DownloadDatabase : RoomDatabase() {
    abstract fun downloadDao(): DownloadDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE downloads ADD COLUMN engine TEXT NOT NULL DEFAULT 'yt-dlp'")
                db.execSQL("ALTER TABLE downloads ADD COLUMN mediaKind TEXT NOT NULL DEFAULT 'VIDEO'")
                db.execSQL("ALTER TABLE downloads ADD COLUMN directUrl TEXT")
                db.execSQL("ALTER TABLE downloads ADD COLUMN directExtension TEXT")
                db.execSQL("ALTER TABLE downloads ADD COLUMN outputsJson TEXT")
            }
        }
    }
}
