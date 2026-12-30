package io.github.oungy.wordnest.domain.learning

import io.github.oungy.wordnest.domain.Rating
import io.github.oungy.wordnest.domain.Rating.Forgot
import io.github.oungy.wordnest.domain.Rating.Remembered
import io.github.oungy.wordnest.domain.Rating.Unsure
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class ReviewSchedulerTest {
    @Test fun matchesFixedPyFsrs630IncludingLongLapsesAndOverdueDays() {
        val lines = checkNotNull(javaClass.getResourceAsStream("/fsrs6.tsv")).bufferedReader().use { it.readLines() }
        val histories = mutableMapOf<String, Memory>()
        assertEquals(42, lines.size - 1)
        for (line in lines.drop(1)) {
            val values = line.split('\t')
            val (case, date, choice, stability, difficulty) = values
            val rating = when (choice) {
                "Again" -> Forgot
                "Hard" -> Unsure
                "Good" -> Remembered
                else -> error(choice)
            }
            val state = Fsrs6.observe(histories[case], date.toLong(), rating)
            assertEquals(line, date.toLong(), state.day)
            assertEquals(line, difficulty.toDouble(), state.difficulty, 1e-10)
            assertEquals(line, stability.toDouble(), state.stability, 1e-10 * maxOf(1.0, abs(state.stability)))
            assertEquals(line, values.last().toInt(), Fsrs6.interval(state.stability))
            histories[case] = state
        }
    }

    @Test fun firstRecallOnlySchedulesTheEightWeakWordsForTomorrow() {
        val words = List(12) { Remembered } + List(5) { Forgot } + List(3) { Unsure }
        val dates = words.map { ReviewScheduler.grade(10, it, hinted = false, isNew = true).dueDay }
        assertEquals(11, dates.count { it == 11L } + 3)
        assertEquals(12, dates.count { it >= 12L })
        for (rating in Rating.entries) {
            val assisted = ReviewScheduler.grade(10, rating, hinted = true, isNew = true)
            assertEquals(Forgot, assisted.effective)
            assertEquals(11L, assisted.dueDay)
            assertFalse(assisted.mastered)
        }
    }

    @Test fun afterALapseTheActualDueDateWinsWithoutDestroyingTheModelState() {
        val old = Memory(day = 0, stability = 497.4472, difficulty = 2.0906)
        val miss = ReviewScheduler.grade(497, Forgot, false, false, old, 5, true)
        assertTrue(Fsrs6.interval(miss.memory.stability) > 1)
        assertEquals(498L, miss.dueDay)
        assertFalse(miss.mastered)
        assertEquals(0, miss.successes)
        val hinted = ReviewScheduler.grade(497, Remembered, true, false, old, 5, true)
        assertEquals(miss, hinted)
        val hard = ReviewScheduler.grade(497, Unsure, false, false, old, 5, true)
        val good = ReviewScheduler.grade(497, Remembered, false, false, old, 5, true)
        assertTrue(hard.intervalDays in 2 until good.intervalDays)
        assertFalse(hard.mastered)
        assertTrue(good.mastered)
    }

    @Test fun masteryRequiresDistinctSuccessfulReviewDaysAndALastGood() {
        val new = ReviewScheduler.grade(0, Remembered, false, true)
        assertEquals(0, new.successes)
        val first = ReviewScheduler.grade(25, Remembered, false, false, new.memory)
        assertTrue(first.intervalDays >= 14)
        assertFalse(first.mastered)
        assertTrue(ReviewScheduler.grade(25, Remembered, false, false, new.memory, 0, true).mastered)
        val second = ReviewScheduler.grade(first.dueDay, Remembered, false, false, first.memory, first.successes)
        assertTrue(second.mastered)
        assertTrue(second.intervalDays > 30)
        assertFalse(ReviewScheduler.grade(26, Remembered, false, false, null, 0, true).mastered)
    }

    @Test fun onlyIncreasingLocalDatesAdvanceMemoryEvenOnAShortDay() {
        val zone = ZoneId.of("America/New_York")
        val day = LocalDate.of(2026, 3, 8)
        val earlier = day.atStartOfDay(zone)
        val later = day.plusDays(1).atStartOfDay(zone)
        assertEquals(23L, java.time.Duration.between(earlier, later).toHours())
        val new = Fsrs6.observe(null, earlier.toLocalDate().toEpochDay(), Forgot)
        val reviewed = Fsrs6.observe(new, later.toLocalDate().toEpochDay(), Remembered)
        assertEquals(1.8868, reviewed.stability, 0.0001)
        for (dayOffset in listOf(-1, 0)) {
            assertTrue(runCatching { Fsrs6.observe(new, new.day + dayOffset, Remembered) }.isFailure)
        }
    }

    @Test fun legacyUnsureIsNotCountedAsAnIndependentSuccess() {
        val history = listOf(0L to Unsure, 2L to Remembered, 8L to Unsure)
        var expected: Memory? = null
        for ((day, rating) in history) expected = Fsrs6.observe(expected, day, if (rating == Unsure) Forgot else rating)
        assertEquals(expected, ReviewScheduler.replay(history))
        assertNull(ReviewScheduler.replay(emptyList()))
    }

    @Test fun invalidMemoryCannotProduceANewSchedule() {
        for (value in listOf(Double.NaN, Double.POSITIVE_INFINITY, -1.0, 0.0)) {
            assertTrue(runCatching { Memory(1, value, 5.0) }.isFailure)
            assertTrue(runCatching { Memory(1, 1.0, value) }.isFailure)
        }
        assertTrue(runCatching { Memory(1, 1.0, 10.01) }.isFailure)
    }
}
