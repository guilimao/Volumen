package dev.volumen.network

import dev.volumen.model.GalleryDlRelease
import dev.volumen.model.GalleryDlVersion
import java.net.URI
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Reads the official PyPI JSON payload and selects only the pure-Python wheel. */
class GalleryDlReleaseParser(private val json: Json = Json { ignoreUnknownKeys = true }) {
    fun parse(body: String): GalleryDlRelease {
        val root = json.parseToJsonElement(body).jsonObject
        val info = root.getValue("info").jsonObject
        val projectName = info.getValue("name").jsonPrimitive.content
            .replace('_', '-')
            .replace(' ', '-')
            .lowercase()
        require(projectName == "gallery-dl") { "PyPI returned an unexpected project" }
        val version = GalleryDlVersion.parseOrNull(info.getValue("version").jsonPrimitive.content)
            ?: throw IllegalArgumentException("PyPI returned a non-stable gallery-dl release")
        val license = sequenceOf("license_expression", "license")
            .mapNotNull { key -> info[key]?.takeUnless { it is kotlinx.serialization.json.JsonNull } }
            .mapNotNull { runCatching { it.jsonPrimitive.content }.getOrNull() }
            .firstOrNull { it.isNotBlank() }
            .orEmpty()
        require(license.contains("GPL-2.0", ignoreCase = true)) {
            "Refusing a gallery-dl release that is not GPL-2.0"
        }

        val fileName = "gallery_dl-${version.raw}-py3-none-any.whl"
        val wheel = root.getValue("urls").jsonArray
            .map { it.jsonObject }
            .filter { it.getValue("filename").jsonPrimitive.content == fileName }
            .filter { it.getValue("packagetype").jsonPrimitive.content == "bdist_wheel" }
            .filter { it["yanked"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() == false }
            .also { require(it.size == 1) { "PyPI release has no unique non-yanked wheel" } }
            .single()

        val sha256 = wheel.getValue("digests").jsonObject
            .getValue("sha256").jsonPrimitive.content
        val size = wheel.getValue("size").jsonPrimitive.content.toLongOrNull()
            ?: throw IllegalArgumentException("PyPI returned an invalid wheel size")
        val assetUrl = wheel.getValue("url").jsonPrimitive.content
        val uri = URI(assetUrl)
        require(
            uri.scheme == "https" &&
                uri.host.equals("files.pythonhosted.org", ignoreCase = true) &&
                uri.path.endsWith("/$fileName") &&
                uri.query == null &&
                uri.fragment == null,
        ) { "Refusing a wheel URL outside the official PyPI file host" }

        val uploaded = wheel["upload_time_iso_8601"]?.jsonPrimitive?.content
            ?: wheel["upload_time"]?.jsonPrimitive?.content
        val publishedAt = uploaded?.takeIf(String::isNotBlank)?.letCatching(Instant::parse)

        return GalleryDlRelease(
            version = version,
            assetUrl = assetUrl,
            sha256 = sha256,
            sizeBytes = size,
            publishedAtEpochMs = publishedAt?.toEpochMilli(),
            releasePageUrl = "https://pypi.org/project/gallery-dl/${version.raw}/",
        )
    }
}

private inline fun <T> String.letCatching(transform: (String) -> T): T? =
    try {
        transform(this)
    } catch (_: RuntimeException) {
        null
    }
