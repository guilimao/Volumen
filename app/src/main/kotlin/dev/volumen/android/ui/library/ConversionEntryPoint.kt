package dev.volumen.android.ui.library

import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ConversionEntryPoint {
    fun conversionRepository(): MediaConversionRepository
}
