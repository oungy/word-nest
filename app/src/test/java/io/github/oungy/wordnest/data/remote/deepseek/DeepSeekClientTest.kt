package io.github.oungy.wordnest.data.remote.deepseek

import io.github.oungy.wordnest.domain.chat.Effort
import io.github.oungy.wordnest.domain.chat.ModelInfo
import io.github.oungy.wordnest.domain.chat.Message
import io.github.oungy.wordnest.domain.chat.Prompt
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URL
import java.security.cert.Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

// No sockets or external accounts. Drive the same HTTP writer, decoder and cancellation
// code as production, replacing only the platform connection.
class DeepSeekClientTest {
    private val key = "synthetic-test-value"
    private val prompt = Prompt(listOf(Message("user", "Explain the verb book.")))

    private class Connection(url: URL, val status: Int, val response: () -> InputStream) : HttpsURLConnection(url) {
        val output = ByteArrayOutputStream()
        val closed = CountDownLatch(1)
        override fun connect() = Unit
        override fun disconnect() { closed.countDown() }
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getOutputStream() = output
        override fun getInputStream(): InputStream = response()
        override fun getErrorStream() = "sensitive service error".byteInputStream()
        override fun getCipherSuite() = "fixture"
        override fun getLocalCertificates() = emptyArray<Certificate>()
        override fun getServerCertificates() = emptyArray<Certificate>()
    }

    @Test fun getModelsAndOneByteAtATimeUtf8Completion() = runBlocking {
        val calls = mutableListOf<Connection>()
        val data = "data: {\"choices\":[{\"delta\":{\"content\":\"预订📖\"}}]}\r\n\r\n" +
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
        val client = DeepSeekClient { url ->
            Connection(url, 200) {
                if (url.path == "/models") """{"data":[{"id":"example-flash"}]}""".byteInputStream()
                else object : FilterInputStream(data.byteInputStream()) {
                    override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(1, len))
                }
            }.also(calls::add)
        }
        val model = client.models(key).single()
        val text = StringBuilder()
        assertEquals("预订📖", client.complete(key, model, prompt) { text.append(it) })
        assertEquals("预订📖", text.toString())
        assertEquals(listOf("GET", "POST"), calls.map { it.requestMethod })
        assertEquals(listOf("/models", "/chat/completions"), calls.map { it.url.path })
        for (call in calls) {
            assertTrue(call.closed.await(2, TimeUnit.SECONDS))
            assertEquals("https", call.url.protocol)
            assertEquals("api.deepseek.com", call.url.host)
            assertEquals("Bearer $key", call.getRequestProperty("Authorization"))
            assertFalse(call.instanceFollowRedirects)
            assertFalse(call.useCaches)
            assertTrue(call.readTimeout > 0 && call.connectTimeout > 0)
        }
        val body = calls.last().output.toString("UTF-8")
        assertFalse(body.contains(key))
        assertEquals("example-flash", strictObject(body).text("model"))
        assertEquals("text/event-stream", calls.last().getRequestProperty("Accept"))
        assertTrue(calls.first().output.size() == 0)
    }

    @Test fun rejectsBadKeyBeforeOpeningAndDoesNotReplayFailures() = runBlocking {
        var calls = 0
        for ((status, expected) in listOf(301 to AiIssue.Request, 401 to AiIssue.Auth,
            402 to AiIssue.Balance, 403 to AiIssue.Forbidden, 429 to AiIssue.RateLimit, 503 to AiIssue.Busy, 200 to AiIssue.Timeout)) {
            val previous = calls
            val client = DeepSeekClient { url ->
                calls++
                Connection(url, status) { throw SocketTimeoutException() }
            }
            val invalid = runCatching { client.models("bad\ninput") }.exceptionOrNull() as AiFailure
            assertEquals(AiIssue.Auth, invalid.issue)
            assertEquals(previous, calls)
            val failure = runCatching { client.complete(key, "example", prompt) }.exceptionOrNull() as AiFailure
            assertEquals(expected, failure.issue)
            assertNull(failure.message)
            assertEquals(previous + 1, calls)
        }
    }

    @Test fun cancellationReleasesBlockedRequest() = runBlocking {
        val reading = CompletableDeferred<Connection>()
        val client = DeepSeekClient { url ->
            lateinit var call: Connection
            call = Connection(url, 200) {
                reading.complete(call)
                check(call.closed.await(3, TimeUnit.SECONDS))
                "".byteInputStream()
            }
            call
        }
        val request = launch { client.complete(key, "example", prompt) }
        val connection = withTimeout(3000) { reading.await() }
        request.cancelAndJoin()
        assertTrue(request.isCancelled)
        assertTrue(connection.closed.await(2, TimeUnit.SECONDS))
    }

    @Test fun sendsTheSamePromptWithAnExplicitOneTimeEffortAndNoTools() = runBlocking {
        val calls = mutableListOf<Connection>()
        val answer = """data: {"choices":[{"delta":{"content":"reserve"},"finish_reason":"stop"}]}""" +
            "\n\ndata: [DONE]\n\n"
        val client = DeepSeekClient { url ->
            Connection(url, 200) { answer.byteInputStream() }.also(calls::add)
        }
        val flash = ModelInfo("deepseek-flash")
        val expected = listOf(null to 1024, "low" to 2048, "high" to 4096, "max" to 8192)
        for ((index, effort) in Effort.entries.withIndex()) {
            val result = client.chat(key, flash, prompt, effort, { fail() }, { fail() }, {})
            assertEquals("reserve", result)
            val call = calls.last()
            val json = strictObject(call.output.toString("UTF-8"))
            assertEquals(flash.id, json.text("model"))
            assertEquals(prompt.messages.first().text, json["messages"].asJsonArray.single().asJsonObject.text("content"))
            assertTrue(json["stream"].asBoolean)
            assertFalse(json.has("tools") || json.has("response_format") || json.has("reasoning_content"))
            val (wire, budget) = expected[index]
            assertEquals(budget, json["max_tokens"].asInt)
            assertEquals(wire, json.text("reasoning_effort"))
            assertEquals(wire != null, json.has("reasoning_effort"))
            assertEquals(if (wire == null) "disabled" else "enabled", json["thinking"].asJsonObject.text("type"))
            assertEquals(listOf(45000, 60000, 90000, 120000)[index], call.readTimeout)
        }
        assertEquals(4, calls.size)
        val rejected = runCatching {
            client.chat(key, flash.copy(supported = setOf(Effort.Quick)), prompt, Effort.High, {}, {}, {})
        }.exceptionOrNull()
        assertEquals(AiIssue.Request, (rejected as AiFailure).issue)
        assertEquals(4, calls.size)
    }

    @Test fun readingAndConnectionChecksRespectAccountLimitsWithoutEnablingThinking() = runBlocking {
        val calls = mutableListOf<Connection>()
        val answer = """data: {"choices":[{"delta":{"content":"ok"},"finish_reason":"stop"}]}""" +
            "\n\ndata: [DONE]\n\n"
        val client: TutorService = DeepSeekClient { url ->
            Connection(url, 200) { answer.byteInputStream() }.also(calls::add)
        }
        for (cap in listOf(512, 1400, 2500, null)) {
            val model = ModelInfo("deepseek-flash", maxOutputTokens = cap)
            for (reading in listOf(false, true)) {
                if (reading) client.complete(key, model, prompt, reading = true)
                else client.complete(key, model, prompt)
                val json = strictObject(calls.last().output.toString("UTF-8"))
                val ceiling = if (reading) 1800 else 1024
                assertEquals(minOf(ceiling, cap ?: ceiling), json["max_tokens"].asInt)
                assertEquals("disabled", json["thinking"].asJsonObject.text("type"))
                assertFalse(json.has("reasoning_effort"))
                assertEquals(reading, json.has("response_format"))
            }
        }
        assertEquals(8, calls.size)
    }

    @Test fun streamLossAndHardByteLimitNeverProduceACompleteAnswer() = runBlocking {
        for (issue in listOf(AiIssue.Length, AiIssue.Interrupted)) {
            val client = DeepSeekClient { url ->
                Connection(url, 200) {
                    if (issue == AiIssue.Length) (":" + "a".repeat(999) + "\n").repeat(4000).byteInputStream()
                    else object : InputStream() {
                        override fun read(): Int = throw IOException("private stream error")
                    }
                }
            }
            val error = runCatching {
                client.chat(key, ModelInfo("deepseek-flash"), prompt, Effort.Max, {}, {}, {})
            }.exceptionOrNull() as AiFailure
            assertEquals(issue, error.issue)
            assertNull(error.message)
            assertNull(error.cause)
        }
    }

    @Test fun cancellingWhileThinkingClosesTheSocketBeforeAnyAnswer() = runBlocking {
        val thinking = CompletableDeferred<Unit>()
        val connection = CompletableDeferred<Connection>()
        val events = mutableListOf<String>()
        val fragment = """data: {"choices":[{"delta":{"reasoning_content":"private"}}]}""" + "\n\n"
        val client = DeepSeekClient { url ->
            lateinit var call: Connection
            call = Connection(url, 200) {
                connection.complete(call)
                object : FilterInputStream(fragment.byteInputStream()) {
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        val n = super.read(b, off, len)
                        if (n == -1) check(call.closed.await(3, TimeUnit.SECONDS))
                        return n
                    }
                }
            }
            call
        }
        val request = launch {
            client.chat(key, ModelInfo("deepseek-v4-pro"), prompt, Effort.High,
                { thinking.complete(Unit) }, {}, events::add)
        }
        withTimeout(3000) { thinking.await() }
        request.cancelAndJoin()
        assertTrue(connection.await().closed.await(2, TimeUnit.SECONDS))
        assertTrue(request.isCancelled)
        assertTrue(events.isEmpty())
    }

    @Test fun searchByteLimitIncludesCommentsAndDoesNotRetry() = runBlocking {
        var calls = 0
        val client = DeepSeekClient { url ->
            calls++
            Connection(url, 200) { (":" + "a".repeat(999) + "\n").repeat(8000).byteInputStream() }
        }
        val error = runCatching {
            client.search(key, ModelInfo("deepseek-flash"), prompt, Effort.Quick, {}, {}, {}, {})
        }.exceptionOrNull() as AiFailure
        assertEquals(AiIssue.Length, error.issue)
        assertEquals(1, calls)
    }

    @Test fun cancellingSearchClosesTheOnlyConnectionAndNeverExposesAToolCall() = runBlocking {
        val searching = CompletableDeferred<Unit>()
        val connection = CompletableDeferred<Connection>()
        val event = """{"type":"call_started","step":0,"call":{"id":"s0","type":"deepseek_web_search","index":0}}"""
        val data = """data: {"choices":[{"delta":{},"server_tool_event":$event}]}""" + "\n\n"
        var calls = 0
        val client = DeepSeekClient { url ->
            calls++
            lateinit var call: Connection
            call = Connection(url, 200) {
                connection.complete(call)
                object : FilterInputStream(data.byteInputStream()) {
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        val n = super.read(b, off, len)
                        if (n == -1) check(call.closed.await(3, TimeUnit.SECONDS))
                        return n
                    }
                }
            }
            call
        }
        val request = launch {
            client.search(key, ModelInfo("deepseek-flash"), prompt, Effort.Quick,
                { fail() }, {}, { if (it) searching.complete(Unit) }, { fail() })
        }
        withTimeout(3000) { searching.await() }
        request.cancelAndJoin()
        assertTrue(connection.await().closed.await(2, TimeUnit.SECONDS))
        assertTrue(request.isCancelled)
        assertEquals(1, calls)
    }
}
