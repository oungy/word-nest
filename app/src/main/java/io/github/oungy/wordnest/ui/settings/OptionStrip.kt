package io.github.oungy.wordnest.ui.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import io.github.oungy.wordnest.data.local.settings.ThemeMode
import io.github.oungy.wordnest.ui.components.*
import io.github.oungy.wordnest.ui.theme.ControlShape
import io.github.oungy.wordnest.ui.theme.LocalOptions
import io.github.oungy.wordnest.ui.theme.palette

@Composable
internal fun <T> OptionStrip(
    items: List<T>, selected: T?, label: @Composable (T) -> String, onSelect: (T) -> Unit,
    preview: (@Composable (T) -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val labels = items.map { label(it) }
    val style = MaterialTheme.typography.labelLarge
    val measure = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
        val space = with(LocalDensity.current) {
            ((maxWidth - 8.dp * (items.size - 1)) / items.size - if (preview == null) 32.dp else 10.dp).toPx()
        }
        if (labels.any { measure.measure(it, style, softWrap = false).size.width > space }) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items.forEachIndexed { index, item ->
                    ChoiceRow(labels[index], item == selected, { onSelect(item) })
                }
            }
        } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items.forEachIndexed { index, item ->
                val source = remember { MutableInteractionSource() }
                var focused by remember { mutableStateOf(false) }
                val active = selected == item
                val ring = keyboardFocus(focused)
                val fill by animateColorAsState(if (active) colors.primaryContainer else colors.surfaceContainerLow,
                    tween(140), label = "option")
                Column(
                    Modifier.weight(1f).heightIn(min = 48.dp).onFocusChanged { focused = it.isFocused }
                        .pressFeedback(source).clip(ControlShape).background(fill)
                        .border(if (ring) 2.dp else 1.dp,
                            if (active || ring) colors.primary else colors.outlineVariant, ControlShape)
                        .selectable(active, source, ripple(), role = Role.RadioButton, onClick = { onSelect(item) })
                        .padding(horizontal = 4.dp, vertical = 9.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                ) {
                    if (preview != null) Box(Modifier.fillMaxWidth().padding(horizontal = 5.dp)) {
                        preview(item)
                        if (active) Box(Modifier.align(Alignment.BottomEnd).offset(3.dp, 3.dp)
                            .background(colors.primary, CircleShape).padding(3.dp)) {
                            Mark(Glyph.Check, 13.dp, colors.onPrimary)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (active && preview == null) Mark(Glyph.Check, 16.dp, colors.primary)
                        Text(labels[index], color = if (active) colors.onPrimaryContainer else colors.onSurface, style = style)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ThemePreview(mode: ThemeMode) {
    val accent = LocalOptions.current.accent
    val light = palette(false, accent)
    val dark = palette(true, accent)
    val shape = RoundedCornerShape(10.dp)
    Canvas(Modifier.fillMaxWidth().height(56.dp).clip(shape)
        .border(.6.dp, MaterialTheme.colorScheme.outlineVariant, shape)) {
        val split = when (mode) {
            ThemeMode.Light -> size.width
            ThemeMode.Dark -> 0f
            ThemeMode.System -> size.width * .5f
        }
        for (ink in listOf(light, dark)) {
            clipRect(left = if (ink === dark) split else 0f, right = if (ink === dark) size.width else split) {
                drawRect(ink.surface)
                fun bar(y: Float, width: Float, height: Float, color: androidx.compose.ui.graphics.Color) {
                    drawRoundRect(color, Offset(size.width * .12f, size.height * y),
                        Size(size.width * width, size.height * height), CornerRadius(5.dp.toPx()))
                }
                bar(.18f, .41f, .10f, ink.onSurface)
                bar(.40f, .74f, .06f, ink.onSurfaceVariant.copy(alpha = .45f))
                bar(.50f, .63f, .06f, ink.onSurfaceVariant.copy(alpha = .45f))
                bar(.68f, .49f, .16f, ink.primary)
            }
        }
    }
}
