package io.github.oungy.wordnest.data.local.study

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update

// A practice attempt belongs to one actual miss. It is never a LearningEvent.
// afterCount/completedAt measure formal cards, not time, so fast taps and pauses
// cannot shorten the gap or change the order of work.
@Entity(
    tableName = "drill_turns",
    primaryKeys = ["day", "wordId", "turn"],
    foreignKeys = [
        ForeignKey(
            entity = LearningEvent::class,
            parentColumns = ["day", "mode", "wordId"], childColumns = ["day", "mode", "wordId"],
        ),
    ],
    indices = [Index("day", "mode", "wordId"), Index("wordId", "day")],
)
internal data class DrillTurn(
    val day: Long,
    val mode: String,
    val wordId: String,
    val turn: Int,
    val kind: String,
    val options: String,
    val afterCount: Int,
    val started: Boolean = false,
    val revealed: Boolean = false,
    val choice: Int = -1,
    val outcome: String = "Pending",
    val completedAt: Int = -1,
)

internal data class DrillEvidence(val recognized: Boolean, val recalled: Boolean, val reviewed: Boolean)
internal data class DrillRecap(
    val spelling: String, val recognized: Boolean, val recalled: Boolean, val reviewed: Boolean,
)
internal data class DrillStats(val pending: Int, val completed: Int, val remembered: Int, val paused: Boolean)

internal data class DrillCard(
    val record: DrillTurn,
    val word: StudyWord,
    val options: List<StudyWord>,
    val recognized: Boolean,
    val recalled: Boolean,
    val reviewed: Boolean,
    val remaining: Int,
    val manual: Boolean,
)

internal sealed interface DrillAction {
    data class Pick(val index: Int) : DrillAction
    data object Reveal : DrillAction
    data object Continue : DrillAction
    data object Right : DrillAction
    data object Wrong : DrillAction
    data object Skip : DrillAction
    data object Invalid : DrillAction
}

internal data class DrillResult(
    val accepted: Boolean,
    val dashboard: StudyDashboard,
    val card: DrillCard?,
)

// A clock rollback must not resurrect an older drill after a later formal rating.
private const val Pending = """
    d.day=:day AND d.outcome='Pending' AND NOT EXISTS (
        SELECT 1 FROM learning_events e WHERE e.wordId=d.wordId AND e.day>d.day
    )
"""

@Dao
internal interface DrillDao {
    @Insert suspend fun insert(turn: DrillTurn)
    @Update suspend fun update(turn: DrillTurn)

    @Query("SELECT COUNT(*) FROM learning_events WHERE day=:day")
    suspend fun answered(day: Long): Int

    @Query("""
        SELECT * FROM drill_turns d WHERE $Pending
        ORDER BY d.started DESC, d.afterCount, d.rowid LIMIT 1
    """)
    suspend fun next(day: Long): DrillTurn?

    @Query("""
        SELECT (SELECT COUNT(*) FROM drill_turns d WHERE $Pending) AS pending,
               EXISTS(SELECT 1 FROM drill_turns d WHERE $Pending AND d.started=1) AS paused,
               (SELECT COUNT(*) FROM drill_turns WHERE day=:day AND outcome IN ('Correct','Missed')) AS completed,
               (SELECT COUNT(*) FROM learning_events e
                WHERE e.day=:day AND e.mode='Review' AND e.rating!='Forgot'
                AND EXISTS (SELECT 1 FROM drill_turns d WHERE d.wordId=e.wordId
                    AND d.day<e.day AND d.outcome IN ('Correct','Missed')
                    AND NOT EXISTS (SELECT 1 FROM learning_events r WHERE r.wordId=e.wordId
                        AND r.day>d.day AND r.day<e.day))) AS remembered
    """)
    suspend fun stats(day: Long): DrillStats

    @Query("""
        SELECT EXISTS(SELECT 1 FROM drill_turns WHERE wordId=:id AND day=:day
                      AND kind!='Recall' AND outcome='Correct') AS recognized,
               EXISTS(SELECT 1 FROM drill_turns WHERE wordId=:id AND day=:day
                      AND kind='Recall' AND outcome='Correct') AS recalled,
               EXISTS(SELECT 1 FROM learning_events WHERE wordId=:id AND day>:day
                      AND mode='Review' AND rating!='Forgot') AS reviewed
    """)
    suspend fun evidence(id: String, day: Long): DrillEvidence

    // Recap only finished pairs and earlier practice followed by a review today.
    // Do not expose today's unfinished cloze answers in the progress sheet.
    @Query("""
        SELECT w.spelling,
            MAX(d.kind!='Recall' AND d.outcome='Correct') AS recognized,
            MAX(d.kind='Recall' AND d.outcome='Correct') AS recalled,
            e.mode='Review' AND e.rating!='Forgot' AS reviewed
        FROM learning_events e
        JOIN study_words w ON w.id=e.wordId
        JOIN drill_turns d ON d.wordId=e.wordId
        WHERE e.day=:day AND d.outcome IN ('Correct','Missed')
            AND ((d.day=:day AND NOT EXISTS (SELECT 1 FROM drill_turns p
                WHERE p.day=:day AND p.wordId=d.wordId AND p.outcome='Pending'))
                OR (d.day<:day AND e.mode='Review' AND e.rating!='Forgot'
                    AND NOT EXISTS (SELECT 1 FROM learning_events r WHERE r.wordId=d.wordId
                        AND r.day>d.day AND r.day<:day)))
        GROUP BY e.wordId ORDER BY reviewed DESC, MAX(d.completedAt) DESC, e.wordId LIMIT 3
    """)
    suspend fun recap(day: Long): List<DrillRecap>

    @Query("SELECT EXISTS(SELECT 1 FROM study_words WHERE spelling=:spelling COLLATE NOCASE AND id!=:id)")
    suspend fun ambiguous(spelling: String, id: String): Boolean

    // Do not invent distractors or mix archived samples and user notes into the quiz.
    @Query("""
        SELECT w.* FROM study_words w
        WHERE w.partOfSpeech=:pos AND w.id!=:id
          AND EXISTS (SELECT 1 FROM study_pack_words p WHERE p.wordId=w.id AND p.packId NOT IN $RetiredIds)
        ORDER BY RANDOM() LIMIT 48
    """)
    suspend fun candidates(pos: String, id: String): List<StudyWord>
}
