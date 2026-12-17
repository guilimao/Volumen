package dev.volumen.model

import kotlinx.serialization.Serializable

/**
 * Stable yt-dlp releases use a date based version (for example 2026.12.12).
 * Pre-release and nightly builds are deliberately not accepted by the updater.
 */
@Serializable
    @JvmInline
    value class RuntimeVersion(val raw: String) : Comparable<RuntimeVersion> {
        init {
            require(STABLE_VERSION.matches(raw)) { "Not a stable runtime version: $raw" }
    }

    private val parts: List<Int> get() = raw.split('.').map(String::toInt)

    override fun compareTo(other: RuntimeVersion): Int {
        val count = maxOf(parts.size, other.parts.size)
        repeat(count) { index ->
            val left = parts.getOrElse(index) { 0 }
            val right = other.parts.getOrElse(index) { 0 }
            if (left != right) return left.compareTo(right)
        }
        return 0
    }

    override fun toString(): String = raw

    companion object {
        private val STABLE_VERSION = Regex("""\d{4}\.\d{1,2}\.\d{1,2}(?:\.\d+)?""")

        fun parseOrNull(value: String): RuntimeVersion? =
            if (STABLE_VERSION.matches(value)) RuntimeVersion(value) else null
    }
}
