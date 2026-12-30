package io.github.oungy.wordnest.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.oungy.wordnest.R
import io.github.oungy.wordnest.domain.chat.looksLikeKey
import io.github.oungy.wordnest.ui.components.*
import io.github.oungy.wordnest.ui.learning.StudyViewModel
import io.github.oungy.wordnest.ui.theme.LocalGlass

private data class Entry(val id: String, val title: String, val detail: String, val unsent: Boolean)

@Composable
internal fun History(modifier: Modifier, study: StudyViewModel, busy: Boolean, close: () -> Unit) {
    val tutor = study.tutor
    val threads by remember { study.database.journal().history() }.collectAsStateWithLifecycle(emptyList())
    val drafts by tutor.savedDrafts.collectAsStateWithLifecycle()
    var removeId by rememberSaveable { mutableStateOf<String?>(null) }
    val free = stringResource(R.string.ai_free)
    val draftLabel = stringResource(R.string.chat_draft)
    val unsent = drafts.values.filter { it.unsent }.asReversed().map { item ->
        val text = item.question.text
        val preview = if (looksLikeKey(text)) "" else text.trim().lineSequence().first().take(64)
        Entry(item.id, preview.ifBlank { draftLabel }, item.context.label.ifBlank { free }, true)
    }
    val saved = threads.map { item ->
        val label = item.contextLabel.ifBlank { free }
        Entry(item.id, item.title, if (item.id in drafts) "$draftLabel · $label" else label, false)
    }
    BackHandler(onBack = close)
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { PageTitle(stringResource(R.string.ai_history), back = close) }
        if (saved.isEmpty() && unsent.isEmpty()) item { Caption(stringResource(R.string.ai_empty)) }
        if (unsent.isNotEmpty()) {
            item { Caption(stringResource(R.string.chat_drafts_note)) }
            items(unsent, key = { it.id }) { item ->
                HistoryRow(item, busy, removeId, { removeId = item.id }) { tutor.openDraft(item.id); close() }
            }
            if (saved.isNotEmpty()) item { SectionLabel(stringResource(R.string.chat_saved)) }
        }
        items(saved, key = { it.id }) { item ->
            HistoryRow(item, busy, removeId, { removeId = item.id }) { tutor.openThread(item.id); close() }
        }
    }
    removeId?.let { id ->
        val entry = unsent.find { it.id == id } ?: saved.find { it.id == id } ?: return@let
        val title = if (entry.unsent) R.string.chat_delete_draft else R.string.ai_delete
        WordNestSheet(stringResource(title), LocalGlass.current, { removeId = null }) {
            Text(entry.title, style = MaterialTheme.typography.titleMedium)
            Caption(entry.detail)
            if (!entry.unsent) Text(stringResource(R.string.ai_delete_note))
            StudyButton(stringResource(R.string.remove), {
                if (entry.unsent) tutor.deleteDraft(id) else tutor.deleteThread(id)
                removeId = null
            }, Modifier.fillMaxWidth(), enabled = !busy, destructive = true)
        }
    }
}

@Composable
private fun HistoryRow(entry: Entry, busy: Boolean, removeId: String?, remove: () -> Unit, open: () -> Unit) {
    Tile(inset = 0.dp) {
        Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            ActionRow(entry.title, open, Modifier.weight(1f), detail = entry.detail, enabled = !busy)
            val delete = remember { FocusRequester() }
            RestoreSheetFocus(removeId == entry.id, delete)
            val label = if (entry.unsent) R.string.chat_delete_draft else R.string.ai_delete
            SymbolButton(Glyph.Delete, stringResource(label), remove, Modifier.focusRequester(delete),
                enabled = !busy, solid = false)
        }
    }
}
