package io.github.oungy.wordnest.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ripple

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import io.github.oungy.wordnest.ui.theme.ControlShape

@Composable
internal fun ChoiceRow(
    title: String,
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    enabled: Boolean = true,
    multiple: Boolean = false,
    titleStyle: TextStyle = MaterialTheme.typography.titleSmall,
    leading: @Composable (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    val highlight by animateColorAsState(
        if (selected) colors.primaryContainer else colors.surfaceContainerHigh.copy(alpha = 0f),
        tween(145), label = "selection",
    )
    val focusRing = keyboardFocus(focused)
    val titleColor = when {
        !enabled -> colors.onSurfaceVariant
        selected -> colors.onPrimaryContainer
        else -> colors.onSurface
    }
    val choice = if (multiple) {
        Modifier.toggleable(
            value = selected, enabled = enabled, role = Role.Checkbox, onValueChange = { onSelect() },
            interactionSource = source, indication = ripple(),
        )
    } else {
        Modifier.selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect,
            interactionSource = source, indication = ripple())
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .pressFeedback(source, .987f).clip(ControlShape)
            .background(highlight)
            .onFocusChanged { focused = it.isFocused }
            .border(
                width = if (focusRing) 2.dp else .8.dp,
                color = when {
                    focusRing -> colors.primary
                    selected -> colors.primary.copy(alpha = .34f)
                    else -> colors.outlineVariant
                },
                shape = ControlShape,
            )
            .then(choice)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.invoke()
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = titleStyle, color = titleColor)
            if (description != null) {
                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                )
            }
        }
        if (multiple) {
            Checkbox(checked = selected, onCheckedChange = null, enabled = enabled)
        } else {
            RadioButton(selected = selected, onClick = null, enabled = enabled)
        }
    }
}
