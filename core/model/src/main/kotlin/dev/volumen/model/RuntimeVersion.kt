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

    private val parts: List<Int> get() = raw.split('.').map { it.toIntOrNull() ?: 0 }

    override fun compareTo(other: RuntimeVersion): Int {
        val leftParts = parts
        val rightParts = other.parts
        val count = maxOf(leftParts.size, rightParts.size)
        repeat(count) { index ->
            val left = leftParts.getOrElse(index) { 0 }
            val right = rightParts.getOrElse(index) { 0 }
            if (left != right) return left.compareTo(right)
        }
        return 0
    }

    override fun toString(): String = raw

    companion object {
        // Each component is bounded so conversion to Int can never overflow.
        private val STABLE_VERSION = Regex("""\d{4}\.\d{1,2}\.\d{1,2}(?:\.\d{1,9})?""")

        fun parseOrNull(value: String): RuntimeVersion? =
            if (STABLE_VERSION.matches(value)) RuntimeVersion(value) else null
    }
}
