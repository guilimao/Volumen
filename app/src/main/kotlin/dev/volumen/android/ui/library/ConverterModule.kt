package dev.volumen.android.ui.library

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.volumen.converter.MediaConverter
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object ConverterModule {
    @Provides
    @Singleton
    fun provideMediaConverter(@ApplicationContext context: Context): MediaConverter = MediaConverter(context)
}
