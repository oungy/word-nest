package io.github.oungy.wordnest.ui.learning

import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.oungy.wordnest.R
import io.github.oungy.wordnest.data.local.study.*
import io.github.oungy.wordnest.domain.reading.targetPattern
import io.github.oungy.wordnest.ui.components.*
import io.github.oungy.wordnest.ui.library.Usage
import io.github.oungy.wordnest.ui.library.definitionForLocale
import io.github.oungy.wordnest.ui.theme.ControlShape
import io.github.oungy.wordnest.ui.theme.LocalOptions

@Composable
internal fun ExerciseScreen(
    modifier: Modifier,
    session: ExerciseSession,
    word: StudyWord?,
    dashboard: StudyDashboard,
    busy: Boolean,
    error: StudyError?,
    speech: OfflinePronunciation?,
    study: StudyViewModel,
    onBack: () -> Unit,
    onAsk: (StudyWord) -> Unit,
    onChooseBooks: () -> Unit,
    onPractice: () -> Unit,
) {
    val review = session.mode == StudyMode.Review
    val completed = if (review) dashboard.reviewedToday else dashboard.newCompleted
    val total = if (review) completed + dashboard.dueCount else dashboard.dailyLimit
    if (word == null) {
        ExerciseSummary(modifier, session, dashboard, busy, error, onBack, onChooseBooks, onPractice, study::start, study::startDrills)
        return
    }

    val tutor by study.tutor.state.collectAsStateWithLifecycle()
    val saved by remember(word.id) { study.database.libraryDao().isSaved(word.id) }
        .collectAsStateWithLifecycle(initialValue = false)
    val colors = MaterialTheme.colorScheme
    val inputMode = LocalInputModeManager.current
    val mainFocus = remember { FocusRequester() }
    val askFocus = remember { FocusRequester() }
    val scroll = rememberScrollState()
    val pending = dashboard.attempt(session.mode, word.id)
    val revealed = pending?.revealed == true
    val hinted = pending?.hinted == true
    val note = when {
        hinted -> R.string.recall_assisted
        revealed && word.id == session.resumedRevealedId -> R.string.recall_resumed
        revealed && dashboard.showRatingGuide -> R.string.recall_guide
        else -> null
    }
    var played by rememberSaveable { mutableStateOf(false) }
    var returningFromAsk by rememberSaveable { mutableStateOf(false) }
    var focused by remember(revealed) { mutableStateOf(false) }
    var previousReveal by remember(word.id) { mutableStateOf(revealed) }
    val autoSpeak = LocalOptions.current.autoSpeak
    DisposableEffect(speech) { onDispose { speech?.stop() } }
    LaunchedEffect(autoSpeak, speech?.status) {
        if (!played && autoSpeak && speech?.status == PronunciationStatus.Ready) {
            played = true
            speech.play(word.spelling, SpeechPart.Word)
        }
    }
    LaunchedEffect(revealed, busy) {
        if (busy || focused) return@LaunchedEffect
        if (returningFromAsk && revealed && !tutor.busy) {
            askFocus.requestFocus()
        } else if (inputMode.inputMode == InputMode.Keyboard) {
            mainFocus.requestFocus()
        }
        returningFromAsk = false
        focused = true
    }
    LaunchedEffect(error) {
        if (error != null) scroll.scrollTo(0)
    }
    LaunchedEffect(revealed) {
        // A long hint can leave the definition above the viewport. A return
        // from the tutor is already revealed and keeps its saved position.
        if (revealed && !previousReveal) scroll.scrollTo(0)
        previousReveal = revealed
    }

    BoxWithConstraints(modifier) {
        val compact = maxHeight < 390.dp
        val inlineNote = compact || (tightLayout() && (!hinted || maxHeight < 520.dp))
        val side = if (maxWidth < 360.dp) 12.dp else 20.dp
        Column(Modifier.fillMaxSize().padding(horizontal = side)) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = if (compact) 2.dp else 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SymbolButton(Glyph.Back, stringResource(R.string.go_back), onBack)
                val title = stringResource(if (review) R.string.review_title else R.string.new_study_title)
                val count = when {
                    completed <= total -> stringResource(R.string.words_recorded, completed, total)
                    compact || tightLayout() -> "$completed  ·  +${completed - total}"
                    else -> stringResource(R.string.goal_extra, completed, completed - total)
                }
                if (compact) {
                    Text("$title   ·   $count", Modifier.weight(1f), textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.titleSmall)
                } else {
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(title, style = MaterialTheme.typography.titleMedium)
                        Text(count, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant)
                    }
                }
                SymbolButton(Glyph.Heart, stringResource(if (saved) R.string.library_unsave else R.string.library_save_word),
                    { study.saveWord(word.id, !saved) }, enabled = !busy, selected = saved)
            }
            StudyProgress(completed, total)
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(vertical = if (compact) 8.dp else 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                StudyStatus(error)
                if (inlineNote && note != null) RecallNote(note)
                WordCard(word, revealed, hinted, busy, speech) { study.markCard(word.id, hint = true) }
                if (revealed && (word.phrases.isNotBlank() || word.tip.isNotBlank() || word.reference.isNotEmpty())) {
                    Tile { Usage(word, speech) }
                }
            }
            if (!inlineNote && note != null) RecallNote(note)
            ExerciseActions(
                revealed = revealed, review = review, compact = compact, busy = busy, asking = tutor.busy,
                mainFocus = mainFocus, askFocus = askFocus,
                reveal = { study.markCard(word.id, hint = false) },
                rate = { rating ->
                    speech?.stop()
                    study.rate(word.id, rating)
                },
                ask = {
                    returningFromAsk = true
                    onAsk(word)
                },
            )
        }
    }
}

@Composable
private fun RecallNote(note: Int) {
    Text(
        stringResource(note),
        Modifier.fillMaxWidth().padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
        textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
internal fun PartOfSpeech(label: String) {
    val colors = MaterialTheme.colorScheme
    Text(label, color = colors.primary, style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.background(colors.primaryContainer, CircleShape)
            .padding(horizontal = 12.dp, vertical = 6.dp))
}

@Composable
private fun WordCard(
    word: StudyWord, revealed: Boolean, hinted: Boolean, busy: Boolean,
    speech: OfflinePronunciation?, onHint: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val chinese = LocalConfiguration.current.locales[0]?.language == "zh"
    val hasExample = word.example.isNotBlank()
    var hint by rememberSaveable(hinted) { mutableStateOf(hinted) }
    Tile(inset = if (tightLayout()) 16.dp else 22.dp, gap = 14.dp) {
        Column(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text(word.spelling, style = MaterialTheme.typography.displaySmall.copy(fontFamily = FontFamily.Serif,
                fontSize = if (word.spelling.length > 11) 30.sp else 40.sp, lineHeight = 48.sp,
                letterSpacing = (-0.5).sp), textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() })
            val phonetics = if (word.uk.isEmpty()) "" else stringResource(R.string.uk_us, word.uk, word.us)
            if (phonetics.isNotEmpty()) Text(phonetics, color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp),
                itemVerticalAlignment = Alignment.CenterVertically) {
                if (word.partOfSpeech.isNotBlank()) PartOfSpeech(word.partOfSpeech)
                SpeakButton(word.spelling, SpeechPart.Word, speech, busy)
            }
            PronunciationNotice(speech)
        }
        HorizontalDivider(color = colors.outlineVariant)
        if (revealed) {
            val definition = word.definitionForLocale()
            // Avoid a full-height animation layer for imported dictionary entries.
            Text(definition, if (definition.length < 180) Modifier.appear() else Modifier,
                style = MaterialTheme.typography.titleLarge,
                color = colors.onSurface)
            if (chinese && word.definition != word.chineseDefinition) Caption(word.definition)
        } else {
            Text(stringResource(R.string.recall_prompt), Modifier.fillMaxWidth(), color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
            if (hasExample) {
                if (!hinted) {
                    Text(stringResource(R.string.hint_timing), Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                        color = colors.onSurfaceVariant)
                }
                StudyButton(stringResource(if (hint) R.string.hide_example_hint else R.string.show_example_hint),
                    {
                        if (!hinted) onHint()
                        else {
                            if (hint && speech?.playing == SpeechPart.Example) speech.stop()
                            hint = !hint
                        }
                    },
                    Modifier.fillMaxWidth(), enabled = !busy, primary = false, icon = Glyph.Read)
            }
        }
        if (hasExample && (revealed || hint)) {
            Column(Modifier.fillMaxWidth().background(colors.surfaceContainer, ControlShape)
                .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(remember(word) { highlightExampleWord(word.example, word.spelling) },
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Serif, fontSize = 18.sp, lineHeight = 28.sp))
                if (revealed && chinese && word.chineseExample.isNotBlank()) Caption(word.chineseExample)
                SpeakButton(word.example, SpeechPart.Example, speech, busy)
            }
        }
    }
}

@Composable
internal fun PronunciationNotice(speech: OfflinePronunciation?) {
    val message = when {
        speech == null || speech.status == PronunciationStatus.Preparing -> R.string.pronunciation_loading
        speech.status == PronunciationStatus.Incompatible -> R.string.pronunciation_incompatible
        speech.status == PronunciationStatus.Unavailable -> R.string.pronunciation_unavailable
        speech.playbackFailed -> R.string.pronunciation_failed
        else -> return
    }
    Caption(stringResource(message), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}

@Composable
internal fun SpeakButton(text: String, part: SpeechPart, speech: OfflinePronunciation?, busy: Boolean = false) {
    val playing = speech?.playing == part
    val label = stringResource(when {
        playing -> R.string.stop
        part == SpeechPart.Word -> R.string.play_word
        part == SpeechPart.Article -> R.string.play_article
        else -> R.string.play_example
    })
    val state = stringResource(R.string.pronunciation_playing)
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    TextButton(
        onClick = { if (playing) speech?.stop() else speech?.play(text, part) },
        modifier = Modifier.heightIn(min = 48.dp).pressFeedback(source).semantics { if (playing) stateDescription = state },
        interactionSource = source,
        border = if (keyboardFocus(focused)) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        shape = CircleShape,
        enabled = !busy && speech?.status == PronunciationStatus.Ready,
        colors = ButtonDefaults.textButtonColors(
            containerColor = if (playing) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ),
        contentPadding = PaddingValues(horizontal = 15.dp, vertical = 10.dp),
    ) {
        Mark(if (playing) Glyph.Stop else Glyph.Speaker, 18.dp)
        Spacer(Modifier.width(7.dp))
        Text(label, style = MaterialTheme.typography.titleSmall)
    }
}

internal fun highlightExampleWord(example: String, spelling: String): AnnotatedString {
    if (spelling.isBlank()) return AnnotatedString(example)
    return buildAnnotatedString {
        append(example)
        for (match in targetPattern(spelling).findAll(example)) {
            addStyle(SpanStyle(fontWeight = FontWeight.Bold), match.range.first, match.range.last + 1)
        }
    }
}
