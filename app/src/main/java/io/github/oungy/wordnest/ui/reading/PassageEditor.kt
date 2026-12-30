package io.github.oungy.wordnest.ui.reading

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.oungy.wordnest.R
import io.github.oungy.wordnest.ui.chat.AiNotice
import io.github.oungy.wordnest.ui.chat.Operation
import io.github.oungy.wordnest.ui.chat.TutorController
import io.github.oungy.wordnest.ui.components.*
import io.github.oungy.wordnest.ui.theme.ControlShape
import io.github.oungy.wordnest.ui.theme.LocalGlass

// Never put an unbounded paste in saved state. A rejected edit belongs only to
// this field, and must not be acknowledged by editing a different field.
internal class PassageField(initial: String, val limit: Int, rejected: Int = 0) {
    var text by mutableStateOf(initial)
        private set
    var rejectedLength by mutableIntStateOf(rejected)
        private set
    val blocked get() = rejectedLength > 0

    fun edit(value: String) {
        if (value.length > limit) {
            rejectedLength = value.length
        } else if (text != value) {
            text = value
            keepCurrent()
        }
    }

    fun keepCurrent() { rejectedLength = 0 }
}

@Composable
private fun rememberField(initial: String, limit: Int) = rememberSaveable(initial, limit,
    saver = listSaver<PassageField, Any>(
        save = { listOf(it.text, it.rejectedLength) },
        restore = { PassageField(it[0] as String, limit, it[1] as Int) },
    ),
) { PassageField(initial, limit) }

@Composable
private fun RejectedEdit(input: PassageField, keep: Int?) {
    if (!input.blocked) return
    Notice(stringResource(R.string.passage_rejected, input.rejectedLength, input.limit), error = true)
    if (keep != null) StudyButton(stringResource(keep), input::keepCurrent, Modifier.fillMaxWidth(), primary = false)
}

@Composable
internal fun PassageEditor(modifier: Modifier, tutor: TutorController, initial: String = "", close: () -> Unit) {
    val state by tutor.state.collectAsStateWithLifecycle()
    val suggestion = remember(initial) {
        initial.lineSequence().firstOrNull().orEmpty().take(50).dropLastWhile { it.isHighSurrogate() }.trim()
    }
    val title = rememberField(suggestion, 160)
    val body = rememberField(initial, 6000)
    val translation = rememberField("", 6000)
    var confirm by rememberSaveable { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    fun english() = body.text.any { it in 'A'..'Z' || it in 'a'..'z' }
    fun canSave() = !title.blocked && !body.blocked && !translation.blocked && title.text.isNotBlank() && english()
    val field = remember { FocusRequester() }
    RestoreSheetFocus(confirm, field)
    fun back() {
        if (state.operation == Operation.Local) return
        keyboard?.hide()
        val pristine = title.text == suggestion && body.text == initial && translation.text.isBlank()
        if (pristine || listOf(title, body, translation).all { it.text.isBlank() }) close() else confirm = true
    }
    BackHandler(enabled = !confirm, onBack = ::back)
    Column(modifier.verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PageTitle(stringResource(R.string.reading_paste), back = ::back, backEnabled = state.operation != Operation.Local)
        Caption(stringResource(R.string.reading_paste_hint))
        OutlinedTextField(title.text, title::edit, Modifier.fillMaxWidth().focusRequester(field),
            shape = ControlShape, singleLine = true, isError = title.blocked,
            label = { FieldLabel(stringResource(R.string.reading_title_input)) })
        RejectedEdit(title, R.string.passage_keep_title.takeIf { title.text.isNotBlank() })
        OutlinedTextField(body.text, body::edit, Modifier.fillMaxWidth(),
            label = { FieldLabel(stringResource(R.string.reading_body_input)) },
            shape = ControlShape, minLines = 5, maxLines = 12, isError = body.blocked,
            supportingText = { Text(stringResource(R.string.reading_text_size, body.text.length)) })
        RejectedEdit(body, R.string.passage_keep_body.takeIf { english() })
        if (!body.blocked && body.text.isNotBlank() && !english()) Notice(stringResource(R.string.reading_paste_letter), true)
        OutlinedTextField(translation.text, translation::edit, Modifier.fillMaxWidth(),
            label = { FieldLabel(stringResource(R.string.reading_zh_input)) },
            shape = ControlShape, minLines = 2, maxLines = 6, isError = translation.blocked)
        RejectedEdit(translation, if (translation.text.isBlank()) R.string.passage_no_translation
            else R.string.passage_keep_translation)
        AiNotice(state.error.takeIf { state.errorSource == Operation.Local })
        StudyButton(stringResource(R.string.reading_save_local), {
            if (canSave()) {
                keyboard?.hide()
                tutor.savePassage(title.text, body.text, translation.text)
            }
        }, Modifier.fillMaxWidth(), icon = Glyph.Read, enabled = canSave() && !state.busy)
    }
    if (confirm) WordNestSheet(stringResource(R.string.reading_discard), LocalGlass.current, { confirm = false }) {
        StudyButton(stringResource(R.string.reading_discard_no), { confirm = false }, Modifier.fillMaxWidth())
        StudyButton(stringResource(R.string.reading_discard_yes), { confirm = false; close() },
            Modifier.fillMaxWidth(), destructive = true)
    }
}
