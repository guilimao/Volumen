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

    fun validationError(value: String): String? {
        val folder = value.trim()
        return when {
            folder.isEmpty() -> "保存文件夹不能为空"
            folder.length > MAX_LENGTH -> "保存文件夹不能超过 $MAX_LENGTH 个字符"
            folder.startsWith("/") ||
                folder.startsWith("\\") ||
                windowsAbsolutePath.containsMatchIn(folder) -> "保存文件夹不能是绝对路径"
            folder.split('/', '\\').any { it == ".." } -> "保存文件夹不能包含 ../"
            folder.split('/', '\\').any { it == "." } -> "保存文件夹不能包含 ./"
            folder.indexOf('\u0000') >= 0 -> "保存文件夹包含无效字符"
            else -> null
        }
    }

    fun normalize(value: String): String {
        val folder = value.trim()
        val error = validationError(folder)
        require(error == null) { error ?: "Invalid save folder" }
        return folder.split('/', '\\').filter(String::isNotEmpty).joinToString("/")
    }
}
