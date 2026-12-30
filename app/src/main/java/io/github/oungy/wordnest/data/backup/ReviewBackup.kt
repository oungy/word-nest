package io.github.oungy.wordnest.data.backup

import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.oungy.wordnest.data.local.study.StudyMode
import io.github.oungy.wordnest.domain.LegacyRuleVersion
import io.github.oungy.wordnest.domain.Rating
import io.github.oungy.wordnest.domain.learning.Fsrs6
import io.github.oungy.wordnest.domain.learning.FsrsRuleVersion
import io.github.oungy.wordnest.domain.learning.MasteryDays
import io.github.oungy.wordnest.domain.learning.Memory
import java.time.LocalDate

internal fun validateReviewRow(table: String, row: List<Any>, format: Long) {
    fun int(i: Int) = Math.toIntExact(row[i] as Long)
    fun id(i: Int) = require((row[i] as String).isNotBlank())
    fun day(i: Int) = LocalDate.ofEpochDay(row[i] as Long).toEpochDay()
    when (table) {
        "review_states" -> {
            id(0)
            day(1)
            when (int(3)) {
                LegacyRuleVersion -> require(int(2) in 1..30)
                FsrsRuleVersion -> require(format >= 4 && int(2) in 1..Fsrs6.MaxInterval)
                else -> throw IncompatibleBackup()
            }
        }
        "review_memory" -> {
            id(0)
            Memory(day(1), row[2] as Double, row[3] as Double)
            Rating.valueOf(row[4] as String)
            require(int(5) in 0..2 && int(6) in 0..1)
        }
        "recall_evidence", "pending_recalls" -> {
            day(0)
            StudyMode.valueOf(row[1] as String)
            id(2)
            require(int(4) in 0..1)
            if (table == "recall_evidence") {
                Rating.valueOf(row[3] as String)
            } else {
                require(int(3) == 1 && int(5) in 0..1)
                require(int(4) == 1 || int(5) == 1)
            }
        }
    }
}

// Relational checks run on the replacement tables before the transaction commits. They
// also protect legacy dates in a mixed archive. No schedule is recomputed on import.
internal fun SupportSQLiteDatabase.validateReviewGraph() {
    fun empty(sql: String) = query(sql).use { require(!it.moveToFirst()) }
    empty("""
        SELECT 1 FROM review_states r LEFT JOIN review_memory m ON m.wordId=r.wordId
        WHERE (r.ruleVersion=$FsrsRuleVersion) != (m.wordId IS NOT NULL)
           OR r.dueDay != m.lastDay + r.intervalDays
           OR (m.lastRating='Forgot' AND (r.intervalDays != 1 OR m.successes != 0))
           OR (m.mastered=1 AND (m.lastRating!='Remembered' OR m.successes=0 OR r.intervalDays<$MasteryDays))
           OR (m.mastered=0 AND m.lastRating='Remembered' AND m.successes=2 AND r.intervalDays>=$MasteryDays)
        LIMIT 1
    """)
    empty("""
        SELECT 1 FROM review_memory m
        WHERE NOT EXISTS (SELECT 1 FROM recall_evidence c WHERE c.wordId=m.wordId AND c.day=m.lastDay)
           OR EXISTS (SELECT 1 FROM learning_events e WHERE e.wordId=m.wordId AND e.day>m.lastDay)
        LIMIT 1
    """)
    // A new card cannot receive a second answer as a review on the same local date,
    // even though the event primary key includes the mode for legacy compatibility.
    empty("""
        SELECT 1 FROM recall_evidence c JOIN learning_events e
        ON e.day=c.day AND e.wordId=c.wordId AND e.mode!=c.mode LIMIT 1
    """)
    empty("""
        SELECT 1 FROM recall_evidence c JOIN learning_events e USING(day,mode,wordId)
        LEFT JOIN review_memory m ON m.wordId=c.wordId
        LEFT JOIN review_states r ON r.wordId=c.wordId
        WHERE m.wordId IS NULL OR e.rating!=CASE WHEN c.hinted=1 THEN 'Forgot' ELSE c.choice END
           OR (e.day=m.lastDay AND e.rating!=m.lastRating)
           OR (e.day=m.lastDay AND e.mode='Review' AND e.rating!='Forgot' AND m.successes!=1+COALESCE((
               SELECT prev.mode='Review' AND prev.hinted=0 AND prev.choice!='Forgot'
               FROM recall_evidence prev WHERE prev.wordId=c.wordId AND prev.day<c.day
               ORDER BY prev.day DESC LIMIT 1
           ),0))
           OR (e.day=m.lastDay AND e.mode='New' AND
               (m.successes!=0 OR (e.rating='Remembered' AND r.intervalDays<2)
                               OR (e.rating='Unsure' AND r.intervalDays!=1)))
        LIMIT 1
    """)
    empty("SELECT 1 FROM pending_recalls GROUP BY day,mode HAVING COUNT(*)>1 LIMIT 1")
    empty("""
        SELECT 1 FROM pending_recalls p LEFT JOIN review_states r ON r.wordId=p.wordId
        WHERE (p.mode='Review' AND (r.wordId IS NULL OR r.dueDay>p.day))
           OR (p.mode='New' AND (r.wordId IS NOT NULL OR NOT EXISTS (
               SELECT 1 FROM daily_plan_words d WHERE d.day=p.day AND d.wordId=p.wordId)))
        LIMIT 1
    """)
}
