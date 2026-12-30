package io.github.oungy.wordnest.ui.library

import androidx.annotation.StringRes
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.oungy.wordnest.R
import io.github.oungy.wordnest.data.local.study.*
import io.github.oungy.wordnest.data.wordpacks.decodeReference
import io.github.oungy.wordnest.ui.components.*
import io.github.oungy.wordnest.ui.learning.*
import io.github.oungy.wordnest.ui.theme.*
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal enum class LibraryGroup(@get:StringRes val title: Int, @get:StringRes val empty: Int, val icon: Glyph) {
    Saved(R.string.library_saved, R.string.library_empty_saved, Glyph.Heart),
    Mistaken(R.string.library_mistaken, R.string.library_empty_mistaken, Glyph.Review),
    Learned(R.string.library_learned, R.string.library_empty_learned, Glyph.Leaf),
    Mastered(R.string.library_mastered, R.string.library_empty_mastered, Glyph.Check),
    All(R.string.library_all, R.string.library_empty_all, Glyph.Search);

    fun contains(entry: LibraryWord): Boolean = when (this) {
        Saved -> entry.saved
        Mistaken -> entry.mistaken
        Learned -> entry.learned
        Mastered -> entry.mastered
        All -> true
    }
}

@Composable
internal fun LibraryHome(
    snapshot: LibrarySnapshot, dashboard: StudyDashboard?,
    onGroup: (LibraryGroup) -> Unit,
    onNotebook: (String) -> Unit,
    onCreate: () -> Unit,
    onImport: () -> Unit,
    onBooks: () -> Unit,
    onBrowse: () -> Unit,
    focusTarget: @Composable (String) -> Modifier,
) {
    val counts = remember(snapshot) { LibraryGroup.entries.associateWith { snapshot.words.count(it::contains) } }
    if (dashboard != null) {
        ShelfSummary(rememberBooks(dashboard), onBrowse, onBooks, onImport, focusTarget)
    }
    Tile(inset = 0.dp, gap = 0.dp) {
        ActionRow(stringResource(R.string.library_search_words), { onGroup(LibraryGroup.All) },
            focusTarget(LibraryGroup.All.name), icon = Glyph.Search,
            detail = stringResource(R.string.lookup_hint, wordCount(snapshot.words.size)))
    }
    SectionLabel(stringResource(R.string.library_records))
    Tile(inset = 0.dp, gap = 0.dp) {
        val records = LibraryGroup.entries.filter { it != LibraryGroup.All }
        if (tightLayout()) {
            records.forEachIndexed { i, group ->
                if (i > 0) Line()
                ActionRow(stringResource(group.title), { onGroup(group) }, focusTarget(group.name),
                    icon = group.icon, value = counts.getValue(group).toString())
            }
        } else records.chunked(2).forEachIndexed { i, pair ->
            if (i > 0) Line()
            Row(Modifier.fillMaxWidth()) {
                for (group in pair) RecordShortcut(group, counts.getValue(group),
                    focusTarget(group.name).weight(1f)) { onGroup(group) }
            }
        }
    }
    SectionLabel(stringResource(R.string.library_notebooks))
    val memberships = remember(snapshot.memberships) { snapshot.memberships.groupingBy { it.notebookId }.eachCount() }
    Tile(inset = 0.dp, gap = 0.dp) {
        ActionRow(stringResource(R.string.library_create), onCreate, focusTarget("create"),
            if (snapshot.notebooks.isEmpty()) stringResource(R.string.library_empty_notebooks) else null,
            icon = Glyph.Add)
        snapshot.notebooks.forEach { book ->
            Line()
            ActionRow(book.name, { onNotebook(book.id) }, focusTarget(book.id), icon = Glyph.Note,
                value = (memberships[book.id] ?: 0).toString())
        }
    }
}

@Composable
private fun RecordShortcut(group: LibraryGroup, count: Int, modifier: Modifier, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    var focused by remember { mutableStateOf(false) }
    Column(modifier.focusProperties { canFocus = true }.pressFeedback(source).clip(ControlShape)
        .onFocusChanged { focused = it.isFocused }
        .then(if (keyboardFocus(focused)) Modifier.border(2.dp, colors.primary, ControlShape) else Modifier)
        .clickable(source, ripple(), role = Role.Button, onClick = open)
        .padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Mark(group.icon, 19.dp, colors.primary)
            Text(stringResource(group.title), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Mark(Glyph.Next, 14.dp, colors.outline)
        }
        Text(count.toString(), style = MaterialTheme.typography.headlineSmall)
    }
}

@Composable
internal fun DictionaryCard(word: StudyWord) {
    val chinese = LocalConfiguration.current.locales[0]?.language == "zh"
    val speech = rememberOfflinePronunciation()
    Tile {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            if (word.partOfSpeech.isNotEmpty()) Caption(word.partOfSpeech)
            if (word.uk.isNotBlank()) Caption(stringResource(R.string.uk_us, word.uk, word.us))
            SpeakButton(word.spelling, SpeechPart.Word, speech)
        }
        PronunciationNotice(speech)
        Text(word.definitionForLocale(), style = MaterialTheme.typography.titleLarge)
        if (chinese && word.definition != word.chineseDefinition) Caption(word.definition)
        if (word.example.isNotBlank()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text(highlightExampleWord(word.example, word.spelling),
                style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Serif))
            if (chinese && word.chineseExample.isNotBlank()) Caption(word.chineseExample)
            SpeakButton(word.example, SpeechPart.Example, speech)
        }
        Usage(word, speech)
    }
}

@Composable
internal fun Usage(word: StudyWord, speech: OfflinePronunciation?) {
    val chinese = LocalConfiguration.current.locales[0]?.language == "zh"
    if (word.phrases.isNotBlank()) {
        SectionLabel(stringResource(R.string.collocations))
        Text(word.phrases.split(" · ").joinToString("\n") { if (chinese) it.replace("｜", "   ") else it.substringBefore("｜") })
    }
    if (word.tip.isNotBlank() && chinese) {
        SectionLabel(stringResource(R.string.usage_tip))
        Caption(word.tip)
    }
    if (word.reference.isEmpty()) return
    var expanded by rememberSaveable(word.id) { mutableStateOf(false) }
    StudyButton(stringResource(if (expanded) R.string.reference_close else R.string.reference_open), {
        if (expanded && speech?.playing == SpeechPart.FurtherExample) speech.stop()
        expanded = !expanded
    }, Modifier.fillMaxWidth(), primary = false, icon = Glyph.Read)
    if (!expanded) return
    val details = remember(word.reference) { decodeReference(word.reference) }
    if (details == null) {
        Notice(stringResource(R.string.study_load_error), true)
        return
    }
    SectionLabel(stringResource(R.string.reference_example))
    Text(highlightExampleWord(details.example, word.spelling),
        style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Serif))
    if (chinese) Caption(details.translation)
    SpeakButton(details.example, SpeechPart.FurtherExample, speech)
    if (details.senses.isNotEmpty()) {
        SectionLabel(stringResource(R.string.reference_senses))
        details.senses.forEach { sense ->
            Column {
                Text(sense.part + "   " + if (chinese) sense.zh else sense.en, style = MaterialTheme.typography.titleMedium)
                if (chinese) Caption(sense.en)
            }
        }
    }
    for ((label, values) in listOf(
        R.string.reference_family to details.family,
        R.string.reference_syn to details.synonyms,
        R.string.reference_ant to details.antonyms,
    )) {
        if (values.isNotEmpty()) {
            SectionLabel(stringResource(label))
            Text(values.joinToString("  ·  "))
        }
    }
    Caption(stringResource(R.string.book_atlas))
}

@Composable
internal fun PersonalNote(id: String, dao: JournalDao) {
    // null means loading. Do not open an empty editor before an existing note arrives.
    val note by remember(dao, id) { dao.note(id).map { it.orEmpty() } }
        .collectAsStateWithLifecycle(initialValue = null)
    val focus = remember { FocusRequester() }
    var original by rememberSaveable(id) { mutableStateOf<String?>(null) }
    RestoreSheetFocus(original != null, focus)
    Tile {
        Text(stringResource(R.string.notes_title), style = MaterialTheme.typography.titleMedium)
        if (!note.isNullOrEmpty()) Text(note.orEmpty())
        StudyButton(stringResource(R.string.notes_action), { original = note },
            Modifier.focusRequester(focus), enabled = note != null, primary = false, icon = Glyph.Pen)
    }
    val initial = original ?: return
    val scope = rememberCoroutineScope()
    var body by rememberSaveable(id, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(initial)) }
    var discarding by rememberSaveable(id) { mutableStateOf(false) }
    var tooLong by rememberSaveable(id) { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val editor = remember { FocusRequester() }
    var resume by remember { mutableStateOf(false) }
    fun dismiss() {
        if (saving) return
        if (body.text == initial) original = null else discarding = true
    }
    fun resumeEditing() {
        resume = true
        discarding = false
    }
    if (discarding) {
        WordNestSheet(stringResource(R.string.notes_discard_title), LocalGlass.current, ::resumeEditing) {
            StudyButton(stringResource(R.string.notes_keep_editing), ::resumeEditing, Modifier.fillMaxWidth())
            StudyButton(stringResource(R.string.notes_discard), { original = null },
                Modifier.fillMaxWidth(), destructive = true)
        }
        return
    }
    fun save() {
        val value = body.text.trim()
        if (saving || tooLong || note == null || value == note) return
        saving = true
        scope.launch {
            try {
                if (value.isEmpty()) dao.deleteNote(id) else dao.writeNote(WordNote(id, value))
                original = null
            } catch (_: android.database.SQLException) { failed = true }
            finally { saving = false }
        }
    }
    WordNestSheet(stringResource(R.string.notes_title), LocalGlass.current, ::dismiss, onExpanded = {
        if (resume) {
            editor.requestFocus()
            resume = false
        }
    }) {
        OutlinedTextField(value = body, onValueChange = { next ->
            if (next.text != body.text) tooLong = next.text.length > 2000
            if (next.text.length <= 2000) body = next
        }, shape = ControlShape, minLines = 3, maxLines = 8, enabled = !saving,
            modifier = Modifier.fillMaxWidth().focusRequester(editor),
            label = { FieldLabel(stringResource(R.string.notes_hint)) }, isError = tooLong,
            supportingText = { Text(stringResource(if (tooLong) R.string.notes_too_long else R.string.notes_limit)) })
        if (tooLong) StudyButton(stringResource(R.string.notes_keep_current), { tooLong = false },
            Modifier.fillMaxWidth(), primary = false)
        if (failed) Notice(stringResource(R.string.study_save_error), true)
        val clearing = body.text.isBlank() && !note.isNullOrBlank()
        StudyButton(stringResource(if (clearing) R.string.notes_clear else R.string.library_save_name),
            ::save, Modifier.fillMaxWidth(), enabled = !saving && !tooLong && note != null && body.text.trim() != note,
            destructive = clearing)
    }
}

@Composable
internal fun StudyWord.definitionForLocale(): String =
    if (LocalConfiguration.current.locales[0]?.language == "zh") chineseDefinition else definition

@Composable
internal fun wordCount(count: Int): String = pluralStringResource(R.plurals.library_word_count, count, count)
