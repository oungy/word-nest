package io.github.oungy.wordnest.data.local.study

import com.google.gson.Gson
import com.google.gson.JsonParser

// All calls share StudyRepository's transaction with the originating answer.
// No drill operation is allowed to update a review state or a formal event.
internal class DrillQueue(database: StudyDatabase) {
    private val dao = database.drills()
    private val words = database.studyDao()
    private val json = Gson()

    suspend fun missed(day: Long, mode: StudyMode, word: StudyWord) {
        schedule(day, mode.name, word, dao.answered(day), previous = null)
    }

    private suspend fun schedule(day: Long, mode: String, word: StudyWord, count: Int, previous: String?) {
        val turn = if (previous == null) 1 else 2
        val delay = if (turn == 1) 3 else 5
        val options = if (previous == "Correct" || dao.ambiguous(word.spelling, word.id)) emptyList()
            else DrillQuestions.options(word, dao.candidates(word.partOfSpeech, word.id),
                word.id.hashCode() + day.toInt() * 31 + turn)
        val ids = if (options.isEmpty()) "" else json.toJson(options.map { it.id })
        val kind = when {
            ids.isNotEmpty() && ids.length <= 32_768 -> "Choice"
            previous == "Correct" && (DrillQuestions.safeCue(word, true) != null ||
                DrillQuestions.safeCue(word, false) != null || DrillQuestions.cloze(word) != null) -> "Recall"
            else -> "Self"
        }
        dao.insert(DrillTurn(day, mode, word.id, turn, kind, if (kind == "Choice") ids else "", count + delay))
    }

    suspend fun open(day: Long, manual: Boolean, lastWord: String? = null, resume: Boolean = false): DrillCard? {
        val next = dao.next(day) ?: return null
        // Leaving a card defers it to the manual entry. Don't show the same word
        // twice in a row or force the learner back into a paused question.
        if (next.wordId == lastWord || !manual && !resume && (next.started || dao.answered(day) < next.afterCount)) return null
        var turn = next.copy(started = true)
        val word = checkNotNull(words.word(turn.wordId))
        // A personal book can change a definition while the card is paused.
        // Check the original four IDs against today's definitions, but do not
        // reshuffle a valid question or re-grade a pick against changed meanings.
        val options = if (turn.kind == "Choice") {
            val ids = optionIds(turn)
            val pool = words.wordsById(ids).associateBy { it.id }
            val original = ids.mapNotNull(pool::get)
            if (original.size == 4 && !dao.ambiguous(word.spelling, word.id) &&
                DrillQuestions.options(word, original, seed = 0).size == 4) original
            else {
                turn = turn.copy(kind = "Self", options = "", choice = -1)
                emptyList()
            }
        } else emptyList()
        if (turn != next) dao.update(turn)
        val evidence = dao.evidence(word.id, day)
        return DrillCard(turn, word, options, evidence.recognized, evidence.recalled, evidence.reviewed,
            dao.stats(day).pending, manual)
    }

    private fun optionIds(turn: DrillTurn) =
        JsonParser.parseString(turn.options).asJsonArray.map { it.asString }

    // Compare the complete persisted state so two concurrent picks or taps on
    // a previous question cannot submit the next one, even for the same word.
    suspend fun apply(card: DrillCard, action: DrillAction): Boolean {
        val current = card.record
        if (!current.started || current != dao.next(current.day)) return false
        val choice = current.kind == "Choice"
        val updated = when (action) {
            is DrillAction.Pick -> {
                if (!choice || current.revealed || action.index !in 0..4) return false
                current.copy(choice = action.index, revealed = true)
            }
            DrillAction.Reveal -> {
                if (choice || current.revealed) return false
                current.copy(revealed = true)
            }
            DrillAction.Continue -> {
                if (!choice || !current.revealed) return false
                val right = optionIds(current).getOrNull(current.choice) == current.wordId
                current.copy(outcome = if (right) "Correct" else "Missed")
            }
            DrillAction.Right, DrillAction.Wrong -> {
                if (choice || !current.revealed) return false
                current.copy(outcome = if (action == DrillAction.Right) "Correct" else "Missed")
            }
            DrillAction.Skip -> {
                // Once feedback is shown, only scoring it or rejecting the question is valid.
                if (current.revealed) return false
                current.copy(outcome = "Skipped")
            }
            DrillAction.Invalid -> current.copy(outcome = "Invalid")
        }
        if (updated.outcome == "Pending") {
            dao.update(updated)
        } else {
            val count = dao.answered(current.day)
            dao.update(updated.copy(completedAt = count))
            if (current.turn == 1 && (updated.outcome == "Correct" || updated.outcome == "Missed")) {
                schedule(current.day, current.mode, checkNotNull(words.word(current.wordId)), count, updated.outcome)
            }
        }
        return true
    }
}
