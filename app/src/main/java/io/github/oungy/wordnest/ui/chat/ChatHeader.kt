package io.github.oungy.wordnest.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import io.github.oungy.wordnest.R
import io.github.oungy.wordnest.data.security.ServiceConfig
import io.github.oungy.wordnest.domain.chat.Effort
import io.github.oungy.wordnest.ui.components.*
import io.github.oungy.wordnest.ui.theme.ControlShape
import io.github.oungy.wordnest.ui.theme.LocalGlass

// The stored ID is used for requests and historical answers. Only the header abbreviates it.
@Composable
internal fun modelLabel(config: ServiceConfig, compact: Boolean): String {
    if (!config.ready && config.hasKey) return stringResource(R.string.effort_choose_model)
    if (!config.ready) return stringResource(if (compact) R.string.chat_model_setup_short else R.string.chat_model_setup)
    return when (config.model) {
        "deepseek-flash" -> "Flash"
        "deepseek-v4-flash" -> "V4 Flash"
        "deepseek-v4-pro" -> "V4 Pro"
        "deepseek-chat" -> "Chat"
        "deepseek-reasoner" -> "Reasoner"
        else -> stringResource(R.string.chat_model_view)
    }
}

@Composable
private fun ModelSummary(
    model: String, effort: Effort?, canChoose: Boolean, busy: Boolean, compact: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium
    val label = effort?.label()
    val measure = rememberTextMeasurer()
    val spacing = with(LocalDensity.current) { 32.dp.roundToPx() }
    BoxWithConstraints {
        // Keep the model and the effort intact, even with large text. A second line
        // does not need a separator. Neither the model nor the selected effort is truncated.
        val stacked = label != null && measure.measure(model, style).size.width +
            measure.measure(label, style).size.width + spacing > constraints.maxWidth
        FlowRow(
            maxItemsInEachRow = if (stacked) 1 else 3,
            itemVerticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (label != null) {
                Text(model, color = colors.onSurfaceVariant, style = style)
                if (!stacked) Box(Modifier.size(3.dp).background(colors.onSurfaceVariant, CircleShape))
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(label ?: model, Modifier.weight(1f, fill = false), style = style,
                    color = if (label == null || effort == Effort.Quick || busy) colors.onSurfaceVariant else colors.primary)
                if (canChoose) Box(Modifier.rotate(90f)) {
                    Mark(Glyph.Next, 15.dp, if (busy) colors.outline else colors.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
internal fun ChatHeader(
    state: TutorState, tutor: TutorController, back: (() -> Unit)?, history: () -> Unit,
    historyFocus: FocusRequester, onSetup: () -> Unit, shortWindow: Boolean,
) {
    val config = state.service
    val compact = tightLayout()
    val colors = MaterialTheme.colorScheme
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val input = LocalInputModeManager.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val canChoose = config.hasKey
    val backFocus = remember { FocusRequester() }
    var entered by rememberSaveable { mutableStateOf(false) }
    val modelFocus = remember { FocusRequester() }
    val modelPress = remember { MutableInteractionSource() }
    val settingsFocus = remember { FocusRequester() }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var returnToModel by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var focused by remember { mutableStateOf(false) }
    fun closeInput() {
        keyboard?.hide()
        focus.clearFocus()
    }
    fun setup(fromModel: Boolean) {
        closeInput()
        returnToModel = fromModel
        onSetup()
    }
    var stopBeforeExit by remember { mutableStateOf(false) }
    var leaving by rememberSaveable { mutableStateOf(false) }
    fun leave() {
        closeInput()
        when (tutor.state.value.operation) {
            Operation.Chat -> stopBeforeExit = true
            null -> back?.invoke()
            else -> leaving = true
        }
    }
    BackHandler(enabled = back != null, onBack = ::leave)
    RestoreSheetFocus(stopBeforeExit, backFocus)
    LaunchedEffect(leaving, state.busy) {
        if (!state.busy) {
            stopBeforeExit = false
            if (leaving) {
                leaving = false
                back?.invoke()
            }
        }
    }
    if (stopBeforeExit) {
        WordNestSheet(stringResource(R.string.chat_stop_leave), LocalGlass.current, { stopBeforeExit = false }) {
            Caption(stringResource(R.string.chat_stop_leave_note))
            StudyButton(stringResource(R.string.chat_keep_waiting), { stopBeforeExit = false }, Modifier.fillMaxWidth())
            StudyButton(stringResource(R.string.chat_stop_confirm), {
                stopBeforeExit = false
                leaving = true
                if (tutor.state.value.operation == Operation.Chat) tutor.cancel()
            }, Modifier.fillMaxWidth(), primary = false)
        }
    }
    // Older devices with a physical keyboard can transfer focus from the source
    // page to the editor. Start on Back so opening a word never starts typing.
    LaunchedEffect(Unit) {
        if (!entered && back != null && input.inputMode == InputMode.Keyboard) backFocus.requestFocus()
        entered = true
    }
    LaunchedEffect(choosing, state.busy, windowFocused) {
        if (!choosing && !state.busy && windowFocused) {
            val model = returnToModel ?: return@LaunchedEffect
            (if (model) modelFocus else settingsFocus).requestFocus()
            returnToModel = null
        }
    }

    val vertical = when {
        shortWindow -> 0.dp
        compact -> 5.dp
        else -> 10.dp
    }
    Row(Modifier.fillMaxWidth().padding(vertical = vertical),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (back != null) SymbolButton(Glyph.Back, stringResource(R.string.go_back), ::leave,
            Modifier.focusRequester(backFocus), enabled = !leaving)
        val label = stringResource(when {
            config.ready -> R.string.effort_title
            canChoose -> R.string.effort_choose_model
            else -> R.string.chat_model_setup
        })
        FlowRow(
            Modifier.weight(1f).heightIn(min = 48.dp).focusRequester(modelFocus)
                .onFocusChanged { focused = it.isFocused }.pressFeedback(modelPress, .987f).clip(ControlShape)
                .then(if (keyboardFocus(focused)) Modifier.border(2.dp, colors.primary, ControlShape) else Modifier)
                .clickable(enabled = !state.busy, role = Role.Button, onClickLabel = label,
                    interactionSource = modelPress, indication = ripple()) {
                    if (!canChoose) setup(true) else {
                        closeInput()
                        choosing = true
                    }
                }
                .padding(horizontal = 5.dp, vertical = if (shortWindow) 0.dp else 3.dp),
            maxItemsInEachRow = if (shortWindow) 2 else 1,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(stringResource(R.string.tutor), Modifier.semantics { heading() },
                style = when {
                    compact || shortWindow -> MaterialTheme.typography.titleLarge
                    back != null -> MaterialTheme.typography.headlineSmall
                    else -> MaterialTheme.typography.displaySmall
                })
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically) {
                ModelSummary(
                    modelLabel(config, compact), if (config.ready) state.activeEffort ?: state.effort else null,
                    canChoose, state.busy, compact,
                )
                if (state.allowSearch || state.activeSearch) {
                    Text(stringResource(R.string.web_flag), style = MaterialTheme.typography.labelMedium,
                        color = colors.primary, modifier = Modifier.background(colors.primaryContainer, CircleShape)
                            .padding(horizontal = 8.dp, vertical = 3.dp))
                }
            }
        }
        if (back == null || !compact) SymbolButton(Glyph.Add, stringResource(R.string.ai_new),
            { closeInput(); tutor.newConversation() }, enabled = !state.busy)
        SymbolButton(Glyph.Review, stringResource(R.string.ai_history), { closeInput(); history() },
            Modifier.focusRequester(historyFocus), enabled = !state.busy)
        if (compact || (back != null && with(LocalDensity.current) {
                LocalWindowInfo.current.containerSize.width.toDp() < 420.dp
            })) {
            SymbolButton(Glyph.Tune, stringResource(R.string.service_config), { setup(false) },
                Modifier.focusRequester(settingsFocus))
        } else {
            val settingsLabel = stringResource(R.string.service_config)
            val setupPress = remember { MutableInteractionSource() }
            var setupFocused by remember { mutableStateOf(false) }
            Row(
                Modifier.heightIn(min = 48.dp).focusRequester(settingsFocus)
                    .onFocusChanged { setupFocused = it.isFocused }.pressFeedback(setupPress).clip(CircleShape)
                    .background(colors.surfaceContainer)
                    .then(if (keyboardFocus(setupFocused)) Modifier.border(2.dp, colors.primary, CircleShape) else Modifier)
                    .clickable(role = Role.Button, interactionSource = setupPress, indication = ripple()) { setup(false) }
                    .semantics { contentDescription = settingsLabel }
                    .padding(horizontal = 11.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Mark(Glyph.Tune, 18.dp, colors.onSurfaceVariant)
                Text("DeepSeek", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
    if (choosing && canChoose) {
        val dismiss = {
            choosing = false
            returnToModel = true
        }
        if (config.ready) {
            EffortSheet(state, tutor::allowSearch, tutor::selectEffort, tutor::choose, dismiss)
        } else {
            ModelSheet(config, state.busy, tutor::choose, dismiss)
        }
    }
}
