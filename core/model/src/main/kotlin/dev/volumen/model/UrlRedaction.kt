package dev.volumen.model

/**
 * Removes credentials and token-bearing URL parts from free-form text before it is
 * shown to the user or written to logs. Only the URL structure is kept so that
 * diagnostics still identify the host and path.
 */
object UrlRedaction {
    private val urlTerminators = charArrayOf('<', '>', '"', '\'')

    fun redact(text: String): String {
        if (text.isEmpty()) return text
        val output = StringBuilder(text.length)
        var cursor = 0
        while (cursor < text.length) {
            val http = text.indexOf("http://", cursor, ignoreCase = true)
            val https = text.indexOf("https://", cursor, ignoreCase = true)
            val start = when {
                http < 0 -> https
                https < 0 -> http
                else -> minOf(http, https)
            }
            if (start < 0) break
            output.append(text, cursor, start)
            var end = start
            while (end < text.length && !text[end].isWhitespace() && text[end] !in urlTerminators) {
                end++
            }
            output.append(redactUrl(text.substring(start, end)))
            cursor = end
        }
        output.append(text, cursor, text.length)
        return output.toString()
    }

    private fun redactUrl(url: String): String {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return url
        val scheme = url.substring(0, schemeEnd + 3)
        var rest = url.substring(schemeEnd + 3)

        var fragment: String? = null
        val hashIndex = rest.indexOf('#')
        if (hashIndex >= 0) {
            fragment = "#<redacted>"
            rest = rest.substring(0, hashIndex)
        }
        var query: String? = null
        val queryIndex = rest.indexOf('?')
        if (queryIndex >= 0) {
            query = "?<redacted>"
            rest = rest.substring(0, queryIndex)
        }

        val slashIndex = rest.indexOf('/')
        val authority = if (slashIndex >= 0) rest.substring(0, slashIndex) else rest
        val atIndex = authority.lastIndexOf('@')
        val redactedRest = if (atIndex >= 0) {
            "<redacted>@" + rest.substring(atIndex + 1)
        } else {
            rest
        }
        return buildString {
            append(scheme)
            append(redactedRest)
            query?.let(::append)
            fragment?.let(::append)
        }
    }
}
