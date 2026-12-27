package dev.volumen.data.downloads

import android.content.Context
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): DownloadDatabase =
        Room.databaseBuilder(context, DownloadDatabase::class.java, "volumen.db")
            .addMigrations(DownloadDatabase.MIGRATION_1_2)
            .addMigrations(DownloadDatabase.MIGRATION_2_3)
            .addMigrations(DownloadDatabase.MIGRATION_3_4)
            .enableMultiInstanceInvalidation()
            .build()

    @Provides
    fun provideDownloadDao(database: DownloadDatabase): DownloadDao = database.downloadDao()
}
