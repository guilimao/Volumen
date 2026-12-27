package dev.volumen.data.settings

import dev.volumen.model.QualityMode

data class AppSettings(
    val defaultQuality: QualityMode = QualityMode.COMPATIBLE,
    val automaticRuntimeUpdates: Boolean = true,
    val runtimeUpdatesOnUnmeteredOnly: Boolean = true,
    val dynamicColor: Boolean = true,
    val saveFolder: String = SaveFolder.DEFAULT_VALUE,
    val activeRuntimeVersion: String? = null,
)

object SaveFolder {
    const val DEFAULT_VALUE = "Volumen"
    const val MAX_LENGTH = 64

    private val windowsAbsolutePath = Regex("^[A-Za-z]:")
    private const val INVALID_CHARACTERS = ":*?\"<>|"

    fun validationError(value: String): String? {
        val folder = value.trim()
        if (folder.isEmpty()) return "保存文件夹不能为空"
        if (folder.length > MAX_LENGTH) return "保存文件夹不能超过 $MAX_LENGTH 个字符"
        if (folder.any { it.isISOControl() }) return "保存文件夹包含无效字符"
        if (folder.startsWith("/") ||
            folder.startsWith("\\") ||
            windowsAbsolutePath.containsMatchIn(folder)
        ) return "保存文件夹不能是绝对路径"

        val rawSegments = folder.split('/', '\\')
        if (rawSegments.any { it.isBlank() }) return "保存文件夹不能包含空的路径段"
        val segments = rawSegments.map { it.trim() }
        return when {
            segments.any { it == ".." } -> "保存文件夹不能包含 ../"
            segments.any { it == "." } -> "保存文件夹不能包含 ./"
            segments.any { segment -> segment.any { it in INVALID_CHARACTERS } } ->
                "保存文件夹包含无效字符（: * ? \" < > |）"
            segments.any { it.endsWith('.') || it.endsWith(' ') } ->
                "保存文件夹的路径段不能以点或空格结尾"
            else -> null
        }
    }

    fun normalize(value: String): String {
        val error = validationError(value)
        require(error == null) { error ?: "Invalid save folder" }
        return value.trim().split('/', '\\').joinToString("/") { it.trim() }
    }
}
