package io.github.oungy.wordnest.data.local.study

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import io.github.oungy.wordnest.domain.learning.Memory

// No row is created on upgrade. A legacy due date remains authoritative until the first review.
@Entity(
    tableName = "review_memory",
    foreignKeys = [
        ForeignKey(entity = ReviewState::class, parentColumns = ["wordId"], childColumns = ["wordId"]),
    ],
)
internal data class ReviewMemory(
    @PrimaryKey val wordId: String,
    val lastDay: Long,
    val stability: Double,
    val difficulty: Double,
    val lastRating: String,
    val successes: Int,
    val mastered: Boolean,
) {
    fun asMemory() = Memory(lastDay, stability, difficulty)
}

// learning_events.rating is the effective signal used for scheduling. This companion
// preserves the actual button pressed, including an assisted "Remembered".
@Entity(
    tableName = "recall_evidence",
    primaryKeys = ["day", "mode", "wordId"],
    foreignKeys = [
        ForeignKey(
            entity = LearningEvent::class,
            parentColumns = ["day", "mode", "wordId"], childColumns = ["day", "mode", "wordId"],
        ),
    ],
    indices = [Index("wordId")],
)
internal data class RecallEvidence(
    val day: Long,
    val mode: String,
    val wordId: String,
    val choice: String,
    val hinted: Boolean,
)

// Transient card state is not an answer. The first formal attempt is the only turn scheduled here.
@Entity(
    tableName = "pending_recalls",
    primaryKeys = ["day", "mode", "wordId", "turn"],
    foreignKeys = [ForeignKey(entity = StudyWord::class, parentColumns = ["id"], childColumns = ["wordId"])],
    indices = [Index("wordId")],
)
internal data class PendingRecall(
    val day: Long,
    val mode: String,
    val wordId: String,
    val turn: Int = 1,
    val hinted: Boolean = false,
    val revealed: Boolean = false,
)

internal data class ReviewCounts(val due: Int, val overdue: Int)

internal data class ScheduledDay(val day: Long, val total: Int)
