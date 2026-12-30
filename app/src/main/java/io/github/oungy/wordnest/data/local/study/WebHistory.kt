package io.github.oungy.wordnest.data.local.study

import com.google.gson.JsonArray
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import io.github.oungy.wordnest.domain.chat.Citation
import io.github.oungy.wordnest.domain.chat.SearchOutcome
import io.github.oungy.wordnest.domain.chat.WEB_MODEL
import io.github.oungy.wordnest.domain.chat.WebEvidence
import io.github.oungy.wordnest.domain.chat.citationDate
import io.github.oungy.wordnest.domain.chat.validFor

private const val Version = 1
private const val MaxReferences = 32
private const val MaxHistoryChars = 131_072

private fun WebEvidence.checked(answer: String?): WebEvidence {
    if (outcome != SearchOutcome.Cited) return WebEvidence(outcome)
    val safe = citations.asSequence()
        .map { it.copy(date = it.date.citationDate()) }
        .filter { it.validFor(answer) }
        .distinctBy { Triple(it.url, it.start, it.end) }
        .take(MaxReferences)
        .toList()
    return if (safe.isEmpty()) WebEvidence(SearchOutcome.NoSources) else WebEvidence(outcome, safe)
}

// Fixed local schema: [version, outcome, [[url, title, date, start, end], ...]].
// Never serialize a tool event, search terms, quoted passage, or hidden reasoning.
internal fun WebEvidence.encodeHistory(): String {
    val evidence = checked(null)
    return JsonArray().apply {
        add(Version)
        add(evidence.outcome.name)
        add(JsonArray().apply {
            for (item in evidence.citations) add(JsonArray().apply {
                add(item.url)
                add(item.title)
                add(item.date.orEmpty())
                add(item.start)
                add(item.end)
            })
        })
    }.toString()
}

// A bad or unsupported metadata row must not prevent opening the conversation.
// Re-check offsets against this exact answer. Never clamp malformed UTF-16 ranges.
internal fun Exchange.webEvidence(): WebEvidence? {
    val raw = webHistory ?: return null
    if (model != WEB_MODEL || raw.length !in 1..MaxHistoryChars) return null
    return runCatching {
        JsonReader(raw.reader()).use { reader ->
            reader.strictness = Strictness.STRICT
            fun text(): String {
                require(reader.peek() == JsonToken.STRING)
                return reader.nextString()
            }
            fun number(): Int {
                require(reader.peek() == JsonToken.NUMBER)
                return reader.nextString().toInt()
            }
            reader.beginArray()
            require(number() == Version)
            val outcome = SearchOutcome.valueOf(text())
            reader.beginArray()
            val references = buildList {
                while (reader.hasNext()) {
                    require(size < MaxReferences)
                    reader.beginArray()
                    add(Citation(text(), text(), text(), number(), number()))
                    reader.endArray()
                }
            }
            reader.endArray()
            reader.endArray()
            require(reader.peek() == JsonToken.END_DOCUMENT)
            if (complete) WebEvidence(outcome, references).checked(answer)
            else WebEvidence(SearchOutcome.Interrupted)
        }
    }.getOrNull()
}
