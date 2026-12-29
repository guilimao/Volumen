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
import dev.volumen.data.settings.SettingsRepository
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
        settingsRepository: SettingsRepository,
        reverseRenderer: NleReverseRenderer,
    ): MediaTrimRepository = MediaTrimRepository(
        context,
        converter,
        publisher,
        downloads,
        settingsRepository,
        reverseRenderer,
    )
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface MediaTrimEntryPoint {
    fun mediaTrimRepository(): MediaTrimRepository
    fun downloadRepository(): DownloadRepository
    fun projectRepository(): NleProjectRepository
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface MediaConversionEntryPoint {
    fun mediaConversionRepository(): MediaConversionRepository
    fun downloadRepository(): DownloadRepository
    fun settingsRepository(): SettingsRepository
}
