package io.github.oungy.wordnest.ui.chat

import androidx.compose.ui.text.input.TextFieldValue
import io.github.oungy.wordnest.data.local.study.Conversation
import io.github.oungy.wordnest.data.local.study.Exchange
import io.github.oungy.wordnest.domain.chat.ContextSelection

internal const val QuestionLimit = 2000

// Keep drafts and selections exclusively in the ViewModel process. In particular, do
// not save an unsubmitted question in a Bundle, Room, or an exported learning backup.
internal data class QuestionDraft(
    val field: TextFieldValue = TextFieldValue(), val rejected: Boolean = false,
) {
    val text get() = field.text

    fun edit(next: TextFieldValue) = when {
        next.text.length > QuestionLimit -> copy(rejected = true)
        // Moving the cursor or finishing IME composition does not acknowledge a failed paste.
        else -> QuestionDraft(next, rejected && next.text == text)
    }

    fun parked() = copy(field = field.copy(composition = null))
}

internal data class SavedDraft(
    val id: String, val question: QuestionDraft, val context: ContextSelection,
    val unsent: Boolean, val temporary: Boolean,
)

// Only the conversation travels back from a temporary action. Never restore old
// account settings, web permission, an active request or a stream from this snapshot.
internal data class ChatPage(
    val question: QuestionDraft = QuestionDraft(),
    val context: ContextSelection = ContextSelection(),
    val conversation: Conversation? = null,
    val messages: List<Exchange> = emptyList(),
    val truncated: Boolean = false,
) {
    fun display(state: TutorState) = state.copy(
        error = null, errorSource = null, context = context, conversation = conversation,
        messages = messages, truncated = truncated, allowSearch = false,
    )
}
