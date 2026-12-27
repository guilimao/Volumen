package dev.volumen.data.downloads

import androidx.room.Database
import androidx.room.migration.Migration
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [DownloadRecordEntity::class, MediaScanIndexEntity::class, DownloadProgressEntity::class],
    version = 4,
    exportSchema = true,
)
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

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `media_scan_index` (
                        `uri` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `sizeBytes` INTEGER NOT NULL,
                        `modifiedAtEpochMs` INTEGER NOT NULL,
                        `mimeType` TEXT NOT NULL,
                        `mediaKind` TEXT NOT NULL,
                        `taskId` TEXT,
                        `ignored` INTEGER NOT NULL,
                        `lastSeenAtEpochMs` INTEGER NOT NULL,
                        `saveFolder` TEXT NOT NULL,
                        PRIMARY KEY(`uri`)
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_scan_index_saveFolder` ON `media_scan_index` (`saveFolder`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_scan_index_taskId` ON `media_scan_index` (`taskId`)")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_downloads_status` ON `downloads` (`status`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_downloads_createdAtEpochMs` ON `downloads` (`createdAtEpochMs`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_downloads_extractor` ON `downloads` (`extractor`)")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `download_progress` (
                        `taskId` TEXT NOT NULL,
                        `downloadedBytes` INTEGER NOT NULL,
                        `totalBytes` INTEGER,
                        `speedBytesPerSecond` REAL,
                        `etaSeconds` INTEGER,
                        `fragmentIndex` INTEGER,
                        `fragmentCount` INTEGER,
                        PRIMARY KEY(`taskId`)
                    )
                """.trimIndent())
            }
        }
    }
}
