package dev.volumen.data.settings

import dev.volumen.model.QualityMode

data class AppSettings(
    val defaultQuality: QualityMode = QualityMode.COMPATIBLE,
    val automaticRuntimeUpdates: Boolean = true,
    val runtimeUpdatesOnUnmeteredOnly: Boolean = true,
    val dynamicColor: Boolean = true,
    val activeRuntimeVersion: String? = null,
)
