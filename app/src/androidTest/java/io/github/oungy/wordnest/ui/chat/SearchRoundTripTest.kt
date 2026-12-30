package io.github.oungy.wordnest.ui.chat

import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.oungy.wordnest.data.local.study.StudyDatabase
import io.github.oungy.wordnest.data.local.study.webEvidence
import io.github.oungy.wordnest.data.remote.deepseek.TutorService
import io.github.oungy.wordnest.data.remote.deepseek.consumeWebStream
import io.github.oungy.wordnest.data.security.ApiKeyStore
import io.github.oungy.wordnest.data.wordpacks.OfflineDictionary
import io.github.oungy.wordnest.domain.chat.*
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SearchRoundTripTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val url = "https://corp.oup.com/news/the-oxford-word-of-the-year-2025-is-rage-bait/"
    private val answer = "📚 牛津大学出版社将 rage bait 选为 2025 年度词。"

    // Synthetic wire example. The source is a public OUP announcement. No live requests.
    private fun fixture(): String {
        val end = answer.codePointCount(0, answer.length)
        val source = """{"type":"url","url":"$url","published_at":"2025-12-01","title":"The Oxford Word of the Year 2025 is rage bait","snippet":"omit-snippet"}"""
        val call = """{"id":"id1","index":0,"type":"deepseek_web_search","kind":"search","action":{"type":"search","queries":["omit-query"]},"status":"completed","sources":[$source]}"""
        val tool = """{"index":0,"calls":[$call],"reasoning_content":"omit-reasoning"}"""
        val annotation = """{"type":"url_citation","url_citation":{"url":"$url","start_index":2,"end_index":$end}}"""
        val delta = """{"content":"$answer","server_tool_calls":[$tool],"annotations":[$annotation]}"""
        return """data: {"choices":[{"delta":$delta,"finish_reason":"stop"}]}""" + "\n\ndata: [DONE]\n\n"
    }

    @Test fun searchIsOneShotAndOnlyVisibleTextIsReusedAfterReopening() = runBlocking {
        val name = "search-" + UUID.randomUUID()
        val db = StudyDatabase.open(app, name)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val store = ApiKeyStore(app, name)
        var searches = 0
        val prompts = mutableListOf<Prompt>()
        val service = object : TutorService {
            override suspend fun models(key: String) = listOf(WEB_MODEL)
            override suspend fun complete(
                key: String, model: String, prompt: Prompt, reading: Boolean, onPart: (String) -> Unit,
            ): String = error("Unexpected completion")
            override suspend fun search(
                key: String, model: ModelInfo, prompt: Prompt, effort: Effort, onThinking: () -> Unit,
                onUsage: (TokenUsage) -> Unit, onSearching: (Boolean) -> Unit, onPart: (String) -> Unit,
            ): Pair<String, WebEvidence> {
                assertEquals(Effort.Low, effort)
                assertTrue(prompt.messages.first().text.contains("Prefer primary"))
                searches++
                return consumeWebStream(fixture().reader().buffered(), key, onThinking, onUsage, onSearching, onPart)
            }
            override suspend fun chat(
                key: String, model: ModelInfo, prompt: Prompt, effort: Effort,
                onThinking: () -> Unit, onUsage: (TokenUsage) -> Unit, onPart: (String) -> Unit,
            ): String {
                prompts.add(prompt)
                assertEquals(Effort.Low, effort)
                return "A follow-up"
            }
        }
        fun controller() = TutorController(scope, db, store, OfflineDictionary(app.assets, db.libraryDao()), service)
        suspend fun TutorController.idle() = withTimeout(10_000) { state.first { !it.busy } }
        try {
            store.replace("test-only-placeholder", listOf(WEB_MODEL))
            val first = controller()
            first.idle()
            first.selectEffort(Effort.Low)
            first.allowSearch(true)
            first.send("Which expression won in 2025?", true)
            val result = first.idle()
            assertFalse(result.allowSearch || result.searching || result.activeSearch)
            val row = result.messages.single()
            assertTrue(row.complete)
            assertFalse(row.webHistory!!.contains("omit-"))
            val thread = row.conversationId
            val second = controller()
            second.idle()
            second.openThread(thread)
            val saved = second.idle().messages.single()
            val citation = saved.webEvidence()!!.citations.single()
            assertEquals(answer.substring(3), saved.answer.substring(citation.start, citation.end))
            assertEquals(url, citation.url)
            assertEquals("2025-12-01", citation.date)
            second.send("Give me an example", true)
            val next = second.idle()
            assertTrue(next.messages.last().complete)
            assertNull(next.messages.last().webHistory)
            assertEquals(1, searches)
            val followUp = prompts.single().messages
            assertTrue(followUp.any { it.text == answer })
            assertFalse(followUp.any { url in it.text || "omit-" in it.text || "[1]" in it.text })
            second.allowSearch(true)
            second.newConversation()
            assertFalse(second.state.value.allowSearch)
            assertEquals(Effort.Low, second.state.value.effort)
        } finally {
            scope.cancel()
            db.close()
            app.deleteDatabase(name)
            store.clear()
            app.deleteSharedPreferences(name)
            app.deleteSharedPreferences("$name.preferences")
        }
    }

    @Test fun browserIntentOnlyForCheckedWebUrlsAndMissingBrowserDoesNotCrash() {
        val intents = mutableListOf<Intent>()
        val target = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) {
                intents.add(intent)
                if (intents.size > 1) throw ActivityNotFoundException()
            }
        }
        assertFalse(openSource(target, "file:///private"))
        assertFalse(openSource(target, "https://user@localhost/"))
        assertTrue(intents.isEmpty())
        assertTrue(openSource(target, url))
        assertEquals(url, intents.single().dataString)
        assertEquals(Intent.ACTION_VIEW, intents.single().action)
        assertTrue(intents.single().hasCategory(Intent.CATEGORY_BROWSABLE))
        assertFalse(openSource(target, url))
    }
}
