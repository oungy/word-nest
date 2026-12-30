package io.github.oungy.wordnest.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.oungy.wordnest.ui.theme.ControlShape

@Composable
internal fun <T> ShelfTabs(options: List<T>, selected: T, label: @Composable (T) -> String, change: (T) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().selectableGroup().background(colors.surfaceContainer, ControlShape).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (option in options) {
            val active = option == selected
            val source = remember { MutableInteractionSource() }
            val background by animateColorAsState(if (active) colors.surface else colors.surfaceContainer,
                tween(160), label = "shelfTab")
            var focused by remember { mutableStateOf(false) }
            val shape = RoundedCornerShape(14.dp)
            Box(Modifier.weight(1f).heightIn(min = 48.dp).pressFeedback(source).clip(shape)
                .background(background)
                .onFocusChanged { focused = it.isFocused }
                .then(if (keyboardFocus(focused)) Modifier.border(2.dp, colors.primary, shape) else Modifier)
                .selectable(active, source, ripple(), role = Role.Tab, onClick = { change(option) })
                .padding(horizontal = 6.dp, vertical = 5.dp), contentAlignment = Alignment.Center) {
                Text(label(option), textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (active) colors.primary else colors.onSurfaceVariant)
            }
        }
    }
}
