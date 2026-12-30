package io.github.oungy.wordnest.data.local.study

import io.github.oungy.wordnest.domain.chat.Citation
import io.github.oungy.wordnest.domain.chat.SearchOutcome
import io.github.oungy.wordnest.domain.chat.WEB_MODEL
import io.github.oungy.wordnest.domain.chat.WebEvidence
import io.github.oungy.wordnest.domain.chat.chatPrompt
import io.github.oungy.wordnest.domain.chat.ContextSelection
import org.junit.Assert.*
import org.junit.Test

class WebHistoryTest {
    private val row = Exchange("r", "t", "How?", "中文😊 test", WEB_MODEL, true)
    private val ref = Citation("https://example.com/source", "English reference", "2024-02-29", 0, 4)
    private val empty = WebEvidence(SearchOutcome.NoSources)

    private fun saved(vararg items: Citation): Exchange = row.copy(
        webHistory = WebEvidence(SearchOutcome.Cited, items.toList()).encodeHistory(),
    )

    @Test fun oldAndInvalidDataNeverCreateACitation() {
        for (text in listOf(null, "", "{", "{}", "[]", "[] trailing", "[".repeat(150_000))) {
            assertNull(row.copy(webHistory = text).webEvidence())
        }
        val raw = saved(ref).webHistory!!
        assertNull(row.copy(webHistory = raw.dropLast(1)).webEvidence())
        assertNull(row.copy(webHistory = raw + "[]").webEvidence())
        assertNull(row.copy(webHistory = raw.replace("Cited", "FutureState")).webEvidence())
    }

    @Test fun deduplicatesOnlyMatchingUrlsAndRangesAndKeepsSourcesOutOfTheNextPrompt() {
        val second = ref.copy(start = 5, end = 9)
        val other = ref.copy(url = "http://example.org/other", date = null)
        val message = saved(ref, ref.copy(title = "Duplicate"), second, other)
        val result = message.webEvidence()!!
        assertEquals(SearchOutcome.Cited, result.outcome)
        assertEquals(listOf(ref, second, other), result.citations)
        assertEquals("中文😊", message.answer.substring(result.citations.first().start, result.citations.first().end))
        val prompt = chatPrompt(ContextSelection(), listOf(message), "And then?", true)
        assertEquals(listOf(message.question, message.answer, "And then?"), prompt.messages.drop(1).map { it.text })
    }

    @Test fun missingOrInvalidLocationsNeverGetClampedOntoAnUnrelatedPassage() {
        for ((start, end) in listOf(-1 to 2, 1 to 1, 2 to 3, 3 to 4, 4 to 5, 0 to 10, 1 to Int.MAX_VALUE)) {
            assertEquals(empty, saved(ref.copy(start = start, end = end)).webEvidence())
        }
        assertEquals(empty, saved(ref).copy(answer = "中文").webEvidence())
        assertEquals(WebEvidence(SearchOutcome.Interrupted), saved(ref).copy(complete = false).webEvidence())
        assertNull(row.copy(complete = false).webEvidence())
    }

    @Test fun onlyValidWebReferencesSurviveBothEncodingAndReading() {
        val unsafe = ref.copy(url = "file:///not-a-web-page")
        val valid = saved(unsafe, ref)
        assertFalse(valid.webHistory!!.contains(unsafe.url))
        assertEquals(listOf(ref), valid.webEvidence()!!.citations)
        for (url in listOf("http://localhost/data", "javascript:doSomething()", "https://secret@example.org/")) {
            val tampered = valid.webHistory!!.replace(ref.url, url)
            assertEquals(empty, row.copy(webHistory = tampered).webEvidence())
        }
        val invalidDate = valid.webHistory!!.replace("2024-02-29", "2025-02-29")
        assertNull(row.copy(webHistory = invalidDate).webEvidence()!!.citations.single().date)
    }

    @Test fun onlyCitedAnswersCarrySourcesAndStorageIsBounded() {
        for (outcome in SearchOutcome.entries.filter { it != SearchOutcome.Cited }) {
            val metadata = WebEvidence(outcome, listOf(ref)).encodeHistory()
            assertFalse(metadata.contains(ref.url))
            assertEquals(WebEvidence(outcome), row.copy(webHistory = metadata).webEvidence())
        }
        val many = List(48) { ref.copy(url = ref.url + it) }
        assertEquals(many.take(32), saved(*many.toTypedArray()).webEvidence()!!.citations)
    }
}
