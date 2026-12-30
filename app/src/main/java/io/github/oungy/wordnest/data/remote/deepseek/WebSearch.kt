package io.github.oungy.wordnest.data.remote.deepseek

import com.google.gson.JsonObject
import io.github.oungy.wordnest.domain.chat.Citation
import io.github.oungy.wordnest.domain.chat.SearchOutcome
import io.github.oungy.wordnest.domain.chat.TokenUsage
import io.github.oungy.wordnest.domain.chat.WebEvidence
import io.github.oungy.wordnest.domain.chat.citationDate
import io.github.oungy.wordnest.domain.chat.citationTitle
import io.github.oungy.wordnest.domain.chat.publicWebUrl
import io.github.oungy.wordnest.domain.chat.validFor
import java.io.BufferedReader
import java.net.URI

internal const val WEB_TOOL = "deepseek_web_search"

internal fun consumeWebStream(
    reader: BufferedReader, key: String, onThinking: () -> Unit, onUsage: (TokenUsage) -> Unit,
    onSearching: (Boolean) -> Unit, emit: (String) -> Unit,
): Pair<String, WebEvidence> {
    val web = WebSearch(key, onSearching)
    try {
        val answer = readEvents(reader, onThinking, onUsage, web, emit)
        return answer to web.evidence()
    } finally {
        web.close()
    }
}

private fun JsonObject.obj(name: String) = get(name)?.takeIf { it.isJsonObject }?.asJsonObject

private fun JsonObject.objects(name: String, limit: Int) =
    get(name)?.takeIf { it.isJsonArray }?.asJsonArray?.asSequence()?.take(limit)
        ?.filter { it.isJsonObject }?.map { it.asJsonObject }.orEmpty()

// Only the last Chat Completions delta is evidence. Progress events can change
// the waiting label, never the list of links. Parallel calls may end out of order.
internal class WebSearch(private val key: String, private val onSearching: (Boolean) -> Unit) {
    private val active = mutableSetOf<String>()
    private var attempted = false
    private var succeeded = false
    private var citations = emptyList<Citation>()

    fun observeUsage(chunk: JsonObject) {
        val usage = chunk.obj("usage")?.obj("server_tool_use") ?: return
        if (listOf("tool_search", "tool_fetch", "tool_image_search").any { (usage.count(it) ?: 0) > 0 }) {
            attempted = true
        }
    }

    fun observeEvent(choice: JsonObject) {
        val event = choice.obj("server_tool_event") ?: return
        val call = event.obj("call") ?: return
        val id = call.text("id")?.takeIf { it.length in 1..256 } ?: return
        if (call.text("type") != WEB_TOOL && id !in active) return
        when (event.text("type")) {
            "call_started" -> {
                attempted = true
                if (active.size >= 128) throw AiFailure(AiIssue.Length)
                if (active.add(id) && active.size == 1) onSearching(true)
            }
            "call_completed" -> {
                attempted = true
                if (call.text("status") == "completed") succeeded = true
                if (active.remove(id) && active.isEmpty()) onSearching(false)
            }
        }
    }

    fun close() {
        if (active.isNotEmpty()) {
            active.clear()
            onSearching(false)
        }
    }

    fun evidence() = when {
        citations.isNotEmpty() -> WebEvidence(SearchOutcome.Cited, citations)
        succeeded -> WebEvidence(SearchOutcome.NoSources)
        attempted -> WebEvidence(SearchOutcome.Failed)
        else -> WebEvidence(SearchOutcome.Unused)
    }

    fun finish(delta: JsonObject?, answer: String) {
        close()
        if (delta == null) return
        val sources = linkedMapOf<String, Source>()
        val ids = mutableSetOf<String>()
        for ((number, step) in delta.objects("server_tool_calls", 64).withIndex()) {
            if (step.count("index") != number) return
            for ((index, call) in step.objects("calls", 128).withIndex()) {
                if (call.text("type") != WEB_TOOL) continue
                attempted = true
                val id = call.text("id")?.takeIf { it.length in 1..256 } ?: return
                // Ambiguous numbering invalidates the link set, not the visible answer.
                if (call.count("index") != index || !ids.add(id) || ids.size > 128) return
                if (call.text("status") != "completed" || call.obj("error") != null) continue
                succeeded = true
                for (source in call.objects("sources", 512)) {
                    if (source.text("type") == "url") sources.accept(source)
                }
                call.obj("page")?.let { sources.accept(it) }
            }
        }
        if (sources.isEmpty()) return
        val points = answer.codePointCount(0, answer.length)
        val result = mutableListOf<Citation>()
        for (annotation in delta.objects("annotations", 256)) {
            if (annotation.text("type") != "url_citation") continue
            val ref = annotation.obj("url_citation") ?: continue
            val url = ref.text("url") ?: continue
            val source = sources[url] ?: continue
            val start = ref.count("start_index") ?: continue
            val end = ref.count("end_index") ?: continue
            if (start >= end || end > points) continue
            val title = source.title ?: safeTitle(ref, url) ?: URI(url).host
            val citation = Citation(url, title, source.date,
                answer.offsetByCodePoints(0, start), answer.offsetByCodePoints(0, end))
            if (citation.validFor(answer) && result.none {
                it.url == url && it.start == citation.start && it.end == citation.end
            }) result.add(citation)
            if (result.size >= 32) break
        }
        citations = result.sortedBy { it.start }
    }

    private data class Source(val title: String?, val date: String?)

    private fun safeTitle(item: JsonObject, url: String) =
        item.text("title").citationTitle()?.takeUnless { it == url || it.contains(key) }

    private fun MutableMap<String, Source>.accept(item: JsonObject) {
        if (size >= 512) return
        val url = item.text("url") ?: return
        if (url in this || !publicWebUrl(url) || url.contains(key)) return
        val parsed = URI(url)
        if (parsed.schemeSpecificPart.contains(key) || parsed.fragment.orEmpty().contains(key)) return
        put(url, Source(safeTitle(item, url), item.text("published_at").citationDate()))
    }
}
