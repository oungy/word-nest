package io.github.oungy.wordnest.data.remote.deepseek

import io.github.oungy.wordnest.domain.chat.Effort
import io.github.oungy.wordnest.domain.chat.ModelInfo
import io.github.oungy.wordnest.domain.chat.Prompt
import io.github.oungy.wordnest.domain.chat.TokenUsage
import io.github.oungy.wordnest.domain.chat.WebEvidence
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine

internal enum class AiIssue {
    NoKey, Auth, Balance, RateLimit, Timeout, Network, Busy, Request, Invalid, Interrupted, Storage, Sensitive,
    Length, Filtered, Forbidden, Cancelled, ServiceChanged, ThreadChanged,
}
internal class AiFailure(val issue: AiIssue) : Exception()

internal fun httpIssue(code: Int): AiIssue = when (code) {
    401 -> AiIssue.Auth
    402 -> AiIssue.Balance
    403 -> AiIssue.Forbidden
    429 -> AiIssue.RateLimit
    408, 504 -> AiIssue.Timeout
    in 500..599 -> AiIssue.Busy
    else -> AiIssue.Request
}

internal interface TutorService {
    suspend fun models(key: String): List<String>
    suspend fun catalog(key: String): List<ModelInfo> = models(key).map { ModelInfo(it) }

    suspend fun complete(
        key: String, model: String, prompt: Prompt, reading: Boolean = false, onPart: (String) -> Unit = {},
    ): String

    suspend fun complete(key: String, model: ModelInfo, prompt: Prompt, reading: Boolean = false): String =
        complete(key, model.id, prompt, reading)

    suspend fun chat(
        key: String, model: ModelInfo, prompt: Prompt, effort: Effort,
        onThinking: () -> Unit, onUsage: (TokenUsage) -> Unit, onPart: (String) -> Unit,
    ): String {
        if (effort != Effort.Quick || effort !in model.supported) throw AiFailure(AiIssue.Request)
        return complete(key, model.id, prompt, onPart = onPart)
    }

    suspend fun search(
        key: String, model: ModelInfo, prompt: Prompt, effort: Effort,
        onThinking: () -> Unit, onUsage: (TokenUsage) -> Unit, onSearching: (Boolean) -> Unit,
        onPart: (String) -> Unit,
    ): Pair<String, WebEvidence> = throw AiFailure(AiIssue.Request)
}

internal class DeepSeekClient(
    private val open: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection },
) : TutorService {
    override suspend fun models(key: String) = catalog(key).map { it.id }

    override suspend fun catalog(key: String) = request("models", key, null) { stream ->
        parseCatalog(stream.bufferedReader().readText())
    }

    override suspend fun complete(
        key: String, model: String, prompt: Prompt, reading: Boolean, onPart: (String) -> Unit,
    ) = quickCompletion(key, ModelInfo(model), prompt, reading, onPart)

    override suspend fun complete(key: String, model: ModelInfo, prompt: Prompt, reading: Boolean) =
        quickCompletion(key, model, prompt, reading) {}

    private suspend fun quickCompletion(
        key: String, model: ModelInfo, prompt: Prompt, reading: Boolean, onPart: (String) -> Unit,
    ) = request("chat/completions", key, requestBody(model, prompt, reading)) {
        consumeStream(it.bufferedReader(), emit = onPart)
    }

    override suspend fun chat(
        key: String, model: ModelInfo, prompt: Prompt, effort: Effort,
        onThinking: () -> Unit, onUsage: (TokenUsage) -> Unit, onPart: (String) -> Unit,
    ): String {
        val owner = currentCoroutineContext()
        return request("chat/completions", key, requestBody(model, prompt, effort), effort) {
            // A cancelled stream may have already buffered a few more deltas.
            consumeStream(it.bufferedReader(),
                onThinking = { owner.ensureActive(); onThinking() },
                onUsage = { usage -> owner.ensureActive(); onUsage(usage) },
                emit = { part -> owner.ensureActive(); onPart(part) },
            )
        }
    }

    override suspend fun search(
        key: String, model: ModelInfo, prompt: Prompt, effort: Effort,
        onThinking: () -> Unit, onUsage: (TokenUsage) -> Unit, onSearching: (Boolean) -> Unit,
        onPart: (String) -> Unit,
    ): Pair<String, WebEvidence> {
        val owner = currentCoroutineContext()
        return request("chat/completions", key, searchBody(model, prompt, effort), effort, maxBytes = 8_000_000) {
            consumeWebStream(it.bufferedReader(), key,
                onThinking = { owner.ensureActive(); onThinking() },
                onUsage = { usage -> owner.ensureActive(); onUsage(usage) },
                onSearching = { active -> if (owner.isActive) onSearching(active) },
                emit = { part -> owner.ensureActive(); onPart(part) },
            )
        }
    }

    private suspend fun <T> request(
        path: String, key: String, payload: String?, effort: Effort = Effort.Quick,
        maxBytes: Int = 4_000_000, read: (InputStream) -> T,
    ): T = suspendCancellableCoroutine { continuation ->
        val worker = Dispatchers.IO.asExecutor()
        val live = AtomicReference<HttpsURLConnection?>()
        continuation.invokeOnCancellation {
            // disconnect() can block on a socket. Never perform it on the UI thread.
            live.getAndSet(null)?.let { connection -> worker.execute { connection.disconnect() } }
        }
        worker.execute {
            if (!continuation.isActive) return@execute
            var streaming = false
            try {
                if (key.length !in 8..512 || key.any { it.code !in 33..126 }) throw AiFailure(AiIssue.Auth)
                val conn = open(URL("https://api.deepseek.com/$path"))
                live.set(conn)
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.connectTimeout = 12_000
                // Socket idle limit is half the total deadline. Heartbeats cannot extend the latter.
                conn.readTimeout = (effort.timeoutSeconds * 1000 / 2).toInt()
                conn.setRequestProperty("Authorization", "Bearer $key")
                conn.setRequestProperty("Accept", if (payload == null) "application/json" else "text/event-stream")
                if (!continuation.isActive) return@execute
                if (payload != null) {
                    val body = payload.toByteArray()
                    conn.requestMethod = "POST"
                    conn.doOutput = true
                    conn.setFixedLengthStreamingMode(body.size)
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    conn.outputStream.use { it.write(body) }
                }
                val status = conn.responseCode
                if (status !in 200..299) {
                    conn.errorStream?.close()
                    throw AiFailure(httpIssue(status))
                }
                val value = conn.inputStream.use { stream ->
                    streaming = payload != null
                    val limited = object : java.io.FilterInputStream(stream) {
                        var size = 0
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            if (!continuation.isActive) throw AiFailure(AiIssue.Interrupted)
                            val n = super.read(b, off, len)
                            if (n > 0) size += n
                            if (size > maxBytes) throw AiFailure(if (streaming) AiIssue.Length else AiIssue.Invalid)
                            return n
                        }
                    }
                    read(limited)
                }
                if (continuation.isActive) continuation.resume(value)
            } catch (failure: Exception) {
                val error = when (failure) {
                    is AiFailure -> failure
                    is SocketTimeoutException -> AiFailure(AiIssue.Timeout)
                    is IOException -> AiFailure(if (streaming) AiIssue.Interrupted else AiIssue.Network)
                    else -> AiFailure(AiIssue.Invalid)
                }
                if (continuation.isActive) continuation.resumeWithException(error)
            } finally {
                live.getAndSet(null)?.disconnect()
            }
        }
    }
}
