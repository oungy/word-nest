package io.github.oungy.wordnest.domain.chat

import java.net.URI
import java.net.URISyntaxException
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

internal const val WEB_MODEL = "deepseek-flash"

internal enum class SearchOutcome { Unused, Cited, NoSources, Failed, Interrupted }

// Offsets into the exact visible Kotlin String, not code points. End is exclusive.
internal data class Citation(val url: String, val title: String, val date: String?, val start: Int, val end: Int)

internal data class WebEvidence(val outcome: SearchOutcome, val citations: List<Citation> = emptyList())

private val dnsLabel = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
private val dnsSuffix = Regex("[a-z]{2,63}")
private val reserved = setOf("localhost", "local", "localdomain", "internal", "home", "lan", "corp",
    "test", "invalid", "example", "onion", "arpa", "private", "intranet")

private val loopbackNames = listOf("localtest.me", "lvh.me", "nip.io", "xip.io", "sslip.io", "local.gd")
private fun Char.disallowed() = isISOControl() || category == CharCategory.FORMAT || this == '\\'

// Parse only, never resolve a hostname or fetch a URL on the user's behalf.
// Require a single unambiguous DNS authority shared by Java URI and browser parsers.
internal fun publicWebUrl(value: String): Boolean {
    if (value.length !in 10..2048 || value.any { it.isWhitespace() || it.disallowed() }) return false
    val uri = try { URI(value) } catch (_: URISyntaxException) { return false }
    if (uri.schemeSpecificPart.any { it.disallowed() } || uri.fragment?.any { it.disallowed() } == true) return false
    if (looksLikeKey(uri.schemeSpecificPart) || looksLikeKey(uri.fragment.orEmpty())) return false
    val scheme = uri.scheme?.lowercase() ?: return false
    val port = when (scheme) {
        "https" -> 443
        "http" -> 80
        else -> return false
    }
    val host = uri.host?.lowercase() ?: return false
    val authority = uri.rawAuthority?.lowercase() ?: return false
    if (authority != host && authority != "$host:$port") return false
    if (loopbackNames.any { host == it || host.endsWith(".$it") }) return false
    val labels = host.split('.')
    if (host.length > 253 || labels.size < 2 || labels.last() in reserved || !dnsSuffix.matches(labels.last())) return false
    return labels.all { dnsLabel.matches(it) && !it.startsWith("xn--") }
}

internal fun String?.citationDate(): String? {
    if (this == null || length !in 10..35) return null
    return try {
        val date = if (length == 10) LocalDate.parse(this) else OffsetDateTime.parse(this).toLocalDate()
        date.takeIf { it.year in 1..9999 }?.toString()
    } catch (_: DateTimeParseException) {
        null
    }
}

internal fun String?.citationTitle(): String? = this?.trim()?.takeIf { title ->
    title.length in 1..240 && title.none { it.isISOControl() || it.category == CharCategory.FORMAT } &&
        !looksLikeKey(title)
}

internal fun Citation.validFor(answer: String?): Boolean {
    if (start < 0 || end <= start || end > 32_000 || !publicWebUrl(url) ||
        title.citationTitle() != title || date.citationDate() != date) return false
    if (answer == null) return true
    return end <= answer.length && !answer[start].isLowSurrogate() && !answer[end - 1].isHighSurrogate() &&
        answer.substring(start, end).isNotBlank()
}
