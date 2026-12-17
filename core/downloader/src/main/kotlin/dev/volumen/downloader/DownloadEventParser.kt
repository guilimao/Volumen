package dev.volumen.downloader

import dev.volumen.model.DownloadProgress
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

sealed interface DownloadEngineEvent {
    data class Progress(val progress: DownloadProgress) : DownloadEngineEvent
    data class Log(val taskId: String, val level: String, val message: String) : DownloadEngineEvent
    data class Finished(val taskId: String, val downloadedBytes: Long) : DownloadEngineEvent
}

object DownloadEventParser {
    fun parse(payload: String): DownloadEngineEvent? = runCatching {
        val event = Json.parseToJsonElement(payload).jsonObject
        val taskId = event.string("task_id") ?: return null
        when (event.string("type")) {
            "progress" -> DownloadEngineEvent.Progress(DownloadProgress(
                taskId = taskId,
                downloadedBytes = event.long("downloaded_bytes") ?: 0,
                totalBytes = event.long("total_bytes"),
                speedBytesPerSecond = event.number("speed"),
                etaSeconds = event.long("eta"),
                fragmentIndex = event.long("fragment_index")?.toInt(),
                fragmentCount = event.long("fragment_count")?.toInt(),
            ))
            "log" -> DownloadEngineEvent.Log(
                taskId,
                event.string("level") ?: "info",
                event.string("message").orEmpty(),
            )
            "finished" -> DownloadEngineEvent.Finished(taskId, event.long("downloaded_bytes") ?: 0)
            else -> null
        }
    }.getOrNull()

    private fun JsonObject.string(key: String): String? =
        this[key]?.takeUnless { it is kotlinx.serialization.json.JsonNull }?.jsonPrimitive?.content

    private fun JsonObject.long(key: String): Long? = this[key]?.jsonPrimitive?.longOrNull

    private fun JsonObject.number(key: String): Double? =
        this[key]?.jsonPrimitive?.content?.toDoubleOrNull()?.takeIf(Double::isFinite)
}
