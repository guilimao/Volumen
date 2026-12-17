package dev.volumen.data.downloads

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(entities = [DownloadRecordEntity::class], version = 1, exportSchema = true)
abstract class DownloadDatabase : RoomDatabase() {
    abstract fun downloadDao(): DownloadDao
}
