package io.github.oungy.wordnest.ui.chat

import androidx.room.withTransaction
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.oungy.wordnest.data.local.study.StudyDatabase
import io.github.oungy.wordnest.data.local.study.seedFixtures
import io.github.oungy.wordnest.data.wordpacks.OfflineDictionary
import io.github.oungy.wordnest.data.remote.deepseek.*
import io.github.oungy.wordnest.data.security.ApiKeyStore
import io.github.oungy.wordnest.domain.chat.Prompt
import io.github.oungy.wordnest.domain.chat.ContextSelection
import io.github.oungy.wordnest.domain.chat.Effort
import io.github.oungy.wordnest.domain.chat.ModelInfo
import io.github.oungy.wordnest.domain.chat.TokenUsage
import io.github.oungy.wordnest.domain.chat.wordContext
import io.github.oungy.wordnest.domain.reading.localReadings
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TutorControllerTest {
    private class Service : TutorService {
        val prompts = mutableListOf<Prompt>()
        var pause = false
        var readingText = """{"title":"A sign","body":"I notice a sign on the wall whenever I walk to school.","translation":"每次走路上学时，我都会注意到墙上的标志。"}"""
        override suspend fun models(key: String): List<String> {
            if (key == "invalid-test") throw AiFailure(AiIssue.Auth)
            return listOf("fixture-pro", "fixture-flash")
        }

        override suspend fun complete(
            key: String, model: String, prompt: Prompt, reading: Boolean, onPart: (String) -> Unit,
        ): String {
            prompts.add(prompt)
            onPart("Partial")
            if (pause) awaitCancellation()
            return if (reading) readingText else "Answer " + prompts.size
        }
    }

    private suspend fun TutorController.idle(): TutorState = withTimeout(10_000) { state.first { !it.busy && !it.loadingReading } }

    @Test fun draftsStayWithTheirThreadAndOverlongPastesCannotSendAStaleQuestion() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "drafts-controller.db"
        context.deleteDatabase(name)
        val db = StudyDatabase.open(context, name)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val store = ApiKeyStore(context, "wordnest.test.drafts")
        val service = Service()
        try {
            store.clear()
            store.replace("draft-test-key", listOf("deepseek-flash"))
            val tutor = TutorController(scope, db, store, OfflineDictionary(context.assets, db.libraryDao()), service)
            tutor.idle()
            val word = ContextSelection("aisle", "aisle n. 过道")
            val article = ContextSelection("Study", "temporary evidence", true)
            val editor = TextFieldValue("Main question", TextRange(1, 4))
            tutor.newConversation(word)
            tutor.editQuestion(editor)
            tutor.allowSearch(true)
            tutor.beginTemporary(article)
            assertEquals("", tutor.question.value.text)
            assertFalse(tutor.state.value.allowSearch)
            tutor.setQuestion("Article only")
            tutor.endTemporary()
            assertEquals(editor, tutor.question.value.field)
            assertEquals(word, tutor.state.value.context)
            tutor.beginTemporary(article)
            assertEquals("Article only", tutor.question.value.text)
            tutor.send("Article only", true)
            val first = tutor.idle().conversation!!.id
            tutor.setQuestion("Article follow-up")
            tutor.endTemporary()
            assertEquals(editor, tutor.question.value.field)
            tutor.newConversation()
            val unsent = tutor.savedDrafts.value.values.single { it.unsent }.id
            tutor.openDraft(unsent)
            assertEquals(editor, tutor.question.value.field)
            assertEquals(word, tutor.state.value.context)
            tutor.setQuestion("A".repeat(2001))
            tutor.editQuestion(editor.copy(selection = TextRange.Zero))
            tutor.send(editor.text, true)
            assertTrue(tutor.question.value.rejected)
            assertEquals(1, service.prompts.size)
            tutor.keepQuestion()
            tutor.send(editor.text, true)
            val second = tutor.idle().conversation!!.id
            assertFalse(service.prompts.last().messages.any { "temporary evidence" in it.text })
            tutor.setQuestion("Main follow-up")
            tutor.openThread(first)
            tutor.idle()
            assertEquals("Article follow-up", tutor.question.value.text)
            tutor.openThread(second)
            tutor.idle()
            assertEquals("Main follow-up", tutor.question.value.text)
            tutor.beginTemporary(article)
            tutor.deleteThread(second)
            tutor.idle()
            tutor.endTemporary()
            assertNull(tutor.state.value.conversation)
            assertEquals("", tutor.question.value.text)
            tutor.newConversation(word)
            tutor.setQuestion("Another")
            tutor.newConversation()
            tutor.resetStudyContext()
            tutor.openDraft(tutor.savedDrafts.value.values.single { it.unsent }.id)
            assertEquals(ContextSelection(), tutor.state.value.context)
            assertEquals("Another", tutor.question.value.text)
        } finally {
            scope.cancel()
            store.clear()
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun preferredEffortSurvivesStopSendHistorySwitchAndReopening() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "effort-controller.db"
        context.deleteDatabase(name)
        val db = StudyDatabase.open(context, name)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val store = ApiKeyStore(context, "wordnest.test.effort")
        val calls = mutableListOf<Effort>()
        val prompts = mutableListOf<Prompt>()
        val checks = mutableListOf<Boolean>()
        var fail: AiIssue? = null
        val service = object : TutorService {
            override suspend fun models(key: String) = listOf("deepseek-flash", "unknown")
            override suspend fun complete(
                key: String, model: String, prompt: Prompt, reading: Boolean, onPart: (String) -> Unit,
            ): String {
                checks.add(reading)
                return "Connection OK"
            }

            override suspend fun chat(
                key: String, model: ModelInfo, prompt: Prompt, effort: Effort,
                onThinking: () -> Unit, onUsage: (TokenUsage) -> Unit, onPart: (String) -> Unit,
            ): String {
                calls.add(effort)
                prompts.add(prompt)
                if (effort != Effort.Quick) onThinking()
                if (calls.size == 1) awaitCancellation()
                onPart("Hello")
                onPart(" there")
                onUsage(TokenUsage(104, 90, 2))
                fail?.let { throw AiFailure(it) }
                return "Hello there"
            }
        }
        try {
            store.clear()
            val tutor = TutorController(scope, db, store, OfflineDictionary(context.assets, db.libraryDao()), service)
            tutor.idle()
            tutor.configure("synthetic-example-only")
            tutor.idle()
            tutor.selectEffort(Effort.Max)
            tutor.checkService()
            assertEquals(Effort.Max, tutor.idle().effort)
            assertEquals(listOf(false), checks)
            tutor.send("Explain book", true)
            val active = withTimeout(8_000) { tutor.state.first { it.thinking } }
            assertEquals(Effort.Max, active.activeEffort)
            assertEquals(Effort.Max, active.effort)
            assertTrue(tutor.draft.value.isEmpty())
            tutor.selectEffort(Effort.Low)
            tutor.choose("unknown")
            tutor.cancel()
            val stopped = tutor.idle()
            assertEquals(AiIssue.Cancelled, stopped.error)
            assertEquals("deepseek-flash", stopped.service.model)
            assertEquals(Effort.Max, stopped.effort)
            assertTrue(stopped.messages.single().answer.isEmpty())
            assertFalse(stopped.messages.single().complete)
            tutor.selectEffort(Effort.Quick)
            tutor.send("Explain book", true, detailed = true)
            assertTrue(tutor.idle().messages.last().complete)
            assertTrue(prompts.last().messages.first().text.contains("practice question"))
            tutor.selectEffort(Effort.High)
            tutor.send("Explain book", false)
            val saved = tutor.idle().messages.last()
            assertFalse(prompts.last().messages.first().text.contains("practice question"))
            assertEquals("High", saved.effort)
            assertEquals(104, saved.completionTokens)
            assertEquals(90, saved.reasoningTokens)
            assertEquals(2, saved.safetyTokens)
            tutor.selectEffort(Effort.Low)
            fail = AiIssue.Length
            tutor.send("Explain book", true)
            val cut = tutor.idle()
            assertEquals(AiIssue.Length, cut.error)
            assertEquals("Hello there", cut.messages.last().answer)
            assertFalse(cut.messages.last().complete)
            assertEquals(Effort.Low, cut.effort)
            assertEquals(listOf(Effort.Max, Effort.Quick, Effort.High, Effort.Low), calls)
            val thread = cut.conversation!!.id
            tutor.selectEffort(Effort.High)
            tutor.newConversation()
            assertEquals(Effort.High, tutor.state.value.effort)
            tutor.openThread(thread)
            assertEquals(Effort.High, tutor.idle().effort)
            assertEquals(cut.messages, tutor.idle().messages)
            tutor.selectEffort(Effort.Max)
            tutor.choose("unknown")
            assertEquals(Effort.Quick, tutor.idle().effort)
            tutor.selectEffort(Effort.Low)
            tutor.allowSearch(true)
            assertFalse(tutor.state.value.allowSearch)
            assertEquals(Effort.Quick, tutor.state.value.effort)
            assertEquals(Effort.Max, tutor.state.value.preferred)
            tutor.choose("deepseek-flash")
            assertEquals(Effort.Max, tutor.idle().effort)
            val reopened = TutorController(scope, db, ApiKeyStore(context, "wordnest.test.effort"),
                OfflineDictionary(context.assets, db.libraryDao()), service)
            assertEquals(Effort.Max, reopened.idle().effort)
            reopened.selectEffort(Effort.Quick)
            tutor.refreshService()
            assertEquals(Effort.Quick, withTimeout(8_000) { tutor.state.first { it.effort == Effort.Quick } }.effort)
        } finally {
            scope.cancel()
            store.clear()
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun immediateStopAndASecondWindowCannotReuseStaleConsent() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "chat-windows.db"
        context.deleteDatabase(name)
        val db = StudyDatabase.open(context, name)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val alias = "wordnest.test.windows"
        val store = ApiKeyStore(context, alias)
        val other = ApiKeyStore(context, alias)
        val service = Service()
        val models = listOf("deepseek-flash")
        try {
            store.clear()
            store.replace("first-synthetic-secret", models)
            val tutor = TutorController(scope, db, store, OfflineDictionary(context.assets, db.libraryDao()), service)
            tutor.idle()
            val question = "Where is the aisle?"
            tutor.setQuestion(question)
            tutor.selectEffort(Effort.Max)
            db.withTransaction {
                withContext(Dispatchers.Main) {
                    tutor.send(question, true)
                    tutor.cancel()
                }
            }
            assertEquals(Effort.Max, tutor.idle().effort)
            assertEquals(question, tutor.question.value.text)
            assertTrue(service.prompts.isEmpty())
            tutor.clearServiceError()
            assertEquals(AiIssue.Cancelled, tutor.state.value.error)
            tutor.selectEffort(Effort.High)
            other.replace("second-synthetic-secret", models)
            tutor.send(question, true)
            assertEquals(AiIssue.ServiceChanged, tutor.idle().error)
            assertEquals(question, tutor.question.value.text)
            assertEquals(Effort.High, tutor.state.value.effort)
            tutor.selectEffort(Effort.Quick)
            assertTrue(service.prompts.isEmpty())
            service.pause = true
            tutor.send(question, true)
            withTimeout(8_000) { tutor.draft.first { it.isNotEmpty() } }
            tutor.cancel()
            val thread = checkNotNull(tutor.idle().conversation)
            tutor.setQuestion(question)
            service.pause = false
            tutor.send(question, true, retry = true)
            assertTrue(tutor.idle().messages.last().complete)
            assertEquals(question, tutor.question.value.text)
            db.journal().deleteConversation(thread.id)
            tutor.send(question, true, retry = true)
            val closed = tutor.idle()
            assertEquals(AiIssue.ThreadChanged, closed.error)
            assertTrue(closed.messages.isEmpty())
            assertNull(db.journal().conversation(thread.id))
            assertEquals(2, service.prompts.size)
            assertEquals(question, tutor.question.value.text)
            tutor.selectEffort(Effort.High)
            other.replace("third-synthetic-secret", listOf("another-model"))
            tutor.refreshService()
            val reset = withTimeout(8_000) { tutor.state.first { !it.service.ready } }
            assertTrue(reset.service.hasKey)
            assertEquals(Effort.Quick, reset.effort)
        } finally {
            scope.cancel()
            store.clear()
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun isolatedKeyChatCancelRetryReadingAndOfflineReopen() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "tutor-fixture.db"
        context.deleteDatabase(name)
        val db = StudyDatabase.open(context, name)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val store = ApiKeyStore(context, "wordnest.test.tutor")
        val service = Service()
        val key = "fixture-secret-example"
        try {
            store.clear()
            val tutor = TutorController(scope, db, store, OfflineDictionary(context.assets, db.libraryDao()), service)
            for (local in localReadings) {
                tutor.read(local.article.id)
                val reading = tutor.idle().reading!!
                assertEquals(local.article.title, local.ids.size, reading.words.size)
                assertTrue(reading.words.all { it.id.startsWith("atlas-") })
                assertTrue(reading.missing.isEmpty())
            }
            tutor.closeReading()
            assertTrue(db.studyDao().packProgress().isEmpty())
            assertTrue(db.libraryDao().pick("*", "", 0L, 1).isEmpty())
            db.seedFixtures()
            assertFalse(tutor.idle().service.ready)
            tutor.configure(key)
            assertEquals("fixture-flash", tutor.idle().service.model)
            assertEquals(key, store.secret())
            val prefs = context.getSharedPreferences("wordnest.test.tutor", 0)
            assertFalse(prefs.all.values.any { it.toString().contains(key) })
            tutor.configure("invalid-test")
            assertEquals(AiIssue.Auth, tutor.idle().error)
            assertEquals(key, store.secret())
            tutor.choose("fixture-pro")
            assertEquals("fixture-pro", tutor.idle().service.model)
            tutor.send(key, true)
            assertEquals(AiIssue.Sensitive, tutor.idle().error)
            assertTrue(db.journal().history().first().isEmpty())
            val words = db.studyDao().wordsById(listOf("notice-verb", "book-noun"))
            tutor.newConversation(wordContext(words))
            tutor.setQuestion("First")
            tutor.send("First", true)
            val thread = tutor.idle().conversation!!
            assertEquals("", tutor.question.value.text)
            tutor.send("Next", false, detailed = true)
            assertEquals(2, tutor.idle().messages.size)
            assertTrue(service.prompts.last().messages.first().text.contains("practice question"))
            assertTrue(service.prompts.last().messages.first().text.contains("Explain in English"))
            assertTrue(service.prompts.last().messages.any { it.text == "Answer 1" })
            service.pause = true
            tutor.send("Again", true)
            withTimeout(5000) { tutor.draft.first { it.isNotBlank() } }
            tutor.read(localReadings.first().article.id)
            withTimeout(5000) { tutor.state.first { it.reading != null } }
            assertTrue(tutor.state.value.busy)
            tutor.closeReading()
            tutor.cancel()
            assertEquals(AiIssue.Cancelled, tutor.idle().error)
            assertFalse(db.journal().messages(thread.id).last().complete)
            service.pause = false
            tutor.send("Again", true)
            assertTrue(tutor.idle().messages.last().complete)
            assertFalse(service.prompts.last().messages.any { it.text == "Partial" })
            tutor.newConversation()
            tutor.openThread(thread.id)
            assertEquals(4, tutor.idle().messages.size)
            assertEquals(wordContext(words), tutor.idle().context)
            service.pause = true
            tutor.generate(words, "School", "B1")
            tutor.cancel()
            tutor.idle()
            assertTrue(db.journal().articles().first().isEmpty())
            service.pause = false
            tutor.generate(words, "School", "B1")
            val generated = tutor.idle().reading!!
            assertEquals(listOf("book"), generated.missing.map { it.spelling })
            tutor.closeReading()
            service.readingText = """{"bad":true}"""
            tutor.generate(words, "School", "B1")
            assertEquals(AiIssue.Invalid, tutor.idle().error)
            assertEquals(1, db.journal().articles().first().size)
            tutor.forget()
            assertFalse(tutor.idle().service.ready)
            assertTrue(prefs.all.isEmpty())
            tutor.read(generated.article.id)
            assertEquals(generated, tutor.idle().reading)
            assertEquals(40, localReadings.flatMap { it.ids }.toSet().size)
            for (local in localReadings) {
                tutor.read(local.article.id)
                val reading = tutor.idle().reading!!
                assertTrue(reading.missing.isEmpty())
                assertEquals(local.ids.size, reading.words.size)
            }
            tutor.deleteThread(thread.id)
            tutor.idle()
            assertTrue(db.journal().messages(thread.id).isEmpty())
            tutor.deleteArticle(generated.article.id)
            tutor.idle()
            assertTrue(db.journal().articleWords(generated.article.id).isEmpty())
        } finally {
            scope.cancel()
            store.clear()
            db.close()
            context.deleteDatabase(name)
        }
    }
}
