package io.github.oungy.wordnest.data.local.study

import android.content.res.AssetManager
import androidx.room.withTransaction
import io.github.oungy.wordnest.domain.Rating
import io.github.oungy.wordnest.domain.LegacyRuleVersion
import io.github.oungy.wordnest.domain.afterBook
import io.github.oungy.wordnest.domain.learning.FsrsRuleVersion
import io.github.oungy.wordnest.domain.learning.GradedRecall
import io.github.oungy.wordnest.domain.learning.MasteryDays
import io.github.oungy.wordnest.domain.learning.Memory
import io.github.oungy.wordnest.domain.learning.ReviewScheduler
import io.github.oungy.wordnest.domain.selectNewWords
import io.github.oungy.wordnest.domain.planBookOrder
import java.time.Instant
import java.time.LocalDate

internal const val DefaultDailyLimit = 5
internal val DailyLimits = 1..200

internal enum class StudyMode { New, Review }

internal data class StudyDashboard(
    val day: LocalDate,
    val packs: List<PackProgress>,
    val selectedPackIds: List<String>,
    val dailyLimit: Int,
    val plan: DailyPlan?,
    val planPackIds: List<String>,
    val pendingPackIds: List<String>,
    val waitingForBookChange: Boolean,
    val followingPackIds: List<String>,
    val pendingCount: Int,
    val newCompleted: Int,
    val nextNewWord: StudyWord?,
    val nextDueCard: DueCard?,
    val dueCount: Int,
    val overdueCount: Int,
    val upcoming: List<Int>,
    val showRatingGuide: Boolean,
    val practiceActivity: ActivityDay?,
    val pendingRecalls: List<PendingRecall>,
    val activity: List<ActivityDay>,
    val todayIds: Set<String>,
    val drills: DrillStats,
    val recap: List<DrillRecap>,
) {
    fun attempt(mode: StudyMode, wordId: String) =
        pendingRecalls.firstOrNull { it.mode == mode.name && it.wordId == wordId }

    val tomorrowCount: Int get() = upcoming.first()
    val hasReviewSchedule: Boolean get() = dueCount > 0 || practiceActivity != null || upcoming.any { it > 0 }
    val todayActivity: ActivityDay? get() = activity.firstOrNull { it.day == day.toEpochDay() }
    val reviewedToday: Int get() = todayActivity?.reviews ?: 0
    val nextDueWord: StudyWord? get() = nextDueCard?.word
    val canLearn: Boolean get() = nextNewWord != null ||
        packs.any { it.id in selectedPackIds && it.learned < it.total }
}

internal data class StudyAnswer(
    val accepted: Boolean,
    val dashboard: StudyDashboard,
    val offerBreak: Boolean = false,
    val drill: DrillCard? = null,
)

internal class StudyRepository(
    private val database: StudyDatabase,
    private val assets: AssetManager,
    private val currentDay: () -> LocalDate = LocalDate::now,
) {
    private val dao = database.studyDao()
    private val drills = DrillQueue(database)

    suspend fun dashboard(day: LocalDate): StudyDashboard = database.withTransaction {
        readDashboard(day)
    }

    suspend fun selectPacks(packIds: Set<String>) = database.withTransaction {
        for (id in packIds) dao.installLevel(assets, id)
        require(packIds.all { dao.hasPack(it) })
        if (dao.selectedPackIds().toSet() == packIds) return@withTransaction
        // A 1.0.0 plan has no sources. Preserve its original attribution before resetting
        // rotation, so reselecting the same books cannot revive the discarded turn.
        val date = currentDay().toEpochDay()
        if (!dao.hasSources(date)) {
            val original = dao.planPackIds(date)
            if (original.isNotEmpty()) dao.insertSources(legacySources(date, original))
        }
        dao.clearPackSelection()
        dao.insertSelection(packIds.map(::SelectedStudyPack))
    }

    suspend fun addToDictionary(id: String) = database.withTransaction {
        dao.installLevel(assets, id)
        require(dao.hasPack(id))
    }

    suspend fun setDailyLimit(limit: Int) = database.withTransaction {
        require(limit in DailyLimits)
        val date = currentDay().toEpochDay()
        val previous = goal()
        dao.savePreferences(StudyPreferences(dailyLimit = limit))
        dao.updateGoal(date, limit)
        // Editing the goal is not an answer. Neither a lower goal nor a previously
        // completed day restored on this device should cause a later repeat prompt.
        if (dao.newCount(date) >= minOf(previous, limit)) dao.markGoalReached(DailyGoalNotice(date))
    }

    suspend fun ensurePlan(day: LocalDate): StudyDashboard = database.withTransaction {
        val actual = currentDay()
        if (day != actual) return@withTransaction readDashboard(actual)
        val date = day.toEpochDay()
        if (dao.plan(date) == null) createPlan(date) else continueIfEmpty(date)
        readDashboard(day)
    }

    private suspend fun createPlan(date: Long) {
        val selected = dao.selectedPackIds()
        val goal = goal()
        val candidates = selected.associateWith { dao.unlearnedPackWords(it, goal, date) }
        val previous = if (selected.size > 1) dao.previousPlanPackIds(date) else emptyList()
        val order = planBookOrder(selected, previous, candidates.filterValues { it.isNotEmpty() }.keys)
        val words = selectNewWords(order.map { candidates.getValue(it) }, goal)
        if (words.isEmpty()) return
        dao.insertPlan(DailyPlan(date, goal))
        dao.insertPlanPacks(order.mapIndexed { position, id -> DailyPlanPack(date, id, position) })
        dao.insertPlanWords(words.mapIndexed { position, word -> DailyPlanWord(date, word.wordId, position) })
        dao.insertSources(words.map { DailyPlanSource(date, it.wordId, order[it.bookIndex], extra = false) })
        dao.saveTurn(DailyPlanTurn(date, order[words.last().bookIndex]))
    }

    private suspend fun continueIfEmpty(date: Long) {
        if (dao.nextNewWord(date) != null) return
        val selected = dao.selectedPackIds()
        if (selected.isEmpty()) return
        val last = dao.lastBook(date) ?: legacyLastBook(date, selected)
        for (packId in afterBook(selected, last)) {
            val id = dao.unlearnedPackWords(packId, 1, date).firstOrNull() ?: continue
            dao.insertPlanWords(listOf(DailyPlanWord(date, id, dao.nextPlanPosition(date))))
            dao.insertSources(listOf(DailyPlanSource(date, id, packId, extra = true)))
            dao.saveTurn(DailyPlanTurn(date, packId))
            return
        }
    }

    private suspend fun legacyLastBook(date: Long, selected: List<String>): String? {
        if (selected.size == 1 || dao.hasSources(date)) return null
        val order = dao.planPackIds(date)
        if (order.toSet() != selected.toSet()) return null
        return legacySources(date, order).lastOrNull()?.packId
    }

    private suspend fun legacySources(date: Long, order: List<String>): List<DailyPlanSource> {
        val books = order.map { dao.legacyCandidates(date, it) }
        return selectNewWords(books, DailyLimits.last).map {
            DailyPlanSource(date, it.wordId, order[it.bookIndex], extra = false)
        }
    }

    private suspend fun expectedId(date: Long, mode: StudyMode): String? = when (mode) {
        StudyMode.New -> dao.nextNewWord(date)?.id
        StudyMode.Review -> dao.nextDueId(date)
    }

    // Persist before displaying the cue or definition. Hiding a cue later cannot erase its use.
    // Return just the active cards on success. Revealing an answer never changes book or review totals.
    suspend fun markCard(day: LocalDate, mode: StudyMode, wordId: String, hint: Boolean): List<PendingRecall>? =
        database.withTransaction {
            val date = day.toEpochDay()
            if (currentDay() != day || expectedId(date, mode) != wordId) return@withTransaction null
            val pending = dao.pending(date).firstOrNull { it.mode == mode.name && it.wordId == wordId }
                ?: PendingRecall(date, mode.name, wordId)
            if (!pending.revealed) {
                dao.savePending(if (hint) pending.copy(hinted = true) else pending.copy(revealed = true))
            }
            dao.pending(date)
        }

    private suspend fun legacyMemory(wordId: String, day: Long): Memory? {
        val history = dao.eventsFor(wordId)
        // Read old signals only for this card. No bulk rewrite and no assumed dates
        // for a partial legacy history. Uncertain v1 events never grant mastery.
        if (history.firstOrNull()?.mode != StudyMode.New.name ||
            history.last().day >= day || history.zipWithNext().any { (a, b) -> a.day >= b.day }) return null
        return ReviewScheduler.replay(history.map { it.day to Rating.valueOf(it.rating) })
    }

    private suspend fun grade(
        date: Long, mode: StudyMode, id: String, choice: Rating, hinted: Boolean,
    ): GradedRecall {
        if (mode == StudyMode.New) return ReviewScheduler.grade(date, choice, hinted, isNew = true)
        val state = checkNotNull(dao.reviewState(id))
        val legacy = state.ruleVersion == LegacyRuleVersion
        val saved = if (legacy) null else checkNotNull(dao.memory(id))
        val memory = if (legacy) legacyMemory(id, date) else saved?.asMemory()
        return ReviewScheduler.grade(
            date, choice, hinted, isNew = false, previous = memory,
            priorSuccesses = saved?.successes ?: 0,
            previouslyMastered = saved?.mastered ?: (state.intervalDays >= MasteryDays),
        )
    }

    suspend fun rate(day: LocalDate, mode: StudyMode, wordId: String, rating: Rating): StudyAnswer =
        database.withTransaction {
            val actual = currentDay()
            if (day != actual) return@withTransaction StudyAnswer(false, readDashboard(actual))
            val date = day.toEpochDay()
            if (expectedId(date, mode) != wordId) return@withTransaction StudyAnswer(false, readDashboard(day))
            val hinted = dao.pending(date).any { it.mode == mode.name && it.wordId == wordId && it.hinted }
            val result = grade(date, mode, wordId, rating, hinted)
            val effective = result.effective.name
            dao.insertEvent(LearningEvent(date, mode.name, wordId, effective, Instant.now().toEpochMilli()))
            dao.insertEvidence(RecallEvidence(date, mode.name, wordId, rating.name, hinted))
            dao.saveReviewState(ReviewState(wordId, result.dueDay, result.intervalDays, FsrsRuleVersion))
            dao.saveMemory(ReviewMemory(wordId, date, result.memory.stability, result.memory.difficulty,
                effective, result.successes, result.mastered))
            dao.clearPending(date, mode.name, wordId)
            if (result.effective == Rating.Forgot) drills.missed(date, mode, checkNotNull(dao.word(wordId)))

            val reached = mode == StudyMode.New && dao.newCount(date) == goal() &&
                dao.markGoalReached(DailyGoalNotice(date)) != -1L
            if (mode == StudyMode.New && !reached) continueIfEmpty(date)
            val dashboard = readDashboard(day)
            val more = if (mode == StudyMode.New) dashboard.nextNewWord != null else dashboard.nextDueWord != null
            val drill = if (more && !reached && dashboard.drills.pending > 0) drills.open(date, manual = false) else null
            val current = if (drill == null) dashboard else dashboard.copy(drills = dashboard.drills.copy(paused = true))
            StudyAnswer(true, current, offerBreak = reached && dashboard.canLearn, drill = drill)
        }

    suspend fun openDrills(day: LocalDate): DrillResult = database.withTransaction {
        val actual = currentDay()
        val card = if (day == actual) drills.open(day.toEpochDay(), manual = true) else null
        DrillResult(card != null, readDashboard(actual), card)
    }

    suspend fun answerDrill(card: DrillCard, action: DrillAction): DrillResult = database.withTransaction {
        val day = currentDay()
        val date = day.toEpochDay()
        if (date != card.record.day || !drills.apply(card, action)) {
            return@withTransaction DrillResult(false, readDashboard(day), null)
        }
        val next = when {
            action is DrillAction.Pick || action == DrillAction.Reveal ->
                drills.open(date, manual = card.manual, resume = true)
            card.manual -> drills.open(date, manual = true, lastWord = card.word.id)
            else -> null
        }
        DrillResult(true, readDashboard(day), next)
    }

    private suspend fun goal(): Int = dao.dailyLimit() ?: DefaultDailyLimit

    private suspend fun readDashboard(day: LocalDate): StudyDashboard {
        val date = day.toEpochDay()
        val selected = dao.selectedPackIds()
        val goal = goal()
        val stored = dao.plan(date)
        val progress = if (stored != null) dao.planProgress(date) else PlanProgress(0, 0)
        // 1.0.0 could save a new preference while today's plan kept its old goal.
        val plan = if (stored != null && stored.goal != goal && day == currentDay()) {
            dao.updateGoal(date, goal)
            stored.copy(goal = goal)
        } else stored
        val original = if (plan == null) emptyList() else dao.planPackIds(date)
        val next = if (progress.pending > 0) dao.nextNewWord(date) else null
        val sources = if (next == null) emptyList() else dao.pendingSources(date)
        val extra = sources.firstOrNull()?.takeIf { it.extra }
        val changed = when {
            next == null -> false
            extra != null -> dao.lastBook(date) == null && selected.singleOrNull() != extra.packId
            else -> original.toSet() != selected.toSet()
        }
        if (day == currentDay()) dao.discardStalePrompts(date)
        val reviews = dao.reviewCounts(date)
        val schedule = dao.scheduledDays(date + 1, date + 7).associate { it.day to it.total }
        val activity = dao.activity(date - 6, date)
        // Only suggest earlier words on a quiet day. Never manufacture a formal review.
        val practice = activity.lastOrNull()?.takeIf { it.day == date } ?: if (reviews.due == 0) {
            activity.lastOrNull() ?: dao.lastActivityBefore(date)
        } else null
        val stats = database.drills().stats(date)
        return StudyDashboard(
            day = day,
            packs = dao.packProgress(),
            selectedPackIds = selected,
            dailyLimit = goal,
            plan = plan,
            planPackIds = original,
            pendingPackIds = when {
                next == null -> emptyList()
                sources.isEmpty() -> original // Legacy plans may lack per-card attribution.
                else -> sources.map { it.packId }
            },
            waitingForBookChange = changed,
            followingPackIds = if (changed) selected.filter {
                dao.unlearnedPackWords(it, 1, date).isNotEmpty()
            } else emptyList(),
            pendingCount = progress.pending,
            newCompleted = progress.completed,
            nextNewWord = next,
            nextDueCard = dao.nextDueCard(date),
            dueCount = reviews.due,
            overdueCount = reviews.overdue,
            upcoming = List(7) { schedule[date + it + 1] ?: 0 },
            showRatingGuide = dao.needsRatingGuide(),
            practiceActivity = practice,
            pendingRecalls = dao.pending(date),
            activity = activity,
            todayIds = dao.todayIds(date).toSet(),
            drills = stats,
            recap = if (stats.completed + stats.remembered > 0) database.drills().recap(date) else emptyList(),
        )
    }
}
