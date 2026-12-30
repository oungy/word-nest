package io.github.oungy.wordnest.ui.chat

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.core.net.toUri
import io.github.oungy.wordnest.R
import io.github.oungy.wordnest.data.local.study.Exchange
import io.github.oungy.wordnest.data.local.study.webEvidence
import io.github.oungy.wordnest.domain.chat.Citation
import io.github.oungy.wordnest.domain.chat.SearchOutcome
import io.github.oungy.wordnest.domain.chat.publicWebUrl
import io.github.oungy.wordnest.ui.components.Caption
import io.github.oungy.wordnest.ui.components.Glyph
import io.github.oungy.wordnest.ui.components.Notice
import io.github.oungy.wordnest.ui.components.RestoreSheetFocus
import io.github.oungy.wordnest.ui.components.StudyButton
import io.github.oungy.wordnest.ui.components.WordNestSheet
import io.github.oungy.wordnest.ui.theme.LocalGlass
import java.net.URI

// Source numbers are display-only. Never insert them into stored text or later prompts.
@Composable
internal fun AnswerWithSources(message: Exchange) {
    val evidence = remember(message) { message.webEvidence() }
    if (evidence == null || evidence.outcome != SearchOutcome.Cited || evidence.citations.isEmpty()) {
        if (message.answer.isNotEmpty()) SelectionContainer { Text(message.answer) }
        if (evidence != null) Caption(stringResource(when (evidence.outcome) {
            SearchOutcome.Unused -> R.string.web_unused
            SearchOutcome.Cited, SearchOutcome.NoSources -> R.string.web_none
            SearchOutcome.Failed -> R.string.web_failed
            SearchOutcome.Interrupted -> R.string.web_interrupted
        }))
        return
    }

    val ordered = remember(evidence) { evidence.citations.sortedBy { it.end } }
    val sources = remember(ordered) { ordered.groupBy { it.url }.values.toList() }
    val colors = MaterialTheme.colorScheme
    var selected by remember(message.id) { mutableStateOf<Int?>(null) }
    val focus = remember { FocusRequester() }
    // Focusing "All sources" for an inline citation would scroll a long answer to its end.
    // Only restore keyboard focus when the corresponding link itself had focus.
    RestoreSheetFocus(selected == 0, focus)
    val links = remember { FocusRequester() }
    var returnToLink by remember { mutableStateOf(false) }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(selected, windowFocused) {
        if (selected == null && returnToLink && windowFocused) {
            links.restoreFocusedChild()
            returnToLink = false
        }
    }
    val answer = remember(message, colors) {
        val style = TextLinkStyles(
            style = SpanStyle(color = colors.primary, fontWeight = FontWeight.SemiBold),
            focusedStyle = SpanStyle(background = colors.primaryContainer, textDecoration = TextDecoration.Underline),
        )
        buildAnnotatedString {
            var offset = 0
            for ((end, refs) in ordered.groupBy { it.end }) {
                append(message.answer.substring(offset, end))
                for (ref in refs.distinctBy { it.url }) {
                    val number = sources.indexOfFirst { it.first().url == ref.url } + 1
                    val start = length
                    append("\u00a0[$number]")
                    addLink(LinkAnnotation.Clickable(number.toString(), style) {
                        returnToLink = links.saveFocusedChild()
                        selected = number
                    }, start, length)
                }
                offset = end
            }
            append(message.answer.substring(offset))
        }
    }
    SelectionContainer(Modifier.focusRequester(links).focusGroup()) { Text(answer) }
    // A full-size target provides an alternative to hitting a small inline link.
    StudyButton(stringResource(R.string.web_sources, sources.size), { selected = 0 },
        Modifier.fillMaxWidth().focusRequester(focus), primary = false, icon = Glyph.Read)
    val number = selected ?: return
    WordNestSheet(stringResource(R.string.web_source_list), LocalGlass.current, { selected = null }) {
        Caption(stringResource(R.string.web_note))
        sources.forEachIndexed { index, refs ->
            if (number == 0 || number == index + 1) {
                HorizontalDivider(color = colors.outlineVariant)
                SourceDetails(index + 1, refs, message.answer)
            }
        }
    }
}

@Composable
private fun SourceDetails(number: Int, citations: List<Citation>, answer: String) {
    val ref = citations.first()
    val context = LocalContext.current
    var failed by remember(ref.url) { mutableStateOf(false) }
    val host = URI(ref.url).host.lowercase()
    val date = ref.date?.let { " · $it" }.orEmpty()
    Text(stringResource(R.string.web_ref, number) + " · " + host + date,
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    if (ref.title.isNotBlank() && ref.title != host) {
        Text(ref.title, style = MaterialTheme.typography.titleMedium)
    }
    Caption(stringResource(R.string.web_quote))
    for (range in citations) {
        SelectionContainer { Text(answer.substring(range.start, range.end)) }
    }
    SelectionContainer { Caption(ref.url) }
    if (failed) Notice(stringResource(R.string.web_open_error), true)
    StudyButton(stringResource(R.string.web_open), { failed = !openSource(context, ref.url) },
        Modifier.fillMaxWidth(), icon = Glyph.Arrow)
}

internal fun openSource(context: Context, url: String): Boolean {
    if (!publicWebUrl(url)) return false
    val intent = Intent(Intent.ACTION_VIEW, url.toUri()).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
