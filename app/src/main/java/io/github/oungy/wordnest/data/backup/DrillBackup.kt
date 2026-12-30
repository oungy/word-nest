package io.github.oungy.wordnest.data.backup

import androidx.sqlite.db.SupportSQLiteDatabase
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import io.github.oungy.wordnest.data.local.study.StudyMode
import java.time.LocalDate

// Strictly decode the four IDs in the saved order. Do not accept numbers coerced to strings.
private fun optionIds(raw: String): List<String> = JsonReader(raw.reader()).use { json ->
    json.strictness = Strictness.STRICT
    json.beginArray()
    val ids = List(4) {
        require(json.peek() == JsonToken.STRING)
        json.nextString().also { require(it.isNotBlank() && '\u0000' !in it) }
    }
    json.endArray()
    require(json.peek() == JsonToken.END_DOCUMENT && ids.toSet().size == 4)
    ids
}

internal fun validateDrillRow(row: List<Any>) {
    fun int(i: Int) = Math.toIntExact(row[i] as Long)
    fun flag(i: Int) = int(i).also { require(it in 0..1) } == 1
    LocalDate.ofEpochDay(row[0] as Long)
    StudyMode.valueOf(row[1] as String)
    val word = row[2] as String
    val turn = int(3)
    val kind = row[4] as String
    val options = row[5] as String
    val started = flag(7)
    val revealed = flag(8)
    val choice = int(9)
    val outcome = row[10] as String
    val completedAt = int(11)
    require(word.isNotBlank() && turn in 1..2 && int(6) >= 4)
    require(!revealed || started)
    when (outcome) {
        "Pending" -> require(completedAt == -1)
        "Skipped", "Invalid" -> require(started && completedAt > 0)
        "Correct", "Missed" -> require(revealed && completedAt > 0)
        else -> throw IncompatibleBackup()
    }
    if (kind == "Choice") {
        val ids = optionIds(options)
        require(word in ids)
        if (revealed) require(choice in 0..4) else require(choice == -1)
        // Index 4 means "unsure", never a correct recognition.
        if (outcome == "Correct" || outcome == "Missed") {
            require((outcome == "Correct") == (ids.getOrNull(choice) == word))
        }
    } else {
        require(kind == "Self" || (kind == "Recall" && turn == 2))
        require(options.isEmpty() && choice == -1)
    }
}

internal fun SupportSQLiteDatabase.validateDrillGraph() {
    fun empty(sql: String) = query(sql).use { require(!it.moveToFirst()) }
    // Completing a short queue manually can precede afterCount. Only the original
    // forgotten answer, not any drill, contributes to the day's formal total.
    empty("""
        SELECT 1 FROM drill_turns d
        JOIN learning_events e USING(day,mode,wordId)
        LEFT JOIN recall_evidence c USING(day,mode,wordId)
        JOIN (SELECT day, COUNT(*) AS total FROM learning_events GROUP BY day) totals ON totals.day=d.day
        WHERE e.rating!='Forgot' OR c.wordId IS NULL OR d.completedAt>totals.total
           OR (d.turn=1 AND (d.afterCount>totals.total+3
               OR (d.completedAt>0 AND d.completedAt<d.afterCount-3)))
        LIMIT 1
    """)
    // A completed first attempt and its retry are written in the same transaction.
    // A missing safe cue can force either question type back to self-assessment.
    empty("""
        SELECT 1 FROM drill_turns d
        LEFT JOIN drill_turns other ON other.day=d.day AND other.mode=d.mode
            AND other.wordId=d.wordId AND other.turn=3-d.turn
        WHERE (d.turn=1 AND (d.outcome IN ('Correct','Missed')) != (other.wordId IS NOT NULL))
           OR (d.turn=2 AND (other.wordId IS NULL OR d.afterCount!=other.completedAt+5
               OR (d.completedAt>0 AND d.completedAt<other.completedAt)
               OR (other.outcome='Correct' AND d.kind='Choice')
               OR (other.outcome='Missed' AND d.kind='Recall')))
        LIMIT 1
    """)
    // An older pending row can coexist with a new one after the device date
    // moves back. Only a card with no later formal answer can still be resumed.
    empty("""
        SELECT 1 FROM drill_turns d WHERE d.started=1 AND d.outcome='Pending'
          AND NOT EXISTS (SELECT 1 FROM learning_events e WHERE e.wordId=d.wordId AND e.day>d.day)
        GROUP BY d.day HAVING COUNT(*)>1 LIMIT 1
    """)
    // JSON option IDs cannot use a Room foreign key. Bind them as data and
    // verify their targets without loading the entire dictionary into memory.
    compileStatement("SELECT COUNT(*) FROM study_words WHERE id IN (?,?,?,?)").use { check ->
        query("SELECT options FROM drill_turns WHERE kind='Choice'").use { rows ->
            while (rows.moveToNext()) {
                optionIds(rows.getString(0)).forEachIndexed { i, id -> check.bindString(i + 1, id) }
                require(check.simpleQueryForLong() == 4L)
            }
        }
    }
}
