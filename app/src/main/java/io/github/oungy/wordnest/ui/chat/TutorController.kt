package io.github.oungy.wordnest.ui.chat

import androidx.room.withTransaction
import io.github.oungy.wordnest.data.local.study.*
import io.github.oungy.wordnest.data.remote.deepseek.*
import io.github.oungy.wordnest.data.security.ApiKeyStore
import io.github.oungy.wordnest.data.security.ServiceConfig
import io.github.oungy.wordnest.data.wordpacks.OfflineDictionary
import io.github.oungy.wordnest.domain.chat.*
import io.github.oungy.wordnest.domain.reading.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal enum class Operation { Setup, Check, Chat, Reading, Local }

internal data class TutorState(
    val service: ServiceConfig = ServiceConfig(),
    val effort: Effort = Effort.Quick,
    val activeEffort: Effort? = null,
    val streamingId: String? = null,
    val thinking: Boolean = false,
    val operation: Operation? = null,
    val error: AiIssue? = null,
    val errorSource: Operation? = null,
    val loadingReading: Boolean = false,
    val readingError: AiIssue? = null,
    val checkReply: String = "",
    val context: ContextSelection = ContextSelection(),
    val conversation: Conversation? = null,
    val messages: List<Exchange> = emptyList(),
    val truncated: Boolean = false,
    val reading: Reading? = null,
) {
    val busy get() = operation != null
    val canRead get() = !loadingReading && operation != Operation.Reading
    val canStop get() = operation in listOf(Operation.Chat, Operation.Check, Operation.Reading, Operation.Setup)
}

internal class TutorController(
    private val scope: CoroutineScope,
    private val db: StudyDatabase,
    private val store: ApiKeyStore,
    private val dictionary: OfflineDictionary,
    private val client: TutorService = DeepSeekClient(),
) {
    private val journal = db.journal()
    private val data = MutableStateFlow(TutorState())
    val state = data.asStateFlow()
    private val live = MutableStateFlow("")
    val draft = live.asStateFlow()
    private var pending: Job? = null
    private var opening: Job? = null

    // Do not write an unsubmitted question to the Activity state bundle or disk.
    private val input = MutableStateFlow("")
    val question = input.asStateFlow()

    fun setQuestion(text: String) {
        if (text.length <= 2000) input.value = text
    }

    init {
        launch(Operation.Local) {
            val saved = withContext(Dispatchers.IO) { store.config() }
            data.update { it.copy(service = saved) }
        }
    }

    fun selectEffort(effort: Effort) {
        data.update {
            if (!it.busy && it.service.ready && effort in it.service.supported) it.copy(effort = effort) else it
        }
    }

    fun cancel() {
        if (data.value.canStop) pending?.cancel()
    }

    fun clearError() = data.update { it.copy(error = null, errorSource = null) }

    fun clearServiceError() = data.update {
        if (it.errorSource == Operation.Chat || it.errorSource == Operation.Reading) it
        else it.copy(error = null, errorSource = null)
    }

    private fun launch(operation: Operation, action: suspend () -> Unit) {
        if (data.value.busy) return
        data.update {
            it.copy(operation = operation, error = null, errorSource = null,
                // Consume the choice before even the first suspension. Stop is already available.
                effort = if (operation == Operation.Chat) Effort.Quick else it.effort,
                activeEffort = it.effort.takeIf { operation == Operation.Chat })
        }
        pending = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                action()
            } catch (cancelled: CancellationException) {
                data.update { it.copy(error = AiIssue.Cancelled, errorSource = operation) }
                throw cancelled
            } catch (e: AiFailure) {
                data.update { it.copy(error = e.issue, errorSource = operation) }
            } catch (_: Exception) {
                data.update { it.copy(error = AiIssue.Storage, errorSource = operation) }
            } finally {
                synchronized(live) {
                    live.value = ""
                    data.update { it.copy(operation = null, activeEffort = null, streamingId = null, thinking = false) }
                }
            }
        }
    }

    // A share action can open a second Activity with a separate ViewModel.
    fun refreshService() {
        val before = data.value
        if (before.busy) return
        scope.launch {
            val saved = withContext(Dispatchers.IO) { store.config() }
            data.update {
                if (it.busy || it.service != before.service || saved == it.service) it
                else it.copy(service = saved, effort = Effort.Quick, checkReply = "")
            }
        }
    }

    private suspend fun secret(): String {
        val expected = data.value.service
        if (!expected.ready) throw AiFailure(AiIssue.NoKey)
        return withContext(Dispatchers.IO) {
            fun verify() {
                val actual = store.config()
                if (expected != actual) {
                    data.update { it.copy(service = actual, effort = Effort.Quick, checkReply = "") }
                    throw AiFailure(AiIssue.ServiceChanged)
                }
            }
            verify()
            store.secret().also { verify() }
        }
    }

    fun configure(input: String) = launch(Operation.Setup) {
        data.update { it.copy(checkReply = "") }
        val key = input.trim().ifBlank {
            if (!data.value.service.hasKey) throw AiFailure(AiIssue.NoKey)
            withContext(Dispatchers.IO) { store.secret() }
        }
        val choices = client.catalog(key)
        currentCoroutineContext().ensureActive()
        // Once validation finishes, a local commit must not be stopped halfway.
        data.update { it.copy(operation = Operation.Local) }
        val config = withContext(Dispatchers.IO) { store.replaceCatalog(key, choices) }
        data.update { it.copy(service = config, effort = Effort.Quick) }
    }

    fun choose(model: String) = launch(Operation.Local) {
        val config = withContext(Dispatchers.IO) { store.choose(model); store.config() }
        data.update { it.copy(service = config, checkReply = "", effort = Effort.Quick) }
    }

    fun forget() = launch(Operation.Local) {
        withContext(Dispatchers.IO) { store.clear() }
        data.update { it.copy(service = ServiceConfig(), checkReply = "", effort = Effort.Quick) }
    }

    fun checkService() = launch(Operation.Check) {
        data.update { it.copy(checkReply = "") }
        val prompt = Prompt(listOf(Message("user", "Write just one short English sentence using the noun nest.")))
        val reply = client.complete(secret(), checkNotNull(data.value.service.selected), prompt)
        data.update { it.copy(checkReply = reply.take(350)) }
    }

    fun newConversation(context: ContextSelection = ContextSelection(), keepDraft: Boolean = false) {
        if (data.value.busy) return
        if (!keepDraft) input.value = ""
        data.update { it.copy(error = null, context = context, conversation = null, messages = emptyList(), truncated = false,
            effort = if (keepDraft) it.effort else Effort.Quick) }
    }

    fun openThread(id: String) = launch(Operation.Local) {
        val thread = checkNotNull(journal.conversation(id))
        val messages = journal.messages(id)
        input.value = ""
        data.update { it.copy(conversation = thread, messages = messages, truncated = false, effort = Effort.Quick,
            context = ContextSelection(thread.contextLabel, thread.contextText)) }
    }

    fun deleteThread(id: String) = launch(Operation.Local) {
        journal.deleteConversation(id)
        if (data.value.conversation?.id == id) {
            input.value = ""
            data.update { it.copy(conversation = null, messages = emptyList(), context = ContextSelection(), truncated = false,
                effort = Effort.Quick) }
        }
    }

    fun send(input: String, chinese: Boolean, detailed: Boolean = false, retry: Boolean = false) = launch(Operation.Chat) {
        val current = data.value
        val model = current.service.selected ?: throw AiFailure(AiIssue.NoKey)
        val effort = checkNotNull(current.activeEffort)
        if (effort !in model.supported) throw AiFailure(AiIssue.Request)
        val question = input.trim()
        if (question.isBlank() || question.length > 2000) throw AiFailure(AiIssue.Request)
        val key = secret()
        if (question.contains(key) || looksLikeKey(question) || current.context.content.contains(key) ||
            looksLikeKey(current.context.content)) throw AiFailure(AiIssue.Sensitive)
        val prompt = chatPrompt(current.context, current.messages, question, chinese, detailed)
        val time = System.currentTimeMillis()
        val thread = current.conversation?.copy(updated = time) ?: Conversation(
            UUID.randomUUID().toString(), question.lineSequence().first().take(64),
            current.context.label, current.context.content, time,
        )
        val row = Exchange(UUID.randomUUID().toString(), thread.id, question, "", model.id, false, effort.name)
        db.withTransaction {
            // An old retry button must not resurrect a conversation deleted in another window.
            if (current.conversation != null &&
                (journal.conversation(thread.id) != current.conversation ||
                    journal.messages(thread.id) != current.messages)) {
                data.update { it.copy(conversation = null, messages = emptyList(),
                    context = ContextSelection(), truncated = false) }
                throw AiFailure(AiIssue.ThreadChanged)
            }
            journal.saveConversation(thread)
            journal.saveExchange(row)
        }
        if (!retry) this@TutorController.input.compareAndSet(input, "")
        data.update { it.copy(messages = current.messages + row, conversation = thread, truncated = prompt.truncated,
            streamingId = row.id) }
        val partial = StringBuffer()
        val usage = AtomicReference<TokenUsage?>()
        fun recorded(answer: String, complete: Boolean): Exchange {
            val counts = usage.get()
            return row.copy(answer = answer, complete = complete, completionTokens = counts?.completion,
                reasoningTokens = counts?.reasoning, safetyTokens = counts?.safety)
        }
        var lastUpdate = 0L
        try {
            // A heartbeat keeps the socket alive without necessarily producing a reply.
            val response = withTimeoutOrNull(effort.timeoutSeconds * 1000) {
                val request = currentCoroutineContext()
                client.chat(key, model, prompt, effort, onThinking = {
                    request.ensureActive()
                    data.update { if (it.streamingId == row.id && partial.isEmpty()) it.copy(thinking = true) else it }
                }, onUsage = { usage.set(it) }) { part ->
                    request.ensureActive()
                    partial.append(part)
                    val now = System.nanoTime()
                    if (lastUpdate == 0L || now - lastUpdate >= 50_000_000L) {
                        // The socket worker may be completing as the UI cancels this request.
                        synchronized(live) {
                            if (request.isActive && data.value.streamingId == row.id) {
                                live.value = partial.toString()
                                lastUpdate = now
                            }
                        }
                    }
                }
            } ?: throw AiFailure(AiIssue.Timeout)
            currentCoroutineContext().ensureActive()
            val answer = recorded(response, true)
            journal.saveExchange(answer)
            data.update { it.copy(messages = current.messages + answer) }
        } catch (failure: Exception) {
            // Keep all received answer text, including the final throttled fragment.
            // Raw reasoning is never passed to this controller.
            val interrupted = recorded(partial.toString(), false)
            withContext(NonCancellable) {
                journal.saveExchange(interrupted)
                data.update { it.copy(messages = current.messages + interrupted) }
            }
            throw failure
        }
    }

    fun savePassage(title: String, body: String, translation: String) = launch(Operation.Local) {
        val reading = personalReading(title, body, translation)
        journal.addArticle(reading.article)
        data.update { it.copy(reading = reading, readingError = null) }
    }

    fun generate(words: List<StudyWord>, topic: String, level: String) = launch(Operation.Reading) {
        val key = secret()
        val model = checkNotNull(data.value.service.selected)
        val prompt = readingPrompt(words, topic, level)
        if (prompt.messages.any { it.text.contains(key) || looksLikeKey(it.text) }) throw AiFailure(AiIssue.Sensitive)
        val raw = client.complete(key, model, prompt, reading = true)
        val reading = withContext(Dispatchers.Default) { decodeReading(raw, words, topic, level, model.id) }
        db.withTransaction {
            journal.addArticle(reading.article)
            journal.addTargets(words.mapIndexed { i, word ->
                ArticleWord(reading.article.id, word.id, i, word !in reading.missing)
            })
        }
        data.update { it.copy(reading = reading) }
    }

    // A slow chat or service check must not block a local article.
    fun read(id: String) {
        if (!data.value.canRead) return
        data.update { it.copy(loadingReading = true, readingError = null) }
        opening = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val local = localReadings.firstOrNull { it.article.id == id }
                val reading = if (local != null) {
                    Reading(local.article, dictionary.readingTargets(local.ids))
                } else db.withTransaction {
                    Reading(checkNotNull(journal.article(id)), journal.articleWords(id))
                }
                currentCoroutineContext().ensureActive()
                data.update { it.copy(reading = reading) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                data.update { it.copy(readingError = AiIssue.Storage) }
            } finally {
                data.update { it.copy(loadingReading = false) }
            }
        }
    }

    fun closeReading() {
        opening?.cancel()
        data.update { it.copy(reading = null, readingError = null) }
    }

    fun resetStudyContext() {
        closeReading()
        if (data.value.conversation == null) newConversation()
    }

    fun deleteArticle(id: String) = launch(Operation.Local) {
        journal.deleteArticle(id)
        if (data.value.reading?.article?.id == id) closeReading()
    }
}
