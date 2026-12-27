package dev.volumen.android.ui.library

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.volumen.converter.MediaConverter
import dev.volumen.data.downloads.DownloadRepository
import dev.volumen.data.downloads.MediaStorePublisher
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object MediaTrimModule {
    @Provides
    @Singleton
    fun provideMediaTrimRepository(
        @ApplicationContext context: Context,
        converter: MediaConverter,
        publisher: MediaStorePublisher,
        downloads: DownloadRepository,
    ): MediaTrimRepository = MediaTrimRepository(context, converter, publisher, downloads)
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface MediaTrimEntryPoint {
    fun mediaTrimRepository(): MediaTrimRepository
    fun downloadRepository(): DownloadRepository
}
