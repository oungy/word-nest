package io.github.oungy.wordnest.ui.learning

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import io.github.oungy.wordnest.R
import io.github.oungy.wordnest.data.local.study.StudyDashboard
import io.github.oungy.wordnest.ui.components.*
import io.github.oungy.wordnest.ui.theme.ControlShape
import io.github.oungy.wordnest.ui.theme.LocalGlass
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle

@Composable
internal fun tomorrowLabel(count: Int) = stringResource(R.string.review_forecast, count)

@Composable
internal fun ReviewPanel(
    dashboard: StudyDashboard, modifier: Modifier, enabled: Boolean, start: () -> Unit,
) {
    val due = dashboard.dueCount
    val reviewed = dashboard.reviewedToday
    val overdue = dashboard.overdueCount
    val done = due == 0 && dashboard.hasReviewSchedule
    val status = when {
        due == 0 && !done -> stringResource(R.string.no_reviews_due)
        reviewed > 0 -> stringResource(R.string.now_reviewed, reviewed)
        done -> stringResource(R.string.end_review)
        else -> null
    }
    val late = if (overdue > 0) stringResource(R.string.review_overdue, overdue) else null
    Tile(inset = 0.dp, gap = 0.dp) {
        ActionRow(
            title = stringResource(R.string.review_title),
            onClick = start, modifier = if (due > 0) modifier else Modifier,
            icon = if (done) Glyph.Check else Glyph.Review,
            detail = listOfNotNull(status, late).joinToString(" · "),
            value = if (due > 0) pluralStringResource(R.plurals.reviews_due, due, due) else null,
            enabled = due > 0 && enabled,
        )
        if (dashboard.hasReviewSchedule) {
            Line()
            ScheduleLink(dashboard, if (done) modifier else Modifier)
        }
    }
}

@Composable
private fun ScheduleLink(dashboard: StudyDashboard, modifier: Modifier) {
    var open by rememberSaveable { mutableStateOf(false) }
    val requester = remember { FocusRequester() }
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val title = stringResource(R.string.review_schedule)
    val colors = MaterialTheme.colorScheme
    RestoreSheetFocus(open, requester)
    TextButton(
        onClick = { open = true }, interactionSource = source, shape = ControlShape,
        modifier = modifier.focusRequester(requester).fillMaxWidth().heightIn(min = 48.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        border = if (focused) BorderStroke(2.dp, colors.primary) else null,
    ) {
        FlowRow(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Caption(tomorrowLabel(dashboard.tomorrowCount), Modifier.padding(end = 8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.width(6.dp))
                Mark(Glyph.Next, 15.dp, colors.primary)
            }
        }
    }
    if (open) {
        WordNestSheet(title, LocalGlass.current, { open = false }) {
            Text(stringResource(R.string.review_week), style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() })
            Forecast(dashboard)
            Caption(stringResource(R.string.review_forecast_note))
            if (dashboard.drills.completed > 0 || dashboard.drills.remembered > 0) {
                HorizontalDivider(color = colors.outlineVariant)
                Text(stringResource(R.string.drills_recap_title), style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() })
                if (dashboard.drills.completed > 0) Caption(stringResource(
                    R.string.drills_count, dashboard.drills.completed))
                if (dashboard.drills.remembered > 0) Caption(stringResource(
                    R.string.drills_remembered, dashboard.drills.remembered))
                for (item in dashboard.recap) {
                    Text(item.spelling, style = MaterialTheme.typography.titleMedium)
                    DrillProgress(item.recognized, item.recalled, item.reviewed)
                }
                if (dashboard.recap.isNotEmpty()) Caption(stringResource(R.string.drills_explain))
            }
            HorizontalDivider(color = colors.outlineVariant)
            Text(stringResource(R.string.review_recall_title), style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() })
            Caption(stringResource(R.string.review_recall))
            Caption(stringResource(R.string.review_timing))
            Caption(stringResource(R.string.review_order))
        }
    }
}

@Composable
private fun Forecast(dashboard: StudyDashboard) {
    val locale = LocalConfiguration.current.locales[0]
    val format = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    val peak = dashboard.upcoming.max()
    // Switch to rows before large counts or scaled text can crowd adjacent dates.
    val stacked = tightLayout() || peak >= 1000
    @Composable
    fun Day(index: Int, modifier: Modifier) {
        val count = dashboard.upcoming[index]
        val date = dashboard.day.plusDays(index + 1L)
        val weekday = date.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)
        val name = if (index == 0) stringResource(R.string.review_tomorrow) else weekday
        val label = pluralStringResource(R.plurals.review_day_count, count, "$name · ${date.format(format)}", count)
        val colors = MaterialTheme.colorScheme
        val ink = if (index == 0) colors.primary else colors.onSurfaceVariant
        val bar = if (index == 0) colors.primary else colors.primary.copy(alpha = .55f)
        val ratio = count.toFloat() / peak.coerceAtLeast(1)
        val item = modifier.clearAndSetSemantics { contentDescription = label }
        if (stacked) {
            Row(item.heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(name, Modifier.weight(1.6f), style = MaterialTheme.typography.bodyMedium, color = ink)
                Box(Modifier.weight(1f).height(6.dp).background(colors.surfaceVariant, CircleShape)) {
                    if (count > 0) Box(Modifier.fillMaxWidth(ratio).fillMaxHeight().background(bar, CircleShape))
                }
                Text(count.toString(), style = MaterialTheme.typography.titleSmall, color = ink)
            }
        } else {
            Column(item, horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(count.toString(), style = MaterialTheme.typography.titleSmall, color = ink)
                Box(Modifier.height(if (peak > 0) 54.dp else 6.dp), contentAlignment = Alignment.BottomCenter) {
                    Box(Modifier.width(16.dp).height((4f + 50f * ratio).dp)
                        .background(if (count > 0) bar else colors.surfaceVariant, CircleShape))
                }
                Text(if (locale.language == "zh") name else weekday,
                    style = MaterialTheme.typography.bodySmall, color = ink)
            }
        }
    }
    if (stacked) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (index in dashboard.upcoming.indices) Day(index, Modifier.fillMaxWidth())
    } else Row(Modifier.fillMaxWidth()) {
        for (index in dashboard.upcoming.indices) Day(index, Modifier.weight(1f))
    }
}
