package dev.volumen.model

import java.net.URI
import kotlinx.serialization.Serializable

@Serializable
data class RuntimeRelease(
    val version: RuntimeVersion,
    val assetUrl: String,
    val checksumUrl: String,
    val signatureUrl: String,
    val sizeBytes: Long? = null,
    val sha256: String? = null,
    val publishedAtEpochMs: Long? = null,
    val releasePageUrl: String,
) {
    init {
        require(sha256 == null || SHA256.matches(sha256)) { "Invalid SHA-256 in release metadata" }
        require(assetUrl.isOfficialReleaseUrl(version, "download", "yt-dlp")) { "Unexpected runtime asset URL" }
        require(checksumUrl.isOfficialReleaseUrl(version, "download", "SHA2-256SUMS")) { "Unexpected checksum URL" }
        require(signatureUrl.isOfficialReleaseUrl(version, "download", "SHA2-256SUMS.sig")) { "Unexpected signature URL" }
        require(releasePageUrl.isOfficialReleaseUrl(version, "tag", null)) { "Unexpected runtime release page URL" }
    }

    val fileName: String get() = "yt-dlp"

    companion object {
        const val PROJECT_URL = "https://github.com/yt-dlp/yt-dlp"
        const val TRUSTED_SIGNING_KEY_FINGERPRINT = "AC0CBBE6848D6A873464AF4E57CF65933B5A7581"
        private val SHA256 = Regex("^[a-fA-F0-9]{64}$")
        private const val OFFICIAL_HOST = "github.com"
        private const val OFFICIAL_PROJECT_PATH = "/yt-dlp/yt-dlp/releases"

        private fun String.isOfficialReleaseUrl(version: RuntimeVersion, kind: String, assetName: String?): Boolean =
            runCatching {
                val uri = URI(this)
                val expectedPath = if (assetName == null) {
                    "$OFFICIAL_PROJECT_PATH/$kind/${version.raw}"
                } else {
                    "$OFFICIAL_PROJECT_PATH/$kind/${version.raw}/$assetName"
                }
                uri.scheme == "https" &&
                    uri.host.equals(OFFICIAL_HOST, ignoreCase = true) &&
                    (uri.port == -1 || uri.port == 443) &&
                    uri.rawUserInfo == null &&
                    uri.query == null &&
                    uri.fragment == null &&
                    uri.path == expectedPath
            }.getOrDefault(false)
    }
}

sealed interface RuntimeUpdateState {
    data object Idle : RuntimeUpdateState
    data object Checking : RuntimeUpdateState
    data class Downloading(val downloadedBytes: Long, val totalBytes: Long?) : RuntimeUpdateState {
        val fraction: Float?
            get() = totalBytes?.takeIf { it > 0 }?.let {
                (downloadedBytes.toDouble() / it).coerceIn(0.0, 1.0).toFloat()
            }
    }

    data object Installing : RuntimeUpdateState
    data class UpToDate(val version: RuntimeVersion) : RuntimeUpdateState
    data class Available(val release: RuntimeRelease, val installedVersion: RuntimeVersion?) : RuntimeUpdateState
    data class Updated(val version: RuntimeVersion) : RuntimeUpdateState
    data class Failed(val message: String) : RuntimeUpdateState
}
