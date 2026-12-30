package io.github.oungy.wordnest.ui.chat

import androidx.compose.foundation.layout.*
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.oungy.wordnest.R
import io.github.oungy.wordnest.data.local.study.Exchange
import io.github.oungy.wordnest.domain.chat.Effort
import io.github.oungy.wordnest.domain.chat.wordContext
import io.github.oungy.wordnest.ui.components.*
import io.github.oungy.wordnest.ui.learning.StudyViewModel
import io.github.oungy.wordnest.ui.theme.LocalGlass
import io.github.oungy.wordnest.ui.theme.LocalOptions

@Composable
internal fun ChatScreen(
    modifier: Modifier, study: StudyViewModel, onSetup: () -> Unit, back: (() -> Unit)?,
    navigation: (@Composable (Boolean) -> Unit)? = null,
) {
    val tutor = study.tutor
    val state by tutor.state.collectAsStateWithLifecycle()
    var history by rememberSaveable { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var contextOpen by rememberSaveable { mutableStateOf(false) }
    val question by tutor.question.collectAsStateWithLifecycle()
    val compact = tightLayout()
    val issue = state.error.takeIf { state.errorSource == Operation.Chat || state.errorSource == Operation.Local }
    val picker = remember { FocusRequester() }
    val historyFocus = remember { FocusRequester() }
    val options = LocalOptions.current
    val chinese = when (options.answerLanguage) {
        "zh-CN" -> true
        "en" -> false
        else -> LocalConfiguration.current.locales[0]?.language == "zh"
    }
    val config = state.service
    val context = state.context
    val last = state.messages.lastOrNull()
    val list = rememberLazyListState()
    var displayedMessage by rememberSaveable { mutableStateOf<String?>(null) }
    ChatKeyboardWindow()
    DisposableEffect(tutor) {
        onDispose { tutor.allowSearch(false) }
    }
    RestoreSheetFocus(picking || contextOpen, picker)
    RestoreSheetFocus(history, historyFocus)
    if (history) {
        Column(modifier.fillMaxSize()) {
            History(Modifier.weight(1f), study, state.busy) { history = false }
            ChatFooter(navigation, showNotice = false)
        }
        return
    }
    LaunchedEffect(last?.id, issue) {
        // Restoring the same conversation also restores the list offset. Keep it when
        // returning from settings or history, even halfway through a long answer.
        if (issue == null && displayedMessage == last?.id) return@LaunchedEffect
        displayedMessage = last?.id
        // The new row may not have been measured yet. Use the data index and
        // keep the beginning of the reply visible without chasing each token.
        val count = 1 + (if (last == null) 1 else 0) + (if (state.truncated) 1 else 0) +
            state.messages.size + (if (issue == null) 0 else 1)
        list.requestScrollToItem(if (last != null || issue != null) count - 1 else 0)
    }

    val shortWindow = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() < 480.dp }
    val side = if (compact) 12.dp else 16.dp
    Column(modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).padding(horizontal = side)) {
            // Reserve the editor first, even when a landscape keyboard takes most of the window.
            Column(Modifier.weight(1f).chatViewport()) {
                ChatHeader(state, tutor, back, { history = true }, historyFocus, onSetup, shortWindow)
                LazyColumn(Modifier.weight(1f), state = list, contentPadding = PaddingValues(vertical = if (shortWindow) 6.dp else 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item("context") {
                        if (context.content.isEmpty() && last == null) {
                            Tile(inset = 0.dp) {
                                ActionRow(stringResource(R.string.ai_context), { picking = true }, Modifier.focusRequester(picker),
                                    detail = stringResource(R.string.ai_context_hint), icon = Glyph.Books, enabled = !state.busy)
                            }
                        } else if (context.content.isNotEmpty()) {
                            Tile(inset = 0.dp) {
                                ActionRow(stringResource(R.string.ai_full_context), { contextOpen = true },
                                    Modifier.focusRequester(picker), detail = context.label, icon = Glyph.Read)
                            }
                        }
                    }
                    if (last == null) item("examples") {
                        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                Mark(Glyph.Ai, 24.dp, MaterialTheme.colorScheme.primary)
                                Text(stringResource(R.string.ai_empty_title), style = MaterialTheme.typography.titleLarge)
                            }
                            Caption(stringResource(R.string.ai_empty_body))
                            if (state.supportsSearch && !state.allowSearch) {
                                Caption(stringResource(R.string.tutor_find_search), color = MaterialTheme.colorScheme.primary)
                            }
                            val suggestions = when {
                                context.content.isEmpty() -> listOf(R.string.ai_example1, R.string.ai_example2)
                                context.isArticle -> listOf(R.string.ai_example_article)
                                '\n' in context.content -> listOf(R.string.ai_example3)
                                else -> listOf(R.string.ai_single)
                            }
                            for (id in suggestions) {
                                ExampleQuestion(stringResource(id), tutor)
                            }
                        }
                    }
                    if (state.truncated) item("truncated") { Caption(stringResource(R.string.ai_truncated)) }
                    items(state.messages, key = { it.id }) { message ->
                        MessagePair(message, tutor, !message.complete && message.id == state.streamingId,
                            chinese, options.detailedAnswers)
                    }
                    if (issue != null) item("issue") { AiNotice(issue) }
                    if (!config.ready) item("setup") {
                        Caption(stringResource(if (config.hasKey) R.string.chat_select_model else R.string.ai_no_key),
                            Modifier.padding(horizontal = 4.dp))
                    }
                }
            }
            ChatComposer(question, state, tutor, shortWindow) {
                val latest = tutor.question.value
                if (latest.text == question.text && !latest.rejected) {
                    tutor.send(latest.text, chinese, options.detailedAnswers)
                }
            }
        }
        ChatFooter(navigation)
    }
    if (picking) WordPicker(study, emptyList(), { picking = false }) {
        tutor.newConversation(wordContext(it), keepDraft = true)
        picking = false
    }
    if (contextOpen) {
        WordNestSheet(stringResource(R.string.ai_full_context), LocalGlass.current, { contextOpen = false }) {
            Text(context.label, style = MaterialTheme.typography.titleMedium)
            SelectionContainer { Text(context.content) }
            StudyButton(stringResource(R.string.ai_new), { tutor.newConversation(); contextOpen = false },
                Modifier.fillMaxWidth(), enabled = !state.busy)
        }
    }
}

@Composable
private fun MessagePair(
    message: Exchange, tutor: TutorController, streaming: Boolean, chinese: Boolean, detailed: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Surface(Modifier.align(Alignment.End).padding(start = 24.dp).widthIn(max = 420.dp),
            shape = RoundedCornerShape(21.dp, 21.dp, 5.dp, 21.dp),
            color = colors.surfaceContainer, contentColor = colors.onSurface) {
            SelectionContainer { Text(message.question, Modifier.padding(horizontal = 15.dp, vertical = 10.dp)) }
        }
        Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Mark(Glyph.Ai, 18.dp, colors.primary)
                val effort = Effort.entries.firstOrNull { it.name == message.effort }
                val label = if (effort == null) message.model else message.model + " · " + effort.label()
                Text(label, color = colors.primary,
                    style = MaterialTheme.typography.labelLarge.copy(lineBreak = LineBreak.Heading))
            }
            if (streaming) Draft(tutor)
            else {
                AnswerWithSources(message)
                if (message.reasoningTokens != null && message.completionTokens != null && message.reasoningTokens > 0) {
                    Caption(stringResource(R.string.chat_usage, message.completionTokens, message.reasoningTokens))
                }
                if (!message.complete) Retry(message, tutor, chinese, detailed)
            }
        }
    }
}

@Composable
private fun Draft(tutor: TutorController) {
    val draft by tutor.draft.collectAsStateWithLifecycle()
    val state by tutor.state.collectAsStateWithLifecycle()
    val phase = when {
        state.searching -> R.string.web_progress
        draft.isNotEmpty() -> R.string.chat_writing
        state.thinking -> R.string.chat_reasoning
        else -> R.string.ai_thinking
    }
    Caption(stringResource(phase))
    if (draft.isNotEmpty()) Text(draft)
}

@Composable
private fun Retry(message: Exchange, tutor: TutorController, chinese: Boolean, detailed: Boolean) {
    val state by tutor.state.collectAsStateWithLifecycle()
    var confirming by remember(message.id) { mutableStateOf(false) }
    val retryFocus = remember { FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    RestoreSheetFocus(confirming, retryFocus)
    Caption(stringResource(R.string.ai_partial))
    StudyButton(stringResource(R.string.try_again), {
        keyboard?.hide()
        confirming = true
    }, Modifier.focusRequester(retryFocus), primary = false, enabled = !state.busy && state.service.ready)
    if (confirming) {
        // An edit in this sheet belongs to the retry only. Dismissing it must never
        // grant web access to the unsent question in the composer.
        var web by remember(state.service, state.allowSearch) { mutableStateOf(state.allowSearch) }
        WordNestSheet(stringResource(R.string.chat_retry_title), LocalGlass.current, { confirming = false }) {
            RetryQuestion(message.question)
            Text(state.service.model + " · " + state.effort.label())
            Caption(stringResource(if (chinese) R.string.language_chinese else R.string.language_english) +
                " · " + stringResource(if (detailed) R.string.answer_detail else R.string.chat_brief))
            if (state.supportsSearch) {
                ChoiceRow(stringResource(R.string.tutor_retry_web), web, { web = !web },
                    description = stringResource(if (web) R.string.web_retry_on else R.string.web_retry_off),
                    multiple = true, enabled = !state.busy)
                if (web) Caption(stringResource(R.string.web_explain))
            }
            Caption(stringResource(R.string.chat_retry_note))
            if (state.effort == Effort.Max) Caption(stringResource(R.string.chat_retry_max))
            StudyButton(stringResource(R.string.chat_confirm_send), {
                if (!confirming || tutor.state.value.busy) return@StudyButton
                confirming = false
                tutor.allowSearch(web && state.supportsSearch)
                tutor.send(message.question, chinese, detailed, retry = true)
            }, Modifier.fillMaxWidth(), enabled = !state.busy && state.service.ready)
        }
    }
}

@Composable
private fun RetryQuestion(question: String) {
    var expanded by remember { mutableStateOf(false) }
    var expandable by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().animateContentSize(tween(150)),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(question, style = MaterialTheme.typography.titleMedium,
            modifier = if (expanded) Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()) else Modifier,
            maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded) expandable = it.hasVisualOverflow })
        if (expandable) StudyButton(
            stringResource(if (expanded) R.string.tutor_collapse_question else R.string.tutor_expand_question),
            { expanded = !expanded }, primary = false, compact = true,
        )
    }
}

@Composable
private fun ExampleQuestion(text: String, tutor: TutorController) {
    val focus = remember { FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    var confirming by remember { mutableStateOf(false) }
    RestoreSheetFocus(confirming, focus)
    StudyButton(text, {
        val draft = tutor.question.value
        if (draft.text.isNotEmpty() || draft.rejected) {
            keyboard?.hide()
            confirming = true
        } else tutor.setQuestion(text)
    }, Modifier.fillMaxWidth().focusRequester(focus), primary = false)
    if (confirming) {
        WordNestSheet(stringResource(R.string.chat_replace_title), LocalGlass.current, { confirming = false }) {
            Text(text, style = MaterialTheme.typography.titleMedium)
            Caption(stringResource(R.string.chat_replace_note))
            StudyButton(stringResource(R.string.chat_keep_original), { confirming = false }, Modifier.fillMaxWidth())
            StudyButton(stringResource(R.string.chat_replace), {
                tutor.keepQuestion()
                tutor.setQuestion(text)
                confirming = false
            }, Modifier.fillMaxWidth(), primary = false)
        }
    }
}
