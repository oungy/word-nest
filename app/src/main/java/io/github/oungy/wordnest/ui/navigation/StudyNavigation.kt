package io.github.oungy.wordnest.ui.navigation

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import io.github.oungy.wordnest.R
import io.github.oungy.wordnest.ui.components.Glyph
import io.github.oungy.wordnest.ui.components.Mark
import io.github.oungy.wordnest.ui.components.keyboardFocus
import io.github.oungy.wordnest.ui.components.pressFeedback
import io.github.oungy.wordnest.ui.theme.LocalGlass

internal enum class Destination(@get:StringRes val title: Int, val icon: Glyph) {
    Today(R.string.today, Glyph.Today),
    Library(R.string.library_title, Glyph.Books),
    Reading(R.string.reading, Glyph.Read),
    Tutor(R.string.tutor, Glyph.Ai),
}

@Composable
internal fun StudyNavigation(
    selected: Destination, targets: Map<Destination, FocusRequester>, enabled: Boolean,
    generating: Boolean, position: () -> Float, open: (Destination) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val text = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp, lineHeight = 16.sp,
        fontWeight = FontWeight.Bold, letterSpacing = 0.sp)
    val measure = rememberTextMeasurer()
    val titles = Destination.entries.map { stringResource(it.title) }
    val short = listOf(R.string.nav_today, R.string.nav_books, R.string.nav_read, R.string.nav_tutor)
        .map { stringResource(it) }
    Surface(
        modifier = Modifier.widthIn(max = 460.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 7.dp),
        shape = RoundedCornerShape(32.dp),
        color = colors.surfaceContainerHigh.copy(alpha = if (LocalGlass.current) .92f else 1f),
        border = BorderStroke(.6.dp, colors.outlineVariant),
        shadowElevation = 5.dp,
    ) {
        BoxWithConstraints(Modifier.padding(5.dp)) {
            val available = with(LocalDensity.current) { (maxWidth / titles.size - 7.dp).toPx() }
            val labels = listOf(titles, short).firstOrNull { options ->
                options.all { measure.measure(it, text, softWrap = false).size.width <= available }
            }
            Row(Modifier.selectableGroup().drawBehind {
                val slot = size.width / titles.size
                val inset = 1.dp.toPx()
                val index = if (layoutDirection == LayoutDirection.Rtl) titles.lastIndex - position() else position()
                drawRoundRect(colors.primaryContainer, Offset(slot * index + inset, 0f),
                    Size((slot - 2 * inset).coerceAtLeast(0f), size.height), CornerRadius(size.height / 2))
            }) {
                Destination.entries.forEach { tab ->
                    val active = selected == tab
                    val ink = if (active) colors.primary else colors.onSurfaceVariant
                    var focused by remember { mutableStateOf(false) }
                    val shape = RoundedCornerShape(27.dp)
                    val source = remember { MutableInteractionSource() }
                    val label = labels?.get(tab.ordinal)
                    val inProgress = generating && tab == Destination.Reading && !active
                    val status = if (inProgress) stringResource(R.string.reading_wait) else null
                    Column(
                        Modifier.weight(1f).heightIn(min = if (label == null) 48.dp else 54.dp)
                            .focusProperties { canFocus = enabled }
                            .focusRequester(targets.getValue(tab)).onFocusChanged { focused = it.isFocused }
                            .pressFeedback(source, .95f).clip(shape)
                            .then(if (keyboardFocus(focused)) Modifier.border(2.dp, colors.primary, shape) else Modifier)
                            .selectable(active, source, ripple(), enabled = enabled, role = Role.Tab, onClick = { open(tab) })
                            .semantics {
                                if (labels !== titles) contentDescription = titles[tab.ordinal]
                                if (status != null) stateDescription = status
                            }
                            .padding(vertical = 5.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box {
                            Mark(tab.icon, 22.dp, ink)
                            if (inProgress) CircularProgressIndicator(
                                Modifier.align(Alignment.TopEnd).offset(x = 14.dp).size(12.dp).clearAndSetSemantics {},
                                strokeWidth = 2.dp,
                            )
                        }
                        if (label != null) Text(label, color = ink, style = text, maxLines = 1,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
                    }
                }
            }
        }
    }
}
