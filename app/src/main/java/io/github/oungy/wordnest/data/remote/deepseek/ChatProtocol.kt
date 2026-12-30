package io.github.oungy.wordnest.data.remote.deepseek

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import io.github.oungy.wordnest.domain.chat.Effort
import io.github.oungy.wordnest.domain.chat.ModelInfo
import io.github.oungy.wordnest.domain.chat.Prompt
import io.github.oungy.wordnest.domain.chat.TokenUsage
import java.io.BufferedReader
import java.io.StringReader

internal fun strictObject(value: String): JsonObject {
    try {
        JsonReader(StringReader(value)).use { reader ->
            reader.strictness = Strictness.STRICT
            val obj = JsonParser.parseReader(reader).asJsonObject
            require(reader.peek() == JsonToken.END_DOCUMENT)
            return obj
        }
    } catch (_: Exception) {
        throw AiFailure(AiIssue.Invalid)
    }
}

internal fun JsonObject.text(key: String): String? = get(key)?.takeIf {
    it.isJsonPrimitive && it.asJsonPrimitive.isString
}?.asString

// Metadata can restrict a known model, but may never enable a new model or
// raise the app's budget. Older lists contain just IDs.
private val modelId = Regex("[a-zA-Z0-9._-]{1,100}")

private fun JsonObject.count(key: String): Int? = get(key)?.takeIf {
    it.isJsonPrimitive && it.asJsonPrimitive.isNumber
}?.asString?.toIntOrNull()?.takeIf { it >= 0 }

internal fun parseCatalog(raw: String): List<ModelInfo> {
    val data = strictObject(raw)["data"]?.takeIf { it.isJsonArray }?.asJsonArray
        ?: throw AiFailure(AiIssue.Invalid)
    val models = linkedMapOf<String, ModelInfo>()
    for (element in data) {
        if (!element.isJsonObject) continue
        val item = element.asJsonObject
        val id = item.text("id")?.takeIf(modelId::matches) ?: continue
        val max = if (item.has("max_output_tokens")) {
            item.count("max_output_tokens")?.takeIf { it > 0 } ?: continue
        } else null
        val available = Effort.available(id)
        val supported = if (!item.has("effort")) available else {
            val levels = item["effort"].takeIf { it.isJsonObject }?.asJsonObject
                ?.get("supported_levels")?.takeIf { it.isJsonArray }?.asJsonArray
                ?.mapNotNull { it.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString }
                .orEmpty()
            available.filterTo(mutableSetOf()) { it == Effort.Quick || it.wire in levels }
        }
        val prior = models[id]
        models[id] = if (prior == null) ModelInfo(id, supported, max) else
            ModelInfo(id, prior.supported.intersect(supported), listOfNotNull(prior.maxOutputTokens, max).minOrNull())
    }
    if (models.isEmpty()) throw AiFailure(AiIssue.Invalid)
    return models.values.toList()
}

internal fun parseModels(raw: String): List<String> = parseCatalog(raw).map { it.id }

internal fun requestBody(model: String, prompt: Prompt, reading: Boolean) =
    requestBody(ModelInfo(model), prompt, reading)

internal fun requestBody(model: ModelInfo, prompt: Prompt, reading: Boolean) =
    payload(model, prompt, reading, Effort.Quick)

internal fun requestBody(model: ModelInfo, prompt: Prompt, effort: Effort) =
    payload(model, prompt, false, effort)

private fun payload(model: ModelInfo, prompt: Prompt, reading: Boolean, effort: Effort) = JsonObject().apply {
    if (effort !in model.supported || effort !in Effort.available(model.id)) throw AiFailure(AiIssue.Request)
    val ceiling = if (reading) 1800 else effort.budget
    val budget = minOf(ceiling, model.maxOutputTokens ?: ceiling)
    if (budget < 1) throw AiFailure(AiIssue.Request)
    addProperty("model", model.id)
    addProperty("stream", true)
    addProperty("max_tokens", budget)
    add("thinking", JsonObject().apply { addProperty("type", if (effort == Effort.Quick) "disabled" else "enabled") })
    effort.wire?.let { addProperty("reasoning_effort", it) }
    if (reading) add("response_format", JsonObject().apply { addProperty("type", "json_object") })
    add("messages", JsonArray().apply {
        for (message in prompt.messages) add(JsonObject().apply {
            addProperty("role", message.role)
            addProperty("content", message.text)
        })
    })
}.toString()

private fun JsonObject.usage(): TokenUsage? {
    val usage = get("usage")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
    val details = usage["completion_tokens_details"]?.takeIf { it.isJsonObject }?.asJsonObject
    val completion = usage.count("completion_tokens")
    val reasoning = details?.count("reasoning_tokens")
    val safety = details?.count("safety_tokens")
    if (completion == null && reasoning == null && safety == null) return null
    if (completion != null && (reasoning ?: 0).toLong() + (safety ?: 0) > completion) {
        return TokenUsage(completion, null, null)
    }
    return TokenUsage(completion, reasoning, safety)
}

internal fun consumeStream(reader: BufferedReader, emit: (String) -> Unit): String =
    consumeStream(reader, {}, {}, emit)

// Handles UTF-8 fragments, heartbeat comments, usage-only chunks and multi-line SSE
// data. A truncated socket must never look like a complete reply, even for valid JSON.
internal fun consumeStream(
    reader: BufferedReader,
    onThinking: () -> Unit,
    onUsage: (TokenUsage) -> Unit,
    emit: (String) -> Unit,
): String {
    var thinking = false
    val content = StringBuilder()
    val event = StringBuilder()
    var stopped = false
    while (true) {
        val line = reader.readLine()
        if (line != null && line.isNotEmpty()) {
            if (line.startsWith("data:")) {
                if (event.isNotEmpty()) event.append('\n')
                event.append(line.substring(5).trimStart())
                if (event.length > 131_072) throw AiFailure(AiIssue.Invalid)
            }
            continue
        }
        if (event.isEmpty()) {
            if (line == null) throw AiFailure(AiIssue.Interrupted)
            continue
        }
        val raw = event.toString().trim()
        event.setLength(0)
        if (raw == "[DONE]") {
            if (!stopped || (thinking && content.isBlank())) throw AiFailure(AiIssue.Interrupted)
            if (content.isBlank()) throw AiFailure(AiIssue.Invalid)
            return content.toString()
        }
        val obj = strictObject(raw)
        if (obj.has("error")) throw AiFailure(AiIssue.Request)
        // Usage can arrive with the final delta or separately with empty choices.
        obj.usage()?.let(onUsage)
        val choices = obj["choices"]?.takeIf { it.isJsonArray }?.asJsonArray ?: throw AiFailure(AiIssue.Invalid)
        if (choices.size() == 0) continue
        if (stopped || !choices[0].isJsonObject) throw AiFailure(AiIssue.Invalid)
        val choice = choices[0].asJsonObject
        val delta = choice["delta"]?.takeIf { it.isJsonObject }?.asJsonObject
        // A delta can contain both fields. Report a phase transition, never the
        // reasoning text. A late fragment must not undo the answering state.
        if (!thinking && content.isEmpty() && !delta?.text("reasoning_content").isNullOrBlank()) {
            thinking = true
            onThinking()
        }
        val finish = choice.text("finish_reason")
        if (finish == "content_filter") throw AiFailure(AiIssue.Filtered)
        val part = delta?.text("content").orEmpty()
        if (part.isNotEmpty()) {
            if (content.length + part.length > 32_000) throw AiFailure(AiIssue.Length)
            content.append(part)
            emit(part)
        }
        when (finish) {
            null -> Unit
            "stop" -> stopped = true
            "length" -> throw AiFailure(AiIssue.Length)
            "insufficient_system_resource" -> throw AiFailure(AiIssue.Busy)
            else -> throw AiFailure(AiIssue.Interrupted)
        }
    }
}
