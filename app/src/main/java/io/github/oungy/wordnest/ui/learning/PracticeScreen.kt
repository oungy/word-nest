package io.github.oungy.wordnest.ui.learning

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.github.oungy.wordnest.R
import io.github.oungy.wordnest.data.local.study.StudyWord
import io.github.oungy.wordnest.ui.components.*
import io.github.oungy.wordnest.ui.library.definitionForLocale
import io.github.oungy.wordnest.ui.theme.ControlShape
import java.time.LocalDate

@Composable
internal fun PracticeScreen(modifier: Modifier, study: StudyViewModel, fromDay: Long?, close: () -> Unit) {
    val day = rememberSaveable { fromDay ?: LocalDate.now().toEpochDay() }
    var list by remember { mutableStateOf<List<StudyWord>?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(day) {
        try { list = study.database.studyDao().practiceWords(day) }
        catch (_: android.database.SQLException) { failed = true }
    }
    var index by rememberSaveable { mutableIntStateOf(0) }
    var score by rememberSaveable { mutableIntStateOf(0) }
    var guess by rememberSaveable(index) { mutableStateOf("") }
    var checked by rememberSaveable(index) { mutableStateOf(false) }
    val words = list
    if (words != null && index in words.indices) {
        val keyboard = LocalSoftwareKeyboardController.current
        val focus = LocalFocusManager.current
        val current = index
        val word = words[current]
        // The IME and button may fire before the new frame arrives. A stale
        // command must neither score twice nor advance the following question.
        fun checkAnswer() {
            if (index != current || checked || guess.isBlank()) return
            checked = true
            if (guess.trim().equals(word.spelling, ignoreCase = true)) score++
            focus.clearFocus()
            keyboard?.hide()
        }
        PracticeQuestion(
            modifier, current, words.size, day, word, guess, checked,
            edit = { if (index == current && !checked) guess = it.take(128) },
            checkAnswer = ::checkAnswer,
            next = { if (index == current && checked) index++ },
            close = { keyboard?.hide(); close() },
        )
        return
    }
    Column(modifier.verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)) {
        PageTitle(stringResource(R.string.practice), back = close)
        when {
            failed -> StudyStatus(StudyError.Load)
            words == null -> Caption(stringResource(R.string.study_loading))
            words.isEmpty() -> Caption(stringResource(R.string.practice_none))
            index >= words.size -> {
                Tile {
                    Text(stringResource(R.string.practice_finished), style = MaterialTheme.typography.headlineSmall)
                    Caption(stringResource(R.string.practice_score, score, words.size))
                    StudyButton(stringResource(R.string.try_another), { index = 0; score = 0 }, Modifier.fillMaxWidth())
                    StudyButton(stringResource(R.string.back_to_today), close, Modifier.fillMaxWidth(), primary = false)
                }
            }
        }
    }
}

@Composable
private fun PracticeQuestion(
    modifier: Modifier, index: Int, count: Int, day: Long, word: StudyWord, guess: String,
    checked: Boolean, edit: (String) -> Unit, checkAnswer: () -> Unit, next: () -> Unit, close: () -> Unit,
) {
    val keyboardMode = LocalInputModeManager.current
    val field = remember { FocusRequester() }
    val action = remember { FocusRequester() }
    LaunchedEffect(index, checked) {
        if (keyboardMode.inputMode == InputMode.Keyboard) {
            if (checked) action.requestFocus() else field.requestFocus()
        }
    }
    BoxWithConstraints(modifier.fillMaxHeight()) {
        val compact = maxHeight < 390.dp
        val wide = maxWidth >= 460.dp
        val side = if (maxWidth < 360.dp) 12.dp else 20.dp
        val gap = if (compact) 4.dp else 12.dp
        val counter = "${index + 1} / $count"
        @Composable
        fun Submit(modifier: Modifier) {
            val label = when {
                !checked -> R.string.practice_check
                index + 1 == count -> R.string.practice_done
                else -> R.string.practice_next
            }
            StudyButton(stringResource(label), if (checked) next else checkAnswer,
                modifier.focusRequester(action), enabled = checked || guess.isNotBlank(), compact = wide)
        }
        Column(Modifier.fillMaxSize().padding(horizontal = side, vertical = gap)) {
            if (!compact) {
                PageTitle(stringResource(R.string.practice), back = close) { Caption(counter) }
                Spacer(Modifier.height(gap))
                StudyProgress(index + if (checked) 1 else 0, count)
            }
            key(index, checked) {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(vertical = gap), verticalArrangement = Arrangement.spacedBy(gap)) {
                    if (checked) {
                        val correct = guess.trim().equals(word.spelling, ignoreCase = true)
                        Column(Modifier.appear().semantics { liveRegion = LiveRegionMode.Polite }) {
                            Notice(if (correct) stringResource(R.string.practice_right)
                                else stringResource(R.string.practice_wrong, word.spelling), !correct)
                        }
                    }
                    Tile(inset = if (compact) 10.dp else 18.dp) {
                        if (compact) Caption(counter)
                        Text(word.definitionForLocale(), style = MaterialTheme.typography.headlineSmall)
                        if (word.partOfSpeech.isNotBlank()) PartOfSpeech(word.partOfSpeech)
                        if (checked && word.example.isNotBlank()) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Text(highlightExampleWord(word.example, word.spelling))
                        }
                    }
                    Caption(stringResource(if (day == LocalDate.now().toEpochDay()) R.string.practice_hint
                        else R.string.practice_recent_hint))
                }
            }
            // Keep a single field alive when the IME changes the window height.
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (compact) SymbolButton(Glyph.Back, stringResource(R.string.go_back), close)
                OutlinedTextField(
                    value = guess, onValueChange = edit,
                    modifier = Modifier.weight(1f).focusRequester(field), readOnly = checked, singleLine = true,
                    label = { FieldLabel(stringResource(R.string.practice_input)) }, shape = ControlShape,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { checkAnswer() }),
                )
                if (wide) Submit(Modifier.weight(.65f))
            }
            if (!wide) {
                Spacer(Modifier.height(gap))
                Submit(Modifier.fillMaxWidth())
            }
        }
    }
}
