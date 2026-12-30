package io.github.oungy.wordnest.ui.reading

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.oungy.wordnest.R
import io.github.oungy.wordnest.data.local.settings.EditPreferences
import io.github.oungy.wordnest.data.local.study.StudyWord
import io.github.oungy.wordnest.domain.chat.ContextSelection
import io.github.oungy.wordnest.ui.learning.PronunciationNotice
import io.github.oungy.wordnest.ui.learning.PronunciationStatus
import io.github.oungy.wordnest.ui.learning.SpeechPart
import io.github.oungy.wordnest.ui.learning.rememberOfflinePronunciation
import io.github.oungy.wordnest.domain.reading.*
import io.github.oungy.wordnest.ui.chat.*
import io.github.oungy.wordnest.ui.components.*
import io.github.oungy.wordnest.ui.learning.StudyViewModel
import io.github.oungy.wordnest.ui.library.DefinitionSheet
import io.github.oungy.wordnest.ui.settings.ToggleSetting
import io.github.oungy.wordnest.ui.settings.readingSizes
import io.github.oungy.wordnest.ui.theme.*

@Composable
internal fun ReadingScreen(
    modifier: Modifier,
    study: StudyViewModel,
    onSetup: () -> Unit,
    onAsk: (ContextSelection) -> Unit,
    update: (EditPreferences) -> Unit,
    onExitReceived: (() -> Unit)? = null,
) {
    val tutor = study.tutor
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val state by tutor.state.collectAsStateWithLifecycle()
    val reading = state.reading
    var creating by rememberSaveable { mutableStateOf(false) }
    var pasting by rememberSaveable { mutableStateOf(false) }
    var offline by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val saved by remember { study.database.journal().articles() }.collectAsStateWithLifecycle(initialValue = null)
    val shelf = rememberLazyListState()
    when {
        reading != null -> {
            LaunchedEffect(reading.article.id) {
                if (creating || pasting) offline = false
                creating = false
                pasting = false
            }
            val close = onExitReceived ?: tutor::closeReading
            BackHandler(onBack = close)
            key(reading.article.id) {
                Reader(modifier, reading, study, onAsk, update, !state.busy, close)
            }
        }
        // Deleting a just-saved share also ends the separate pickup activity.
        onExitReceived != null -> LaunchedEffect(Unit) { onExitReceived() }
        pasting -> PassageEditor(modifier, tutor) {
            tutor.clearError()
            pasting = false
        }
        creating || state.operation == Operation.Reading -> {
            fun close() {
                if (tutor.state.value.operation == Operation.Reading) tutor.cancel()
                tutor.clearError()
                creating = false
            }
            BackHandler { close() }
            Generator(modifier, study, state, onSetup, ::close)
        }
        else -> {
            val showOffline = offline ?: saved.orEmpty().isEmpty()
            LazyColumn(modifier.fillMaxSize(), state = shelf, contentPadding = PaddingValues(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                item {
                    PageTitle(stringResource(R.string.reading))
                }
                item(key = "reading-actions") {
                    Tile(color = MaterialTheme.colorScheme.surfaceContainer, gap = 10.dp) {
                        Text(stringResource(R.string.reading_new), style = MaterialTheme.typography.titleLarge)
                        Caption(stringResource(if (state.service.ready) R.string.reading_choose else R.string.reading_setup_hint))
                        FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = if (tightLayout() || locale.language != "zh") 1 else 2,
                            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            StudyButton(stringResource(R.string.reading_hint), {
                                tutor.clearError()
                                creating = true
                            }, Modifier.weight(1f), enabled = state.canRead, icon = Glyph.Ai, compact = true)
                            StudyButton(stringResource(R.string.reading_paste), {
                                tutor.clearError()
                                pasting = true
                            }, Modifier.weight(1f), enabled = state.canRead && !state.busy,
                                primary = false, icon = Glyph.Pen, compact = true)
                        }
                    }
                }
                if (state.readingError != null) item { AiNotice(state.readingError) }
                item(key = "reading-collection") {
                    ShelfTabs(listOf(false, true), showOffline, label = {
                        stringResource(if (it) R.string.reading_local else R.string.reading_saved)
                    }) { offline = it }
                }
                if (state.loadingReading || saved == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                if (saved == null) return@LazyColumn
                if (!showOffline) {
                    if (saved.orEmpty().isEmpty()) item { Caption(stringResource(R.string.reading_empty)) }
                    items(saved.orEmpty(), key = { it.id }) { article ->
                        Tile(inset = 0.dp) {
                            ActionRow(article.title, { tutor.read(article.id) },
                                detail = article.level.ifEmpty { stringResource(R.string.reading_mine) } +
                                    "  ·  " + java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, locale)
                                    .format(java.util.Date(article.created)), icon = Glyph.Read, enabled = state.canRead)
                        }
                    }
                    return@LazyColumn
                }
                itemsIndexed(localReadings, key = { _, it -> it.article.id }) { i, item ->
                    val article = item.article
                    val count = remember(article.body) { article.body.split(Regex("\\s+")).size }
                    val colors = MaterialTheme.colorScheme
                    val interaction = remember { MutableInteractionSource() }
                    var focused by remember { mutableStateOf(false) }
                    val focusRing = keyboardFocus(focused)
                    Surface(onClick = { tutor.read(article.id) }, enabled = state.canRead, shape = PanelShape,
                        modifier = Modifier.pressFeedback(interaction).onFocusChanged { focused = it.isFocused }
                            .alpha(if (state.canRead) 1f else .6f),
                        interactionSource = interaction,
                        border = if (focusRing) androidx.compose.foundation.BorderStroke(2.dp, colors.primary)
                            else androidx.compose.foundation.BorderStroke(.7.dp, colors.outlineVariant),
                        color = colors.surfaceContainerHigh, contentColor = colors.onSurface) {
                        Row(Modifier.fillMaxWidth().padding(16.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            ReadingCover(article.level, i)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(article.title, style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif))
                                Caption(stringResource(R.string.reading_words, count) + "  ·  " +
                                    stringResource(R.string.reading_origin))
                            }
                            Mark(Glyph.Next, 17.dp, colors.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReadingCover(level: String, index: Int) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = ControlShape, color = colors.primaryContainer, contentColor = colors.onPrimaryContainer) {
        Box(Modifier.defaultMinSize(minWidth = 60.dp, minHeight = 80.dp)) {
            Canvas(Modifier.matchParentSize()) {
                val center = Offset(size.width * (.25f + .28f * (index % 3)), size.height)
                for (ring in 1..5) {
                    drawCircle(colors.primary.copy(alpha = .24f), size.width * ring / 7, center, style = Stroke(1.2.dp.toPx()))
                }
            }
            Text(level, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(12.dp))
        }
    }
}

@Composable
private fun Generator(
    modifier: Modifier, study: StudyViewModel, state: TutorState, setup: () -> Unit, close: () -> Unit,
) {
    var topic by rememberSaveable { mutableStateOf("") }
    var level by rememberSaveable { mutableStateOf("B1") }
    var ids by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    RestoreSheetFocus(choosing, focus)
    val words by produceState(emptyList<StudyWord>(), ids) {
        val map = study.database.studyDao().wordsById(ids).associateBy { it.id }
        value = ids.mapNotNull { map[it] }
    }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val formScroll = rememberScrollState()
    // Keep the draft above this branch. Tab changes must never start another request.
    if (state.operation == Operation.Reading) {
        Column(modifier.fillMaxHeight()) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                PageTitle(stringResource(R.string.reading_wait), back = close)
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Caption(stringResource(R.string.reading_stop_hint))
                Tile(Modifier.fillMaxWidth()) {
                    Text("$level  ·  " + state.service.model, style = MaterialTheme.typography.titleMedium)
                    if (topic.isNotBlank()) Text(topic)
                    Text(words.joinToString("  ·  ") { it.spelling }, color = MaterialTheme.colorScheme.primary)
                }
            }
            StudyButton(stringResource(R.string.stop), {
                if (study.tutor.state.value.operation == Operation.Reading) study.tutor.cancel()
            }, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), primary = false, icon = Glyph.Stop)
        }
        return
    }
    Column(modifier.verticalScroll(formScroll).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PageTitle(stringResource(R.string.reading_new), back = close)
        Tile {
            Text(stringResource(R.string.reading_targets), style = MaterialTheme.typography.titleMedium)
            if (words.isEmpty()) Caption(stringResource(R.string.ai_context_hint))
            else Text(words.joinToString("  ·  ") { it.spelling }, color = MaterialTheme.colorScheme.primary)
            StudyButton(stringResource(if (words.isEmpty()) R.string.new_target else R.string.edit_selection),
                { choosing = true }, Modifier.fillMaxWidth().focusRequester(focus),
                enabled = !state.busy, primary = false, icon = Glyph.Books)
            OutlinedTextField(topic, { topic = it.take(120) }, Modifier.fillMaxWidth(), enabled = !state.busy,
                singleLine = true, shape = ControlShape, label = { FieldLabel(stringResource(R.string.reading_topic)) })
            Text(stringResource(R.string.reading_level), style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (option in listOf("A2", "B1", "B2", "C1")) {
                    FilterChip(level == option, { level = option }, { Text(option) }, enabled = !state.busy,
                        modifier = Modifier.heightIn(min = 48.dp), shape = ControlShape,
                        leadingIcon = if (level == option) { { Mark(Glyph.Check, 16.dp) } } else null,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            selectedLeadingIconColor = MaterialTheme.colorScheme.primary,
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer))
                }
            }
        }
        AiNotice(state.error.takeIf { state.errorSource == Operation.Reading })
        if (!state.service.ready) {
            Caption(stringResource(if (state.service.hasKey) R.string.chat_select_model else R.string.ai_no_key))
            StudyButton(stringResource(R.string.service_config), setup, Modifier.fillMaxWidth(), icon = Glyph.Settings)
        } else {
            Caption(state.service.model + "  ·  " + stringResource(R.string.reading_request))
            StudyButton(stringResource(R.string.reading_action), {
                keyboard?.hide()
                focusManager.clearFocus()
                study.tutor.generate(words, topic, level)
            }, Modifier.fillMaxWidth(), enabled = !state.busy && words.isNotEmpty() && words.map { it.id } == ids,
                icon = Glyph.Ai)
        }
    }
    if (choosing) WordPicker(study, words, { choosing = false }) {
        ids = it.map { word -> word.id }
        choosing = false
    }
}

@Composable
private fun Reader(
    modifier: Modifier, reading: Reading, study: StudyViewModel, onAsk: (ContextSelection) -> Unit,
    update: (EditPreferences) -> Unit, available: Boolean, close: () -> Unit,
) {
    val tutor = study.tutor
    val article = reading.article
    var expanded by rememberSaveable { mutableStateOf(false) }
    var options by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var definition by rememberSaveable { mutableStateOf<String?>(null) }
    var lookup by rememberSaveable { mutableStateOf<String?>(null) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var fromFooter by rememberSaveable { mutableStateOf(false) }
    val search = remember { FocusRequester() }
    RestoreSheetFocus(picking, search)
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val fonts = remember { FocusRequester() }
    val trash = remember { FocusRequester() }
    RestoreSheetFocus(options, fonts)
    RestoreSheetFocus(deleting, trash)
    val prefs = LocalOptions.current
    val colors = MaterialTheme.colorScheme
    val size = prefs.readingSize
    val local = article.id.startsWith("local-")
    val personal = article.id.startsWith("clip-")
    val speech = rememberOfflinePronunciation()
    LaunchedEffect(definition, lookup, picking) {
        if (definition != null || lookup != null || picking) speech?.stop()
    }
    val body = remember(reading, prefs.highlight, colors) {
        buildAnnotatedString {
            append(article.body)
            val used = mutableListOf<IntRange>()
            for (word in reading.words.sortedByDescending { it.spelling.length }) {
                for (hit in targetPattern(word.spelling).findAll(article.body)) {
                    if (used.any { hit.range.first <= it.last && hit.range.last >= it.first }) continue
                    used.add(hit.range)
                    val style = if (prefs.highlight) SpanStyle(color = colors.primary,
                        fontWeight = FontWeight.SemiBold, background = colors.primaryContainer) else SpanStyle()
                    addLink(LinkAnnotation.Clickable(word.id,
                        TextLinkStyles(style = style, focusedStyle = SpanStyle(textDecoration = TextDecoration.Underline))) {
                        fromFooter = false
                        definition = word.id
                    }, hit.range.first, hit.range.last + 1)
                }
            }
        }
    }
    val scroll = rememberScrollState()
    Column(modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            SymbolButton(Glyph.Back, stringResource(R.string.go_back), close)
            Spacer(Modifier.weight(1f))
            val playing = speech?.playing == SpeechPart.Article
            SymbolButton(if (playing) Glyph.Stop else Glyph.Speaker,
                stringResource(if (playing) R.string.stop else R.string.play_article), {
                    if (speech?.playing == SpeechPart.Article) speech.stop() else speech?.play(article.body, SpeechPart.Article)
                }, enabled = speech?.status == PronunciationStatus.Ready, selected = playing)
            SymbolButton(Glyph.Search, stringResource(R.string.article_lookup), { picking = true },
                Modifier.focusRequester(search))
            SymbolButton(Glyph.TextSize, stringResource(R.string.reading_mode), { options = true }, Modifier.focusRequester(fonts))
        }
        Canvas(Modifier.fillMaxWidth().height(2.dp)) {
            if (scroll.maxValue > 0) {
                val fraction = scroll.value.toFloat() / scroll.maxValue
                drawRect(colors.outlineVariant.copy(alpha = .45f))
                drawRect(colors.primary, size = this.size.copy(width = this.size.width * fraction))
            }
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(horizontal = 21.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val source = if (personal) stringResource(R.string.reading_mine)
                else article.level + "  ·  " + (if (local) stringResource(R.string.reading_origin)
                    else stringResource(R.string.reading_by, article.model)) + "  ·  " +
                    stringResource(R.string.reading_coverage, reading.words.size - reading.missing.size, reading.words.size)
                Caption(source, Modifier.weight(1f))
                if (!local) SymbolButton(Glyph.Delete, stringResource(R.string.reading_delete), { deleting = true },
                    Modifier.focusRequester(trash), enabled = available, solid = false)
            }
            Text(article.title, Modifier.semantics { heading() },
                style = MaterialTheme.typography.displaySmall.copy(fontFamily = FontFamily.Serif))
            Caption(stringResource(R.string.lookup_tap))
            PronunciationNotice(speech)
            if (reading.missing.isNotEmpty()) Notice(stringResource(R.string.reading_missing,
                reading.missing.joinToString { it.spelling }))
            // Use one hit test for unmarked words instead of composing a link for every word.
            // Highlighted targets retain their own accessible link semantics and stable IDs.
            Text(body, modifier = Modifier.pointerInput(body) {
                detectTapGestures { point ->
                    val measure = layout ?: return@detectTapGestures
                    val position = measure.getOffsetForPosition(point)
                    val index = listOf(position, position - 1).firstOrNull {
                        it in body.indices && measure.getBoundingBox(it).contains(point)
                    } ?: return@detectTapGestures
                    val link = body.getLinkAnnotations(index, index + 1).firstOrNull()?.item
                    fromFooter = false
                    if (link is LinkAnnotation.Clickable) definition = link.tag
                    else lookup = wordAt(article.body, index)
                }
            }, onTextLayout = { layout = it }, fontSize = size.sp, lineHeight = (size * 1.62f).sp,
                fontFamily = FontFamily.Serif, color = colors.onSurface)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (word in reading.words) {
                    val focus = remember(word.id) { FocusRequester() }
                    RestoreSheetFocus(fromFooter && definition == word.id, focus)
                    StudyButton(word.spelling, { fromFooter = true; definition = word.id }, Modifier.focusRequester(focus), primary = false)
                }
            }
            if (article.translation.isNotBlank()) StudyButton(stringResource(if (expanded) R.string.reading_hide else R.string.reading_translation),
                { expanded = !expanded }, Modifier.fillMaxWidth(), primary = false, icon = Glyph.Read)
            AnimatedVisibility(expanded, enter = fadeIn(tween(150)), exit = fadeOut(tween(100))) {
                Tile { Text(article.translation, lineHeight = (size * 1.55f).sp, fontSize = (size - 2).sp) }
            }
            AskButton(stringResource(R.string.reading_ask), enabled = available, primary = true, scroll = scroll) {
                onAsk(ContextSelection(article.title, article.body, isArticle = true))
            }
        }
    }
    if (picking) ArticleWordPicker(article.body, definition != null || lookup != null, { picking = false }) { token ->
        fromFooter = false
        val target = reading.words.firstOrNull { it.spelling.equals(token, ignoreCase = true) }
        if (target != null) definition = target.id else lookup = token
    }
    if (options) WordNestSheet(stringResource(R.string.reading_mode), LocalGlass.current, { options = false }) {
        for ((value, label) in readingSizes) {
            ChoiceRow(stringResource(label), selected = value == size,
                onSelect = { update { copy(readingSize = value) } })
        }
        ToggleSetting(R.string.reading_highlight, prefs.highlight) { update { copy(highlight = it) } }
    }
    if (deleting) WordNestSheet(stringResource(R.string.reading_delete), LocalGlass.current, { deleting = false }) {
        Text(stringResource(R.string.reading_remove))
        StudyButton(stringResource(R.string.remove), {
            deleting = false
            tutor.deleteArticle(article.id)
        }, Modifier.fillMaxWidth(), enabled = available, destructive = true)
    }
    reading.words.firstOrNull { it.id == definition }?.let { word ->
        DefinitionSheet(study, word.spelling, target = word, dismiss = { definition = null }, ask = { definition = null; onAsk(it) })
    }
    lookup?.let { spelling ->
        DefinitionSheet(study, spelling, dismiss = { lookup = null }, ask = { lookup = null; onAsk(it) })
    }
}
