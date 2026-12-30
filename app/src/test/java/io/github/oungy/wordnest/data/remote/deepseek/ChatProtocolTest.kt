package io.github.oungy.wordnest.data.remote.deepseek

import io.github.oungy.wordnest.domain.chat.Effort
import io.github.oungy.wordnest.domain.chat.Message
import io.github.oungy.wordnest.domain.chat.ModelInfo
import io.github.oungy.wordnest.domain.chat.Prompt
import io.github.oungy.wordnest.domain.chat.TokenUsage
import org.junit.Assert.*
import org.junit.Test

class ChatProtocolTest {
    private val flash = ModelInfo("deepseek-flash")
    private val prompt = Prompt(listOf(Message("user", "How do I use book?")))

    @Test fun legacyModelListsRemainUsableAndMetadataCanOnlyNarrowCapabilities() {
        val items = parseCatalog("""{"data":[
            {"id":"deepseek-flash","effort":{"supported_levels":["high","unknown","low"]},"max_output_tokens":1600},
            {"id":"deepseek-v4-pro"},
            {"id":"future","effort":{"supported_levels":["low","high","max"]}},
            {"id":"bad id"},
            {"id":"future"}
        ]}""")
        assertEquals(listOf("deepseek-flash", "deepseek-v4-pro", "future"), items.map { it.id })
        assertEquals(setOf(Effort.Quick, Effort.Low, Effort.High), items[0].supported)
        assertEquals(Effort.entries.toSet(), items[1].supported)
        assertEquals(setOf(Effort.Quick), items[2].supported)
        assertEquals(1600, strictObject(requestBody(items.first(), prompt, Effort.High))["max_tokens"].asInt)
        assertThrows(AiFailure::class.java) { requestBody(items.first(), prompt, Effort.Max) }
        assertThrows(AiFailure::class.java) { requestBody(items.last(), prompt, Effort.Low) }
    }

    @Test fun invalidCapabilitiesDoNotUnlockThinkingOrAnUncappedBudget() {
        for (effort in listOf("{}", """{"supported_levels":[]}""", """{"supported_levels":"high"}""")) {
            val item = parseCatalog("""{"data":[{"id":"deepseek-flash","effort":$effort}]}""").single()
            assertEquals(setOf(Effort.Quick), item.supported)
        }
        for (cap in listOf("0", "-1", "1.25", "999999999999999999999")) {
            assertThrows(AiFailure::class.java) {
                parseCatalog("""{"data":[{"id":"deepseek-flash","max_output_tokens":$cap}]}""")
            }
        }
    }

    @Test fun repeatedIdsKeepTheStricterLimitsRegardlessOfOrder() {
        val first = """{"id":"deepseek-flash","effort":{"supported_levels":["high","max"]},"max_output_tokens":500}"""
        val second = """{"id":"deepseek-flash","effort":{"supported_levels":["low","high"]},"max_output_tokens":700}"""
        for (items in listOf("$first,$second", "$second,$first")) {
            val model = parseCatalog("""{"data":[$items]}""").single()
            assertEquals(setOf(Effort.Quick, Effort.High), model.supported)
            assertEquals(500, strictObject(requestBody(model, prompt, Effort.Quick))["max_tokens"].asInt)
        }
    }

    @Test fun readingAndConnectionTestStayQuickWithSeparateOutputContracts() {
        for (reading in listOf(true, false)) {
            val body = strictObject(requestBody(flash.id, prompt, reading))
            assertEquals("disabled", body["thinking"].asJsonObject.text("type"))
            assertFalse(body.has("reasoning_effort"))
            assertFalse(body.has("tools"))
            assertEquals(if (reading) 1800 else 1024, body["max_tokens"].asInt)
            assertEquals(reading, body.has("response_format"))
        }
    }

    private fun event(delta: String = "{}", finish: String? = null, usage: String = "null"): String {
        val reason = finish?.let { "\"" + it + "\"" } ?: "null"
        return """data: {"choices":[{"delta":$delta,"finish_reason":$reason}],"usage":$usage}""" + "\n\n"
    }
    private val done = "data: [DONE]\n\n"
    private val thinking = event("""{"reasoning_content":"private fragment"}""")
    private val visible = event("""{"content":"answer"}""")

    @Test fun streamsOnlyFinalTextAndEmitsThinkingOnceEvenWithMixedDeltas() {
        val actions = mutableListOf<String>()
        val uses = mutableListOf<TokenUsage>()
        val usage = """{"completion_tokens":42,"completion_tokens_details":{"reasoning_tokens":31,"safety_tokens":2}}"""
        val stream = ": keep-alive\n\n" + event("""{"content":"","role":"assistant"}""") +
            thinking + thinking + event("""{"reasoning_content":"private","content":"visible"}""") +
            thinking + event("""{"content":"📖"}""", "stop", usage) + done
        val answer = consumeStream(stream.reader().buffered(), { actions.add("thinking") }, uses::add, actions::add)
        assertEquals("visible📖", answer)
        assertEquals(listOf("thinking", "visible", "📖"), actions)
        assertEquals(listOf(TokenUsage(42, 31, 2)), uses)
    }

    @Test fun usageMayFollowStopAndOptionalDetailsMayBeMissing() {
        val uses = mutableListOf<TokenUsage>()
        val stream = visible + event(finish = "stop") +
            """data: {"choices":[],"usage":{"completion_tokens":7}}""" + "\n\n" + done
        assertEquals("answer", consumeStream(stream.reader().buffered(), { fail() }, uses::add) {})
        assertEquals(listOf(TokenUsage(7, null, null)), uses)
    }

    @Test fun malformedUsageNeverInvalidatesTextOrInventsANegativeTokenCount() {
        val uses = mutableListOf<TokenUsage>()
        val usage = """{"completion_tokens":7,"completion_tokens_details":{"reasoning_tokens":7,"safety_tokens":1}}"""
        val stream = visible + event(finish = "stop", usage = usage) + done
        assertEquals("answer", consumeStream(stream.reader().buffered(), { fail() }, uses::add) {})
        assertEquals(listOf(TokenUsage(7, null, null)), uses)
    }

    @Test fun thinkingAloneCannotBecomeASuccessfulAnswer() {
        for (stream in listOf(thinking, thinking + done, thinking + event(finish = "stop") + done)) {
            val error = assertThrows(AiFailure::class.java) {
                consumeStream(stream.reader().buffered()) { fail("Unexpected answer text") }
            }
            assertEquals(AiIssue.Interrupted, error.issue)
            assertNull(error.message)
        }
    }

    @Test fun distinguishesLengthRefusalResourceShortageAndLossOfStream() {
        for ((reason, issue) in listOf(
            "length" to AiIssue.Length, "content_filter" to AiIssue.Filtered,
            "insufficient_system_resource" to AiIssue.Busy, "aborted" to AiIssue.Interrupted,
            "tool_calls" to AiIssue.Interrupted,
        )) {
            val stream = thinking + event(finish = reason, usage = """{"completion_tokens":52}""") + done
            val uses = mutableListOf<TokenUsage>()
            val error = assertThrows(AiFailure::class.java) {
                consumeStream(stream.reader().buffered(), {}, uses::add) { fail("Unexpected answer text") }
            }
            assertEquals(issue, error.issue)
            assertEquals(listOf(TokenUsage(52, null, null)), uses)
        }
    }

    @Test fun answerLimitIsIndependentOfPrivateReasoning() {
        val answer = "词".repeat(32_000)
        val stream = event("""{"reasoning_content":"$answer"}""") + event("""{"content":"$answer"}""")
        assertEquals(answer, consumeStream((stream + event(finish = "stop") + done).reader().buffered()) {})
        val error = assertThrows(AiFailure::class.java) {
            consumeStream((stream + visible + event(finish = "stop") + done).reader().buffered()) {}
        }
        assertEquals(AiIssue.Length, error.issue)
    }
}
