package io.github.oungy.wordnest.domain.learning

import io.github.oungy.wordnest.domain.Rating
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.round

internal data class Memory(val day: Long, val stability: Double, val difficulty: Double) {
    init {
        require(stability.isFinite() && stability >= 0.001)
        require(difficulty in 1.0..10.0)
    }
}

internal interface MemoryModel {
    fun observe(previous: Memory?, day: Long, rating: Rating): Memory
    fun interval(stability: Double): Int
}

// FSRS-6, default parameters from py-fsrs 6.3.0 (MIT, see NOTICE.md).
// Only observations on distinct local dates belong here. No learning steps, fuzz or time-of-day signal.
internal object Fsrs6 : MemoryModel {
    private val w = doubleArrayOf(
        0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666, 0.796,
        1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542,
    )
    const val MaxInterval = 36_500
    private const val Retention = 0.90
    private val decay = -w[20]
    private val factor = 0.9.pow(1.0 / decay) - 1.0

    private fun initialDifficulty(grade: Int) = w[4] - exp(w[5] * (grade - 1)) + 1.0

    override fun observe(previous: Memory?, day: Long, rating: Rating): Memory {
        val grade = when (rating) {
            Rating.Forgot -> 1
            Rating.Unsure -> 2
            Rating.Remembered -> 3
        }
        if (previous == null) return Memory(day, w[grade - 1], initialDifficulty(grade).coerceIn(1.0, 10.0))

        val elapsed = Math.subtractExact(day, previous.day)
        require(elapsed > 0)
        val s = previous.stability
        val d = previous.difficulty
        val recall = (1.0 + factor * elapsed / s).pow(decay)
        val stability = if (rating == Rating.Forgot) {
            val afterLapse = w[11] * d.pow(-w[12]) * ((s + 1.0).pow(w[13]) - 1.0) * exp((1.0 - recall) * w[14])
            minOf(afterLapse, s / exp(w[17] * w[18]))
        } else {
            val penalty = if (rating == Rating.Unsure) w[15] else 1.0
            val increase = exp(w[8]) * (11.0 - d) * s.pow(-w[9]) * (exp((1.0 - recall) * w[10]) - 1.0)
            s * (1.0 + increase * penalty)
        }
        val adjusted = d - (10.0 - d) * w[6] * (grade - 3) / 9.0
        // The unclamped Easy anchor is part of the model, not a fourth UI rating.
        val difficulty = w[7] * initialDifficulty(4) + (1.0 - w[7]) * adjusted
        return Memory(day, maxOf(stability, 0.001), difficulty.coerceIn(1.0, 10.0))
    }

    override fun interval(stability: Double): Int {
        require(stability.isFinite() && stability > 0)
        val days = stability / factor * (Retention.pow(1.0 / decay) - 1.0)
        return round(days).toInt().coerceIn(1, MaxInterval)
    }
}
