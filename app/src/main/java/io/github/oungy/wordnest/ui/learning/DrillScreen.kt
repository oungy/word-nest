package io.github.oungy.wordnest.ui.learning

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.oungy.wordnest.R
import io.github.oungy.wordnest.data.local.study.DrillAction
import io.github.oungy.wordnest.data.local.study.DrillCard
import io.github.oungy.wordnest.data.local.study.DrillQuestions
import io.github.oungy.wordnest.data.local.study.DrillTurn
import io.github.oungy.wordnest.ui.components.*
import io.github.oungy.wordnest.ui.library.definitionForLocale
import io.github.oungy.wordnest.ui.theme.ControlShape

@Composable
internal fun DrillScreen(
    card: DrillCard, busy: Boolean, error: StudyError?,
    onAction: (DrillAction) -> Unit, onLeave: () -> Unit,
) {
    val turn = card.record
    val chinese = LocalConfiguration.current.locales[0].language == "zh"
    val hidden = turn.kind == "Recall" && !turn.revealed
    val cue = remember(card.word, hidden, chinese) {
        if (hidden) DrillQuestions.safeCue(card.word, chinese)
            ?: DrillQuestions.safeCue(card.word, !chinese) else null
    }
    val cloze = remember(card.word, hidden) { if (hidden) DrillQuestions.cloze(card.word) else null }
    val hasClue = !hidden || cue != null || cloze != null
    val colors = MaterialTheme.colorScheme
    val input = LocalInputModeManager.current
    val count = if (card.manual) stringResource(R.string.drill_remaining, turn.turn, card.remaining)
        else stringResource(R.string.drill_round, turn.turn)
    BoxWithConstraints(Modifier.fillMaxSize().testTag("drill-screen"), contentAlignment = Alignment.TopCenter) {
        val compact = maxHeight < 390.dp
        val moveCount = compact || tightLayout()
        val side = if (maxWidth < 360.dp) 12.dp else 20.dp
        val skipWidth = maxWidth * .4f
        Column(Modifier.widthIn(max = 608.dp).fillMaxSize().padding(horizontal = side)) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = if (compact) 2.dp else 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SymbolButton(Glyph.Back, stringResource(R.string.drill_exit), onLeave, Modifier.testTag("drill-exit"))
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.drill_title), Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                    if (!moveCount) Text(count, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
                if (turn.revealed) {
                    Spacer(Modifier.width(48.dp))
                } else {
                    DrillLink(R.string.drill_skip, R.string.drill_skip_word, "drill-skip", !busy,
                        Modifier.widthIn(max = skipWidth)) {
                        onAction(DrillAction.Skip)
                    }
                }
            }
            HorizontalDivider(color = colors.outlineVariant)
            // Never cross-fade an old answer over a new prompt. Start each stage at the top.
            key(turn.day, turn.wordId, turn.turn, turn.revealed) {
                val scroll = rememberScrollState()
                val focus = remember { FocusRequester() }
                LaunchedEffect(busy) {
                    if (!busy && input.inputMode == InputMode.Keyboard && hasClue) focus.requestFocus()
                }
                LaunchedEffect(error) {
                    if (error != null) scroll.scrollTo(0)
                }
                Column(
                    Modifier.weight(1f).fillMaxWidth().testTag("drill-content")
                        .verticalScroll(scroll).padding(vertical = if (compact) 8.dp else 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 16.dp),
                ) {
                    StudyStatus(error)
                    if (moveCount) Caption(count)
                    DrillProgress(card)
                    if (turn.revealed) {
                        Answer(card, chinese)
                    } else if (hidden) {
                        // Only the vetted strings enter composition, including the accessibility tree.
                        Tile {
                            Caption(stringResource(if (hasClue) R.string.drill_recall_prompt else R.string.drill_no_cue))
                            if (cue != null) Text(cue, Modifier.semantics { heading() },
                                style = MaterialTheme.typography.headlineSmall)
                            if (cloze != null) Text(cloze, Modifier.testTag("drill-cloze"),
                                style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif))
                        }
                    } else {
                        val choice = turn.kind == "Choice"
                        Tile {
                            Headword(card.word.spelling)
                            Text(stringResource(if (choice) R.string.drill_pick else R.string.drill_self_prompt),
                                Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center, color = colors.onSurfaceVariant)
                        }
                        if (choice) {
                            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                card.options.forEachIndexed { index, option ->
                                    ChoiceRow(
                                        title = option.definitionForLocale(), selected = turn.choice == index,
                                        onSelect = { onAction(DrillAction.Pick(index)) }, enabled = !busy,
                                        modifier = Modifier.testTag("drill-option-$index")
                                            .then(if (index == 0) Modifier.focusRequester(focus) else Modifier),
                                        titleStyle = MaterialTheme.typography.bodyLarge,
                                    )
                                }
                            }
                        }
                    }
                    DrillLink(R.string.drill_invalid, R.string.drill_invalid_hint, "drill-invalid", !busy) {
                        onAction(DrillAction.Invalid)
                    }
                }
                HorizontalDivider(color = colors.outlineVariant)
                DrillActions(turn, !busy && hasClue, compact, focus, onAction)
            }
        }
    }
}

@Composable
private fun DrillLink(
    label: Int, description: Int, tag: String, enabled: Boolean, modifier: Modifier = Modifier,
    click: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val colors = MaterialTheme.colorScheme
    val hint = stringResource(description)
    TextButton(
        click, modifier.testTag(tag).heightIn(min = 48.dp).pressFeedback(source).semantics { contentDescription = hint },
        enabled = enabled, interactionSource = source, shape = ControlShape,
        border = if (keyboardFocus(focused)) BorderStroke(2.dp, colors.primary) else null,
        colors = ButtonDefaults.textButtonColors(
            contentColor = colors.onSurfaceVariant,
            disabledContainerColor = colors.surfaceVariant, disabledContentColor = colors.onSurfaceVariant,
        ),
    ) {
        Text(stringResource(label), style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
    }
}

@Composable
private fun DrillProgress(card: DrillCard) {
    val turn = card.record
    val pickedRight = turn.kind == "Choice" && turn.revealed &&
        card.options.getOrNull(turn.choice)?.id == card.word.id
    DrillProgress(card.recognized || pickedRight, card.recalled, card.reviewed, turn.kind == "Recall")
}

@Composable
internal fun DrillProgress(
    recognized: Boolean, recalled: Boolean, reviewed: Boolean, activeRecall: Boolean? = null,
) {
    val colors = MaterialTheme.colorScheme
    @Composable
    fun RowScope.Step(label: Int, done: Boolean, current: Boolean) {
        val state = stringResource(when {
            done -> R.string.drill_done
            current -> R.string.drill_current
            else -> R.string.drill_pending
        })
        val ink = if (done || current) colors.primary else colors.onSurfaceVariant
        Column(
            Modifier.weight(1f).semantics(mergeDescendants = true) { stateDescription = state },
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                Modifier.size(22.dp).then(if (done) Modifier.background(ink, CircleShape)
                    else Modifier.border(if (current) 2.dp else 1.dp, ink, CircleShape)),
                contentAlignment = Alignment.Center,
            ) {
                if (done) Mark(Glyph.Check, 16.dp, colors.onPrimary)
                else if (current) Box(Modifier.size(8.dp).background(ink, CircleShape))
            }
            Text(stringResource(label), style = MaterialTheme.typography.bodySmall,
                color = ink, textAlign = TextAlign.Center)
        }
    }
    Row(Modifier.fillMaxWidth().drawBehind {
        val step = size.width / 3
        val inset = 17.dp.toPx()
        val y = 11.dp.toPx()
        if (step > inset * 2) repeat(2) { i ->
            val origin = (i + .5f) * step
            val done = if (i == 0) recognized else recalled
            drawLine(if (done) colors.primary.copy(alpha = .55f) else colors.outlineVariant,
                Offset(origin + inset, y), Offset(origin + step - inset, y), 1.5.dp.toPx())
        }
    }) {
        Step(R.string.drill_meaning, recognized, activeRecall == false)
        Step(R.string.drill_recall, recalled, activeRecall == true)
        Step(R.string.drill_review, reviewed, false)
    }
}

@Composable
private fun Headword(spelling: String) {
    Text(
        spelling, Modifier.fillMaxWidth().testTag("drill-word").semantics { heading() },
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.displaySmall.copy(fontFamily = FontFamily.Serif,
            fontSize = if (spelling.length > 11) 30.sp else 38.sp, lineHeight = 46.sp),
    )
}

@Composable
private fun Answer(card: DrillCard, chinese: Boolean) {
    val word = card.word
    val turn = card.record
    val colors = MaterialTheme.colorScheme
    Tile(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        if (turn.kind == "Choice") {
            val selected = card.options.getOrNull(turn.choice)
            val correct = selected?.id == word.id
            val label = when {
                correct -> R.string.drill_correct
                selected == null -> R.string.drill_uncertain
                else -> R.string.drill_missed
            }
            Text(stringResource(label), Modifier.fillMaxWidth().testTag("drill-feedback"),
                textAlign = TextAlign.Center, color = colors.primary, style = MaterialTheme.typography.titleMedium)
            if (!correct && selected != null) Caption(stringResource(R.string.drill_selected, selected.definitionForLocale()))
        }
        Headword(word.spelling)
        HorizontalDivider(color = colors.outlineVariant)
        Text(word.definitionForLocale(), style = MaterialTheme.typography.titleLarge)
        if (word.example.isNotBlank()) {
            Text(highlightExampleWord(word.example, word.spelling),
                style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Serif, fontSize = 18.sp))
            if (chinese && word.chineseExample.isNotBlank()) Caption(word.chineseExample)
        }
    }
    val note = when (turn.kind) {
        "Choice" -> R.string.drill_unchanged
        "Recall" -> R.string.drill_check_word
        else -> R.string.drill_check_meaning
    }
    Text(stringResource(note), color = colors.onSurfaceVariant, textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun DrillActions(
    turn: DrillTurn, enabled: Boolean, compact: Boolean, focus: FocusRequester,
    onAction: (DrillAction) -> Unit,
) {
    val target = Modifier.focusRequester(focus)
    Row(
        Modifier.fillMaxWidth().padding(vertical = if (compact) 4.dp else 10.dp).height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when {
            turn.kind == "Choice" && !turn.revealed ->
                StudyButton(stringResource(R.string.drill_unsure), { onAction(DrillAction.Pick(4)) },
                    Modifier.fillMaxWidth().testTag("drill-unsure"), enabled, primary = false)
            turn.kind == "Choice" ->
                StudyButton(stringResource(R.string.drill_continue), { onAction(DrillAction.Continue) },
                    target.fillMaxWidth().testTag("drill-continue"), enabled)
            !turn.revealed -> {
                val label = if (turn.kind == "Recall") R.string.drill_reveal_word else R.string.drill_reveal_meaning
                StudyButton(stringResource(label), { onAction(DrillAction.Reveal) },
                    target.fillMaxWidth().testTag("drill-reveal"), enabled)
            }
            else -> {
                StudyButton(stringResource(R.string.drill_wrong), { onAction(DrillAction.Wrong) },
                    target.weight(1f).fillMaxHeight().testTag("drill-wrong"), enabled, primary = false, compact = true)
                StudyButton(stringResource(R.string.drill_right), { onAction(DrillAction.Right) },
                    Modifier.weight(1f).fillMaxHeight().testTag("drill-right"), enabled, primary = false, compact = true)
            }
        }
    }
}
