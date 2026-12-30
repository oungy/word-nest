package io.github.oungy.wordnest.data.remote.deepseek

import io.github.oungy.wordnest.domain.chat.*
import org.junit.Assert.*
import org.junit.Test

class WebSearchTest {
    private val model = ModelInfo(WEB_MODEL)
    private val prompt = Prompt(listOf(Message("user", "Which word?")))
    private val first = "https://english.example.org/lesson"
    private val second = "https://example.com/articles/2"
    private val start = """{"index":0,"type":"deepseek_web_search","kind":"search","id":"s0","action":{"type":"search","queries":["private query"]}}"""
    private val source = """{"type":"url","url":"$first","title":"Lesson","published_at":"2026-01-02T03:04:05+00:00","snippet":"private snippet"}"""
    private val search = start.dropLast(1) + ""","status":"completed","sources":[$source]}"""
    private val page = """{"index":1,"type":"deepseek_web_search","kind":"deep_search","id":"s1","status":"completed","action":{"type":"open_page","url":"$second"},"page":{"url":"$second","title":"","published_at":"2025-02-29"}}"""
    private val done = "data: [DONE]\n\n"
    private fun event(type: String, call: String): String =
        """data: {"choices":[{"delta":{},"server_tool_event":{"type":"$type","step":0,"call":$call}}]}""" + "\n\n"
    private fun annotation(url: String = first, from: Int = 1, to: Int = 3) =
        """{"type":"url_citation","url_citation":{"url":"$url","title":"","start_index":$from,"end_index":$to}}"""
    private fun final(calls: String = search, citations: String = annotation()): String {
        val delta = """{"content":"好📚词。","server_tool_calls":[{"index":0,"reasoning_content":"private","calls":[$calls]}],"annotations":[$citations]}"""
        return """data: {"choices":[{"delta":$delta,"finish_reason":"stop"}]}""" + "\n\n" + done
    }

    private fun read(raw: String, activity: (Boolean) -> Unit = {}) =
        consumeWebStream(raw.reader().buffered(), "synthetic-key", {}, {}, activity, {})

    @Test fun onlyExplicitSearchOnFlashCanDeclareOneServerTool() {
        val body = strictObject(searchBody(model, prompt, Effort.High))
        assertEquals("deepseek_web_search", body["tools"].asJsonArray.single().asJsonObject.text("type"))
        assertFalse(body.has("response_format") || body.has("tool_choice") || body.has("web_search_options"))
        assertEquals("high", body.text("reasoning_effort"))
        assertEquals("disabled", strictObject(searchBody(model, prompt, Effort.Quick))["thinking"].asJsonObject.text("type"))
        assertFalse(strictObject(requestBody(model, prompt, Effort.High)).has("tools"))
        for (id in listOf("deepseek-v4-flash", "deepseek-v4-pro", "new-model")) {
            assertThrows(AiFailure::class.java) { searchBody(ModelInfo(id), prompt, Effort.Quick) }
        }
    }

    @Test fun onlyTheFinalStructuredSourcesCanCiteUnicodeText() {
        val actions = mutableListOf<Boolean>()
        val raw = event("call_started", start) + event("call_started", page) +
            event("call_completed", search) + event("call_completed", page) +
            final("$search,$page", listOf(annotation(), annotation(), annotation(second), annotation(first, 3, 4)).joinToString())
        val (answer, result) = read(raw, actions::add)
        assertEquals("好📚词。", answer)
        assertEquals(listOf(true, false), actions)
        assertEquals(SearchOutcome.Cited, result.outcome)
        assertEquals(3, result.citations.size)
        assertEquals(Citation(first, "Lesson", "2026-01-02", 1, 4), result.citations.first())
        assertEquals(Citation(second, "example.com", null, 1, 4), result.citations[1])
        assertEquals("。", answer.substring(result.citations[2].start, result.citations[2].end))
        assertFalse(result.toString().contains("private"))
    }

    @Test fun permissionIsNotEvidenceAndIntermediateResultsCannotInventCitations() {
        val unused = """data: {"choices":[{"delta":{"content":"Answer."},"finish_reason":"stop"}]}""" + "\n\n" + done
        assertEquals(SearchOutcome.Unused, read(unused) { fail() }.second.outcome)
        assertEquals(SearchOutcome.NoSources, read(final(citations = "")).second.outcome)
        assertEquals(SearchOutcome.NoSources, read(event("call_completed", search) + final(calls = "")).second.outcome)
        assertEquals(SearchOutcome.Failed, read(final(search.replace("completed", "failed"))).second.outcome)
        assertEquals(SearchOutcome.Failed, read(event("call_started", start) + unused).second.outcome)
        assertTrue(read(final(search.replace("deepseek_web_search", "deepseek_read_url"))).second.citations.isEmpty())
    }

    @Test fun ambiguousNumberingInvalidRangesAndUnknownLinksAreNeverAttached() {
        val citations = listOf(annotation(second), annotation(first, -1, 1), annotation(first, 1, 5),
            annotation(first, 1, 1), annotation(first, 2, 0), annotation().replace(":1,", ":1.5,"))
        assertEquals(SearchOutcome.NoSources, read(final(citations = citations.joinToString())).second.outcome)
        assertTrue(read(final("$search,$search")).second.citations.isEmpty())
        assertTrue(read(final("$search," + page.replace("s1", "s0"))).second.citations.isEmpty())
        assertTrue(read(final("$search," + page.replace("index\":1", "index\":0"))).second.citations.isEmpty())
        assertTrue(read(final().replace(first, "http://127.0.0.1/")).second.citations.isEmpty())
        assertTrue(read(final().replace(first, "$first?key=synthetic-key")).second.citations.isEmpty())
        assertTrue(read(final().replace("Lesson", "synthetic-key")).second.citations.none { it.title.contains("synthetic-key") })
    }

    @Test fun linksCannotUseLocalAddressesAlternateAuthoritiesOrNonWebSchemes() {
        for (link in listOf(first, second, "https://www.example.com:443/a?x=1", "http://example.org/词条#code")) {
            assertTrue(link, publicWebUrl(link))
        }
        for (link in listOf("javascript:alert(1)", "https://good.org@other.org/", "file:///tmp/x",
            "https://example.com:8443/", "https://evil.org\\@example.com/", "http://localhost/",
            "https://node.local", "https://localtest.me/a", "https://127.0.0.1.nip.io", "http://router.lan",
            "https://127.1/", "https://192.168.1.1", "http://[::1]", "http://0x7f000001", "http://2130706433",
            "https://xn--pple-43d.com", "https://a.b%2ec", "https://a.b./", "$first%0a", "$first\u202e",
            "$first?key=sk-" + "x".repeat(18))) {
            assertFalse(link, publicWebUrl(link))
        }
    }

    @Test fun errorWithoutDoneClosesSearchAndCannotTurnIntoSuccess() {
        val activity = mutableListOf<Boolean>()
        val raw = event("call_started", start) +
            """data: {"choices":[],"error":{"message":"private"},"usage":{"completion_tokens":7}}""" + "\n\n"
        val usage = mutableListOf<TokenUsage>()
        val error = assertThrows(AiFailure::class.java) {
            consumeWebStream(raw.reader().buffered(), "synthetic-key", {}, usage::add, activity::add) {}
        }
        assertEquals(AiIssue.Interrupted, error.issue)
        assertNull(error.message)
        assertEquals(listOf(true, false), activity)
        assertEquals(listOf(TokenUsage(7, null, null)), usage)
        assertThrows(AiFailure::class.java) { read(final().removeSuffix(done)) }
    }

    @Test fun referencesMayShareAnAnchorButOnlyThirtyTwoAreRetained() {
        val pages = (1..40).map { "$first/$it" }
        val sources = pages.joinToString { source.replace(first, it) }
        val response = final(search.replace(source, sources), pages.joinToString { annotation(it) })
        val citations = read(response).second.citations
        assertEquals(pages.take(32), citations.map { it.url })
        assertTrue(citations.all { it.start == 1 && it.end == 4 })
    }

    @Test fun laterStepsCanReusePositionZeroWithNewIds() {
        val next = page.replace("\"index\":1", "\"index\":0")
        val split = search + "]},{\"index\":1,\"calls\":[" + next
        val refs = annotation() + "," + annotation(second)
        assertEquals(listOf(first, second), read(final(split, refs)).second.citations.map { it.url })
    }

    @Test fun searchAllowsALargerTerminalEventButRetainsHardLimits() {
        val raw = final().replace("private snippet", "a".repeat(200_000))
        assertEquals(SearchOutcome.Cited, read(raw).second.outcome)
        assertThrows(AiFailure::class.java) { consumeStream(raw.reader().buffered()) {} }
        val tooBig = final().replace("private snippet", "a".repeat(1_048_577))
        assertEquals(AiIssue.Length, assertThrows(AiFailure::class.java) { read(tooBig) }.issue)
    }
}
