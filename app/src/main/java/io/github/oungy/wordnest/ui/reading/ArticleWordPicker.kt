package io.github.oungy.wordnest.ui.reading

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.github.oungy.wordnest.R
import io.github.oungy.wordnest.domain.reading.articleWords
import io.github.oungy.wordnest.ui.components.*
import io.github.oungy.wordnest.ui.theme.ControlShape

// Keep the filter, scroll offset and trigger alive behind a definition, even when
// looking up an ordinary (non-highlighted) word with a keyboard or screen reader.
@Composable
internal fun ArticleWordPicker(body: String, showingDefinition: Boolean, close: () -> Unit, choose: (String) -> Unit) {
    val entries = remember(body) { articleWords(body) }
    var query by rememberSaveable { mutableStateOf("") }
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val visible = remember(query, entries) { entries.filter { it.contains(query.trim(), ignoreCase = true) } }
    val list = rememberLazyListState()
    fun search(value: String) {
        query = value.take(96)
        list.requestScrollToItem(0)
    }
    WordNestPicker(stringResource(R.string.article_lookup), close) {
        val keyboard = LocalSoftwareKeyboardController.current
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list) {
            item {
                OutlinedTextField(query, ::search, Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    label = { FieldLabel(stringResource(R.string.article_search), stringResource(R.string.short_search)) },
                    shape = ControlShape, singleLine = true, leadingIcon = { Mark(Glyph.Search) },
                    trailingIcon = if (query.isEmpty()) null else {
                        { SymbolButton(Glyph.Close, stringResource(R.string.clear_search), { search("") }, solid = false) }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }))
            }
            if (visible.isEmpty()) item { Caption(stringResource(R.string.library_no_matches)) }
            items(visible, key = { it }) { word ->
                val trigger = remember { FocusRequester() }
                RestoreSheetFocus(showingDefinition && chosen == word, trigger)
                ActionRow(word, {
                    keyboard?.hide()
                    chosen = word
                    choose(word)
                }, Modifier.focusRequester(trigger))
            }
        }
    }
}
