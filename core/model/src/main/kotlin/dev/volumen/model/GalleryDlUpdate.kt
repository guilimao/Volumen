package dev.volumen.model

import java.net.URI
import kotlinx.serialization.Serializable

/** Stable gallery-dl releases use a three-component version, for example 1.32.22. */
@Serializable
@JvmInline
value class GalleryDlVersion(val raw: String) : Comparable<GalleryDlVersion> {
    init {
        require(STABLE_VERSION.matches(raw)) { "Not a stable gallery-dl version: $raw" }
    }

    private val parts: List<Int> get() = raw.split('.').map { it.toIntOrNull() ?: 0 }

    override fun compareTo(other: GalleryDlVersion): Int {
        val leftParts = parts
        val rightParts = other.parts
        for (index in 0 until maxOf(leftParts.size, rightParts.size)) {
            val left = leftParts.getOrElse(index) { 0 }
            val right = rightParts.getOrElse(index) { 0 }
            if (left != right) return left.compareTo(right)
        }
        return 0
    }

    override fun toString(): String = raw

    companion object {
        // Each component is bounded so conversion to Int can never overflow.
        private val STABLE_VERSION = Regex("""\d{1,9}\.\d{1,9}\.\d{1,9}""")

        fun parseOrNull(value: String): GalleryDlVersion? =
            if (STABLE_VERSION.matches(value)) GalleryDlVersion(value) else null
    }
}

/**
 * gallery-dl's official PyPI wheel has a SHA-256 digest, but no artifact-level
 * GPG signature or build provenance. The digest detects corruption and binds
 * the download to the PyPI metadata; it does not protect against compromise
 * of PyPI, the publisher account, or the device's TLS trust store.
 */
@Serializable
enum class GalleryDlTrustModel {
    OFFICIAL_PYPI_UNSIGNED_SHA256,
}

@Serializable
data class GalleryDlRelease(
    val version: GalleryDlVersion,
    val assetUrl: String,
    val sha256: String,
    val sizeBytes: Long,
    val publishedAtEpochMs: Long? = null,
    val releasePageUrl: String,
) {
    init {
        require(assetUrl.startsWith("https://")) { "gallery-dl downloads must use HTTPS" }
        require(SHA256.matches(sha256)) { "Invalid gallery-dl SHA-256" }
        require(sizeBytes in 1..MAX_WHEEL_BYTES) { "Invalid gallery-dl wheel size" }
        require(releasePageUrl == "https://pypi.org/project/gallery-dl/${version.raw}/") {
            "Unexpected gallery-dl release page URL"
        }
        val uri = URI(assetUrl)
        require(
            uri.scheme == "https" &&
                uri.host.equals("files.pythonhosted.org", ignoreCase = true) &&
                uri.rawUserInfo == null &&
                uri.path.endsWith("/$fileName") &&
                uri.query == null &&
                uri.fragment == null,
        ) { "Unexpected gallery-dl wheel URL" }
    }

    val fileName: String get() = "gallery_dl-${version.raw}-py3-none-any.whl"
    val trustModel: GalleryDlTrustModel get() = GalleryDlTrustModel.OFFICIAL_PYPI_UNSIGNED_SHA256

    companion object {
        const val PROJECT_URL = "https://github.com/mikf/gallery-dl"
        const val PYPI_URL = "https://pypi.org/project/gallery-dl/"
        const val TRUST_MODEL_DESCRIPTION =
            "Official PyPI HTTPS wheel with SHA-256; no upstream GPG signature or PyPI provenance"
        const val MAX_WHEEL_BYTES = 16L * 1024 * 1024
        private val SHA256 = Regex("^[a-fA-F0-9]{64}$")
    }
}

sealed interface GalleryDlUpdateState {
    data object Idle : GalleryDlUpdateState
    data object Checking : GalleryDlUpdateState
    data class Downloading(val downloadedBytes: Long, val totalBytes: Long?) : GalleryDlUpdateState {
        val fraction: Float?
            get() = totalBytes?.takeIf { it > 0 }?.let {
                (downloadedBytes.toDouble() / it).coerceIn(0.0, 1.0).toFloat()
            }
    }

    data object Installing : GalleryDlUpdateState
    data class UpToDate(val version: GalleryDlVersion) : GalleryDlUpdateState
    data class Available(
        val release: GalleryDlRelease,
        val installedVersion: GalleryDlVersion,
    ) : GalleryDlUpdateState
    data class Updated(val version: GalleryDlVersion) : GalleryDlUpdateState
    data class Failed(val message: String) : GalleryDlUpdateState
}
