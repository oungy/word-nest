package io.github.oungy.wordnest.domain.learning

import io.github.oungy.wordnest.domain.Rating

internal const val FsrsRuleVersion = 2
internal const val MasteryDays = 14

internal data class GradedRecall(
    val memory: Memory,
    val effective: Rating,
    val intervalDays: Int,
    val successes: Int,
    val mastered: Boolean,
) {
    val dueDay: Long get() = Math.addExact(memory.day, intervalDays.toLong())
}

internal object ReviewScheduler {
    private val model: MemoryModel = Fsrs6

    // Version 1 did not distinguish a hard success from needing a cue.
    // Treat it conservatively in the model only. Do not rewrite the user's event history.
    fun replay(history: List<Pair<Long, Rating>>): Memory? {
        var state: Memory? = null
        for ((day, rating) in history) {
            state = model.observe(state, day, if (rating == Rating.Unsure) Rating.Forgot else rating)
        }
        return state
    }

    fun grade(
        day: Long,
        choice: Rating,
        hinted: Boolean,
        isNew: Boolean,
        previous: Memory? = null,
        priorSuccesses: Int = 0,
        previouslyMastered: Boolean = false,
    ): GradedRecall {
        require(!isNew || previous == null)
        val effective = if (hinted) Rating.Forgot else choice
        val memory = model.observe(previous, day, effective)
        val interval = when {
            effective == Rating.Forgot -> 1
            isNew && effective == Rating.Unsure -> 1
            isNew -> maxOf(2, model.interval(memory.stability))
            else -> model.interval(memory.stability)
        }
        // A first encounter never counts as a successful *review*. Retain at most
        // the two independent successes needed for mastery, and reset after a lapse.
        val successes = if (isNew || effective == Rating.Forgot) 0 else minOf(2, priorSuccesses + 1)
        val mastered = !isNew && effective == Rating.Remembered && interval >= MasteryDays &&
            (previouslyMastered || successes >= 2)
        return GradedRecall(memory, effective, interval, successes, mastered)
    }
}
