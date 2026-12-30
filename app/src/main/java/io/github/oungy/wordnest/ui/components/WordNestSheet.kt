package io.github.oungy.wordnest.ui.components

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.oungy.wordnest.R
import io.github.oungy.wordnest.ui.theme.SheetShape
import kotlinx.coroutines.flow.first

internal val LocalSheetVisibility = staticCompositionLocalOf<(Boolean) -> Unit> { {} }

@Composable
internal fun RestoreSheetFocus(open: Boolean, requester: FocusRequester) {
    var returning by remember { mutableStateOf(false) }
    val window = LocalWindowInfo.current.isWindowFocused
    val mode = LocalInputModeManager.current
    LaunchedEffect(open, window) {
        if (open) returning = true
        else if (returning && window) {
            if (mode.inputMode == InputMode.Keyboard) requester.requestFocus()
            returning = false
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WordNestSheet(
    title: String,
    useGlass: Boolean,
    onDismiss: () -> Unit,
    onExpanded: suspend () -> Unit = {},
    headerAction: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val visibility = LocalSheetVisibility.current
    DisposableEffect(Unit) {
        visibility(true)
        onDispose { visibility(false) }
    }
    val sheetFocus = remember { FocusRequester() }
    val colors = MaterialTheme.colorScheme
    val keyboard = LocalSoftwareKeyboardController.current
    val expanded by rememberUpdatedState(onExpanded)
    val dismiss = {
        keyboard?.hide()
        onDismiss()
    }
    // Modal windows install their own Android locals. Keep the app's language override
    // inside the sheet, including dynamically composed rows and validation messages.
    val localized = LocalContext.current
    val configuration = LocalConfiguration.current
    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = sheetState,
        shape = SheetShape,
        containerColor = colors.surfaceContainerHigh.copy(alpha = if (useGlass) 0.96f else 1f),
        contentColor = colors.onSurface,
        scrimColor = Color.Black.copy(alpha = if (useGlass) .32f else .42f),
        dragHandle = {
            androidx.compose.foundation.layout.Box(Modifier.padding(vertical = 10.dp)
                .width(34.dp).height(4.dp).background(colors.outline.copy(alpha = .52f), CircleShape))
        },
    ) {
        CompositionLocalProvider(LocalContext provides localized, LocalConfiguration provides configuration) {
            val inputMode = LocalInputModeManager.current
            // Handle Escape as soon as the dialog is attached, even during the opening animation.
            LaunchedEffect(sheetState) {
                sheetFocus.requestFocus()
                snapshotFlow { sheetState.currentValue }.first { it == SheetValue.Expanded }
                expanded()
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .onPreviewKeyEvent {
                        if (it.type == KeyEventType.KeyDown && it.key == Key.Escape) {
                            inputMode.requestInputMode(InputMode.Keyboard)
                            dismiss()
                            true
                        } else {
                            false
                        }
                    }
                    .focusRequester(sheetFocus)
                    .focusable()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    .padding(horizontal = 20.dp),
            ) {
                val scroll = rememberScrollState()
                val scrolled by remember { derivedStateOf { scroll.value > 0 } }
                var clipped by remember(title) { mutableStateOf(false) }
                // Anchor close and the optional contextual action. If a large title is
                // abbreviated, keep its full text with the scrollable confirmation.
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val short = maxHeight < 340.dp
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = title, maxLines = if (short) 1 else 2, overflow = TextOverflow.Ellipsis,
                            onTextLayout = { clipped = it.hasVisualOverflow },
                            style = if (short || tightLayout()) MaterialTheme.typography.titleMedium
                                else MaterialTheme.typography.headlineSmall,
                            modifier = Modifier.weight(1f).semantics { heading() },
                        )
                        headerAction()
                        SymbolButton(Glyph.Close, stringResource(R.string.cancel), dismiss)
                    }
                }
                androidx.compose.material3.HorizontalDivider(thickness = .6.dp,
                    color = if (scrolled) colors.outlineVariant else Color.Transparent)
                Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(scroll)
                    .padding(top = 12.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (clipped) Text(title, style = MaterialTheme.typography.titleMedium)
                    content()
                }
            }
        }
    }
}
