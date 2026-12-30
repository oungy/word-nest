package io.github.oungy.wordnest.ui.learning

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.oungy.wordnest.R
import io.github.oungy.wordnest.data.local.study.StudyDashboard
import io.github.oungy.wordnest.ui.library.rememberBooks
import io.github.oungy.wordnest.ui.library.CurrentBooks
import io.github.oungy.wordnest.ui.components.*
import io.github.oungy.wordnest.ui.library.BookFan
import io.github.oungy.wordnest.ui.library.StudyBook
import io.github.oungy.wordnest.ui.theme.LocalOptions
import io.github.oungy.wordnest.ui.theme.PanelShape
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle

internal enum class TodayAction { Appearance, Books, Goal, Learn, Review, Drill, Practice, Reading }

@Composable
internal fun TodayScreen(
    modifier: Modifier,
    state: StudyUiState,
    focus: Map<TodayAction, FocusRequester>,
    onAction: (TodayAction) -> Unit,
    onReload: () -> Unit,
    canRead: Boolean,
) {
    val dashboard = state.dashboard
    val locale = LocalConfiguration.current.locales[0]
    val tight = tightLayout()
    val format = remember(locale, tight) {
        DateTimeFormatter.ofPattern(when {
            locale.language == "zh" -> "M月d日  EEEE"
            tight -> "EEE, MMM d"
            else -> "EEEE, MMMM d"
        }, locale)
    }
    fun request(action: TodayAction) = Modifier.focusRequester(focus.getValue(action))
    Column(modifier, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        PageTitle(stringResource(R.string.today), subtitle = dashboard?.day?.format(format)) {
            SymbolButton(Glyph.Settings, stringResource(R.string.settings), { onAction(TodayAction.Appearance) },
                request(TodayAction.Appearance))
        }
        StudyStatus(state.error)
        if (dashboard == null) {
            if (state.error == null) Caption(stringResource(R.string.study_loading))
            else StudyButton(stringResource(R.string.try_again), onReload, enabled = !state.busy)
            return@Column
        }
        val catalog = rememberBooks(dashboard).associateBy { it.id }
        val books = dashboard.selectedPackIds.mapNotNull { catalog[it] }
        fun shortBookName(id: String) = catalog[id]?.let { it.level ?: it.title }.orEmpty()
        val activity = dashboard.practiceActivity
        LearnPanel(dashboard, catalog.values, books.isEmpty(), request(TodayAction.Learn), !state.busy) {
            onAction(TodayAction.Learn)
        }
        if (dashboard.waitingForBookChange) {
            val separator = stringResource(R.string.book_name_separator)
            val original = dashboard.pendingPackIds.map { shortBookName(it) }.joinToString(separator)
            val remaining = pluralStringResource(R.plurals.queue_left, dashboard.pendingCount, original, dashboard.pendingCount)
            val next = dashboard.followingPackIds.map { shortBookName(it) }
            Notice(if (next.isEmpty()) stringResource(R.string.plan_cleared, remaining)
                else stringResource(R.string.plan_changed, remaining, next.joinToString(separator)))
        }
        Tile(inset = 0.dp, gap = 0.dp) {
            ReviewPanel(dashboard, request(TodayAction.Review), !state.busy) { onAction(TodayAction.Review) }
            if (dashboard.drills.pending > 0) {
                Line()
                ActionRow(
                    title = stringResource(R.string.drills_entry), onClick = { onAction(TodayAction.Drill) },
                    modifier = request(TodayAction.Drill), icon = Glyph.Leaf,
                    detail = stringResource(if (dashboard.drills.paused) R.string.drills_paused else R.string.drills_optional),
                    value = numberOfWords(dashboard.drills.pending),
                    enabled = !state.busy,
                )
            }
        }
        Tile(inset = 0.dp, gap = 0.dp) {
            CurrentBooks(books, request(TodayAction.Books), !state.busy) { onAction(TodayAction.Books) }
            Line()
            ActionRow(stringResource(R.string.today_goal), { onAction(TodayAction.Goal) },
                request(TodayAction.Goal), icon = Glyph.Goal, enabled = !state.busy,
                value = numberOfWords(dashboard.dailyLimit))
        }
        val article = remember(dashboard.day, dashboard.todayIds) {
            io.github.oungy.wordnest.domain.reading.recommendReading(dashboard.day, dashboard.todayIds)
        }
        Tile(inset = 0.dp, gap = 0.dp) {
            if (activity != null) {
                ActionRow(stringResource(R.string.practice), { onAction(TodayAction.Practice) }, request(TodayAction.Practice),
                    icon = Glyph.Pen, value = numberOfWords(minOf(activity.total, 20)),
                    detail = if (dashboard.todayActivity == null) stringResource(R.string.practice_recent) else null)
                Line()
            }
            ActionRow(stringResource(R.string.today_reading), { onAction(TodayAction.Reading) },
                request(TodayAction.Reading), icon = Glyph.Read, detail = article.article.title + "  ·  " + article.article.level,
                enabled = canRead)
        }
        Week(dashboard)
    }
}

@Composable
private fun LearnPanel(
    dashboard: StudyDashboard, catalog: Collection<StudyBook>, noBooks: Boolean,
    modifier: Modifier, enabled: Boolean, start: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val empty = !dashboard.canLearn && noBooks
    val learned = dashboard.newCompleted
    val goal = dashboard.dailyLimit
    val first = empty && learned == 0
    val large = LocalDensity.current.fontScale > 1.35f
    val lake = LocalOptions.current.landscape
    val tight = tightLayout()
    val inset = if (tight) 16.dp else 20.dp
    val showDial = !first && !lake && !tight
    val panel = if (lake) Modifier.background(colors.surfaceContainer)
        else Modifier.background(Brush.linearGradient(listOf(colors.surfaceContainer, colors.primaryContainer)))
    Column(Modifier.fillMaxWidth().clip(PanelShape).then(panel)
        .border(.7.dp, colors.primary.copy(alpha = .09f), PanelShape)) {
        Box(Modifier.fillMaxWidth()) {
            if (lake) {
                LakeArt(Modifier.align(Alignment.TopEnd).width(if (tight) 180.dp else 260.dp).height(130.dp))
            }
            Row(Modifier.fillMaxWidth().padding(start = inset, top = inset, end = inset, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(stringResource(R.string.new_study_title), style = MaterialTheme.typography.titleMedium,
                        color = colors.primary, modifier = Modifier.semantics { heading() })
                    when {
                        first -> Text(stringResource(R.string.choose_first),
                            style = MaterialTheme.typography.headlineSmall)
                        learned > goal -> Text(stringResource(R.string.goal_extra, learned, learned - goal),
                            style = MaterialTheme.typography.headlineSmall)
                        else -> FlowRow(itemVerticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(learned.toString(), fontSize = 50.sp, lineHeight = 55.sp,
                                fontWeight = FontWeight.SemiBold, letterSpacing = (-1.4).sp)
                            Text("/  $goal", style = MaterialTheme.typography.headlineSmall,
                                color = colors.onSurfaceVariant)
                            if (learned == goal) Text(stringResource(R.string.goal_achieved),
                                style = MaterialTheme.typography.titleMedium, color = colors.primary)
                        }
                    }
                }
                when {
                    lake -> Spacer(Modifier.width(if (tight) 54.dp else 96.dp))
                    first && !large -> BookFan(catalog.filter { it.college })
                    showDial -> GoalDial(learned, goal)
                }
            }
        }
        Column(Modifier.padding(start = inset, end = inset, bottom = inset),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (!first) {
                if (!showDial) StudyProgress(learned, goal)
                if (!dashboard.canLearn) {
                    Caption(stringResource(if (empty) R.string.no_study_books else R.string.selected_books_complete))
                }
            }
            StudyButton(
                stringResource(when {
                    empty -> R.string.choose_book
                    !dashboard.canLearn -> R.string.select_another
                    learned > 0 -> R.string.continue_study
                    else -> R.string.start_study
                }),
                start, modifier.fillMaxWidth(), enabled = enabled,
                icon = if (dashboard.canLearn) Glyph.Arrow else Glyph.Books,
            )
        }
    }
}

@Composable
private fun studyFraction(completed: Int, total: Int) = animateFloatAsState(
    (completed.toFloat() / total.coerceAtLeast(1)).coerceIn(0f, 1f),
    animationSpec = tween(280), label = "study progress",
)

@Composable
internal fun StudyProgress(completed: Int, total: Int) {
    val fraction by studyFraction(completed, total)
    val ink = MaterialTheme.colorScheme.primary
    LinearProgressIndicator(
        progress = { fraction }, modifier = Modifier.fillMaxWidth().height(5.dp),
        color = ink, trackColor = ink.copy(alpha = .13f),
        gapSize = 0.dp, drawStopIndicator = {},
    )
}

@Composable
private fun GoalDial(learned: Int, goal: Int) {
    val fraction by studyFraction(learned, goal)
    val ink = MaterialTheme.colorScheme.primary
    val complete = learned >= goal
    Box(Modifier.size(86.dp).semantics {
        progressBarRangeInfo = ProgressBarRangeInfo(learned.coerceAtMost(goal).toFloat(), 0f..goal.toFloat())
    }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val radius = size.minDimension / 2
            val stroke = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round)
            val arcRadius = radius - stroke.width / 2
            drawCircle(ink.copy(alpha = .13f), arcRadius, style = stroke)
            if (fraction > 0f) {
                drawArc(ink, -90f, 360f * fraction, false,
                    topLeft = Offset(stroke.width / 2, stroke.width / 2),
                    size = Size(arcRadius * 2, arcRadius * 2), style = stroke)
            }
            for (tick in 0 until 24) {
                val major = tick % 3 == 0
                rotate(tick * 15f) {
                    drawLine(ink.copy(alpha = if (major) .55f else .24f),
                        Offset(radius, 10.dp.toPx()), Offset(radius, (if (major) 14.dp else 12.dp).toPx()),
                        1.4.dp.toPx(), StrokeCap.Round)
                }
            }
        }
        Mark(if (complete) Glyph.Check else Glyph.Today, 32.dp, ink)
    }
}

@Composable
private fun numberOfWords(n: Int) = pluralStringResource(R.plurals.library_word_count, n, n)

@Composable
private fun Week(dashboard: StudyDashboard) {
    val locale = LocalConfiguration.current.locales[0]
    val colors = MaterialTheme.colorScheme
    val maximum = (dashboard.activity.maxOfOrNull { it.total } ?: 1).coerceAtLeast(1)
    Tile {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.history_week), style = MaterialTheme.typography.titleMedium)
            Caption(stringResource(R.string.week_total, dashboard.activity.sumOf { it.total }))
        }
        Row(Modifier.fillMaxWidth()) {
            for (i in 6 downTo 0) {
                val date = dashboard.day.minusDays(i.toLong())
                val count = dashboard.activity.firstOrNull { it.day == date.toEpochDay() }?.total ?: 0
                val summary = stringResource(R.string.activity_label, date.toString(), count)
                Column(
                    Modifier.weight(1f).clearAndSetSemantics { contentDescription = summary },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val ratio by studyFraction(count, maximum)
                    Box(Modifier.height(46.dp), contentAlignment = Alignment.BottomCenter) {
                        Box(Modifier.width(16.dp).height((5f + 41f * ratio).dp)
                            .background(when {
                                count == 0 -> colors.surfaceVariant
                                i == 0 -> colors.primary
                                else -> colors.primary.copy(alpha = .6f)
                            }, CircleShape))
                    }
                    Text(date.dayOfWeek.getDisplayName(TextStyle.NARROW, locale),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (i == 0) colors.primary else colors.onSurfaceVariant,
                        fontWeight = if (i == 0) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
        if (dashboard.activity.isEmpty()) Caption(stringResource(R.string.activity_empty))
    }
}

@Composable
internal fun StudyStatus(error: StudyError?) {
    val resource = when (error) {
        StudyError.Load -> R.string.study_load_error
        StudyError.Save -> R.string.study_save_error
        StudyError.DayChanged -> R.string.study_day_changed
        null -> return
    }
    Notice(stringResource(resource), error != StudyError.DayChanged)
}
