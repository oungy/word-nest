package io.github.oungy.wordnest.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import io.github.oungy.wordnest.R
import io.github.oungy.wordnest.data.security.ServiceConfig
import io.github.oungy.wordnest.domain.chat.Effort
import io.github.oungy.wordnest.domain.chat.WEB_MODEL
import io.github.oungy.wordnest.ui.components.*
import io.github.oungy.wordnest.ui.theme.LocalGlass
import kotlinx.coroutines.launch

@Composable
internal fun Effort.label(): String = stringResource(when (this) {
    Effort.Quick -> R.string.effort_quick
    Effort.Low -> R.string.effort_low
    Effort.High -> R.string.effort_high
    Effort.Max -> R.string.effort_max
})

private fun Effort.hint(): Int = when (this) {
    Effort.Quick -> R.string.effort_quick_hint
    Effort.Low -> R.string.effort_low_hint
    Effort.High -> R.string.effort_high_hint
    Effort.Max -> R.string.effort_max_hint
}

@Composable
internal fun EffortSheet(
    state: TutorState, allowSearch: (Boolean) -> Unit,
    select: (Effort) -> Unit, choose: (String) -> Unit, dismiss: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    val config = state.service
    val busy = state.busy
    val quickOnly = config.supported.size == 1
    val selected = state.effort
    val modelFocus = remember { FocusRequester() }
    val models = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    WordNestSheet(stringResource(R.string.effort_title), LocalGlass.current, dismiss,
        onExpanded = { if (!busy) focus.requestFocus() }) {
        ActionRow(stringResource(R.string.tutor_switch_model), {
            modelFocus.requestFocus()
            scope.launch { models.bringIntoView() }
        }, Modifier.focusRequester(focus), detail = config.model,
            icon = Glyph.Tune, enabled = !busy)
        if (state.supportsSearch) {
            ChoiceRow(
                title = stringResource(R.string.web_once), selected = state.allowSearch, multiple = true,
                description = stringResource(R.string.web_explain), enabled = !busy,
                onSelect = {
                    allowSearch(!state.allowSearch)
                    dismiss()
                },
            )
        } else Caption(stringResource(if (WEB_MODEL in config.choices) R.string.web_model_only else R.string.chat_search_missing))
        if (state.preferred != selected) {
            Caption(stringResource(R.string.effort_fallback, state.preferred.label()))
        } else Caption(stringResource(if (quickOnly) R.string.effort_quick_only else R.string.effort_next))
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (option in Effort.entries) {
                val available = option in config.supported
                if (quickOnly && !available) continue
                val current = option == selected
                ChoiceRow(
                    title = option.label(), selected = current, onSelect = {
                        if (state.preferred != option) select(option)
                        dismiss()
                    },
                    description = stringResource(if (available) option.hint() else R.string.effort_unavailable),
                    enabled = available && !busy,
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        SectionLabel(stringResource(R.string.service_model))
        Caption(stringResource(R.string.effort_model_note))
        ModelChoices(config, busy, choose, dismiss, modelFocus, models)
    }
}

// Settings and recovery from a missing model offer only the shared model picker.
@Composable
internal fun ModelSheet(
    config: ServiceConfig, busy: Boolean, choose: (String) -> Unit, dismiss: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    val title = if (tightLayout()) R.string.chat_model_title else R.string.service_model
    WordNestSheet(stringResource(title), LocalGlass.current, dismiss, onExpanded = {
        if (!busy && config.choices.isNotEmpty()) focus.requestFocus()
    }) {
        if (!config.ready) Caption(stringResource(R.string.chat_select_model))
        Caption(stringResource(R.string.service_model_note))
        ModelChoices(config, busy, choose, dismiss, focus)
    }
}

@Composable
private fun ModelChoices(
    config: ServiceConfig, busy: Boolean, choose: (String) -> Unit, dismiss: () -> Unit,
    initialFocus: FocusRequester? = null, bringIntoView: BringIntoViewRequester? = null,
) {
    val type = MaterialTheme.typography
    val style = if (tightLayout()) type.bodyMedium.copy(fontWeight = FontWeight.Medium) else type.titleSmall
    val target = if (config.ready) config.model else config.choices.firstOrNull()
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (model in config.choices) {
            val current = model == config.model
            ChoiceRow(
                title = model, selected = current, onSelect = {
                    if (!current) choose(model)
                    dismiss()
                },
                modifier = when {
                    initialFocus == null || target != model -> Modifier
                    bringIntoView != null -> Modifier.focusRequester(initialFocus).bringIntoViewRequester(bringIntoView)
                    else -> Modifier.focusRequester(initialFocus)
                },
                description = when (model) {
                    WEB_MODEL -> stringResource(R.string.chat_search_available)
                    "deepseek-v4-flash" -> stringResource(R.string.chat_search_unavailable)
                    else -> null
                },
                enabled = !busy, titleStyle = style.copy(lineBreak = LineBreak.Heading),
            )
        }
    }
}
