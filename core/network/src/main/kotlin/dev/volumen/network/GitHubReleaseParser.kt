package dev.volumen.network

import dev.volumen.model.RuntimeRelease
import dev.volumen.model.RuntimeVersion
import java.net.URI
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Reads the small, stable subset of GitHub's release payload used by the updater. */
class GitHubReleaseParser(private val json: Json = Json { ignoreUnknownKeys = true }) {
    fun parse(body: String): RuntimeRelease {
        val root = json.parseToJsonElement(body).jsonObject
        require(root["draft"]?.jsonPrimitive?.content?.toBooleanStrict() != true) { "Draft releases are not supported" }
        require(root["prerelease"]?.jsonPrimitive?.content?.toBooleanStrict() != true) { "Pre-releases are not supported" }
        val version = RuntimeVersion.parseOrNull(root.getValue("tag_name").jsonPrimitive.content)
            ?: throw IllegalArgumentException("GitHub returned a non-stable yt-dlp release")
        val assets = root.getValue("assets").jsonArray.map { it.jsonObject }

        fun asset(name: String): JsonObject = assets.singleOrNull {
            it.getValue("name").jsonPrimitive.content == name
        } ?: throw IllegalArgumentException("Release is missing $name")

        val runtime = asset("yt-dlp")
        val checksums = asset("SHA2-256SUMS")
        val signature = asset("SHA2-256SUMS.sig")
        val releasePath = "/yt-dlp/yt-dlp/releases/download/${version.raw}"

        fun downloadUrl(asset: JsonObject, name: String): String {
            val value = asset.getValue("browser_download_url").jsonPrimitive.content
            val uri = URI(value)
            require(
                uri.scheme == "https" &&
                    uri.host.equals("github.com", ignoreCase = true) &&
                    uri.path == "$releasePath/$name" &&
                    uri.query == null &&
                    uri.fragment == null,
            ) { "Refusing an asset URL outside the official release" }
            return value
        }

        val digest = runtime["digest"]?.let { element ->
            if (element is kotlinx.serialization.json.JsonNull) null else element.jsonPrimitive.content
        }
        val sha256 = digest?.removePrefix("sha256:")?.takeIf { SHA256.matches(it) }
        val uploaded = root["published_at"]?.let { element ->
            if (element is kotlinx.serialization.json.JsonNull) null else element.jsonPrimitive.content
        }?.takeIf(String::isNotBlank)?.letCatching(Instant::parse)

        return RuntimeRelease(
            version = version,
            assetUrl = downloadUrl(runtime, "yt-dlp"),
            checksumUrl = downloadUrl(checksums, "SHA2-256SUMS"),
            signatureUrl = downloadUrl(signature, "SHA2-256SUMS.sig"),
            sizeBytes = runtime["size"]?.jsonPrimitive?.content?.toLongOrNull(),
            sha256 = sha256,
            publishedAtEpochMs = uploaded?.toEpochMilli(),
            releasePageUrl = "https://github.com/yt-dlp/yt-dlp/releases/tag/${version.raw}",
        )
    }

    companion object {
        private val SHA256 = Regex("^[a-fA-F0-9]{64}$")
    }
}

private inline fun <T> String.letCatching(transform: (String) -> T): T? =
    try {
        transform(this)
    } catch (_: RuntimeException) {
        null
    }
