package io.github.oungy.wordnest.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.oungy.wordnest.R
import io.github.oungy.wordnest.data.local.study.DailyLimits
import io.github.oungy.wordnest.ui.theme.ControlShape

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DailyLimitSheet(
    limit: Int,
    canConfirm: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    var draft by rememberSaveable { mutableStateOf(limit.toString()) }
    fun currentGoal() = draft.takeIf { it.length <= 8 }?.toIntOrNull()?.takeIf { it in DailyLimits }
    val selected = currentGoal()
    val keyboard = LocalSoftwareKeyboardController.current
    val inputMode = LocalInputModeManager.current
    val brief = WindowInsets.isImeVisible && tightLayout()
    val inputFocus = remember { FocusRequester() }
    val confirm = {
        val value = currentGoal()
        if (value != null && canConfirm) {
            keyboard?.hide()
            onConfirm(value)
        }
    }
    WordNestPicker(
        title = stringResource(if (tightLayout()) R.string.today_goal else R.string.daily_goal),
        onDismiss = onDismiss,
        initialFocus = inputFocus.takeIf { inputMode.inputMode == InputMode.Keyboard },
        actions = {
            StudyButton(
                label = stringResource(R.string.save_daily_target),
                modifier = Modifier.fillMaxWidth(),
                enabled = selected != null && canConfirm,
                onClick = confirm,
            )
        },
    ) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
            OutlinedTextField(
                value = draft,
                // Keep one excess character so a long paste cannot save a valid prefix.
                onValueChange = { draft = it.take(9) },
                modifier = Modifier.fillMaxWidth().focusRequester(inputFocus),
                label = { FieldLabel(stringResource(R.string.daily_goal_input)) },
                supportingText = {
                    Text(stringResource(
                        when {
                            brief -> R.string.goal_range_short
                            selected == null -> R.string.daily_goal_range
                            else -> R.string.goal_hint
                        },
                        DailyLimits.first, DailyLimits.last,
                    ))
                },
                shape = ControlShape,
                singleLine = true,
                isError = selected == null && draft.isNotEmpty(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { confirm() }),
            )
        }
    }
}
