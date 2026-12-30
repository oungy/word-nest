package io.github.oungy.wordnest.data.local.study

import org.junit.Assert.*
import org.junit.Test

class DrillQuestionsTest {
    private val word = StudyWord("postpone", "postpone", "v.", "To move to a later date.", "推迟；延期",
        "Could we postpone the discussion until Friday?", "可以把讨论推迟到周五吗？")
    private fun verb(term: String, meaning: String, zh: String) =
        StudyWord(term, term, "v.", meaning, zh, "", "")
    private val submit = verb("submit", "To present for consideration.", "提交")
    private val confirm = verb("confirm", "To establish the truth.", "确认")
    private val edit = verb("edit", "To correct written work.", "修改")
    private val pool = listOf(submit, confirm, edit)

    @Test fun fourUniqueChoicesIncludeAnswerAndVaryPlacementReproducibly() {
        val placements = (0..20).map { seed ->
            val options = DrillQuestions.options(word, pool + word, seed)
            assertEquals(options, DrillQuestions.options(word, pool + word, seed))
            assertEquals(4, options.size)
            assertEquals((pool + word).toSet(), options.toSet())
            options.indexOf(word)
        }
        assertEquals(setOf(0, 1, 2, 3), placements.toSet())
    }

    @Test fun unsafeOptionsOrAmbiguousTargetFallBackToSelfAssessment() {
        val invalid = listOf(
            submit, edit.copy(id = submit.id), edit.copy(partOfSpeech = "adj."),
            edit.copy(chineseDefinition = "—"), edit.copy(definition = "N/A"),
            edit.copy(definition = "To move something to a later time."),
            edit.copy(chineseDefinition = "延迟时间"), edit.copy(chineseDefinition = "重新确认"),
            edit.copy(definition = "To establish the truth!"),
            edit.copy(definition = "See POSTPONE."), edit.copy(definition = "To edit text."),
            edit.copy(spelling = "Submit"), edit.copy(id = word.id),
        )
        for (bad in invalid) {
            assertTrue(bad.toString(), DrillQuestions.options(word, listOf(submit, confirm, bad), 4).isEmpty())
        }
        assertTrue(DrillQuestions.options(word, pool + edit.copy(spelling = "POSTPONE", id = "other"), 7).isEmpty())
        assertTrue(DrillQuestions.options(word, pool.take(2), 6).isEmpty())
        assertTrue(DrillQuestions.options(word.copy(partOfSpeech = ""), pool, 5).isEmpty())
    }

    @Test fun distractorsCannotOverlapEvenIfTheTargetIsUnrelated() {
        val near = verb("amend", "To revise a document.", "修改；修订")
        assertTrue(DrillQuestions.options(word, listOf(submit, edit, near), 0).isEmpty())
        assertEquals(4, DrillQuestions.options(word, pool + near, 0).size)
    }

    @Test fun clozeMasksEveryOccurrenceAndOnlyCompleteWords() {
        assertEquals("Could we ____ the discussion until Friday?", DrillQuestions.cloze(word))
        assertEquals("____ it now or ____ it tomorrow.", DrillQuestions.cloze(
            word.copy(example = "Postpone it now or POSTPONE it tomorrow.")))
        assertNull(DrillQuestions.cloze(word.copy(example = "They discussed a postponement.")))
        assertNull(DrillQuestions.cloze(word.copy(example = "Postpone!")))
        assertNull(DrillQuestions.cloze(word.copy(example = "")))
        assertNull(DrillQuestions.cloze(word.copy(spelling = "cat", example = "This category is new.")))
        assertNull(DrillQuestions.cloze(word.copy(spelling = "cat", example = "A cat reads the catalog.")))
    }

    @Test fun masksWholeRegularInflectionsAndWithholdsUncertainOnes() {
        assertEquals("We ____ the meeting instead of ____ the talks.", DrillQuestions.cloze(
            word.copy(example = "We postponed the meeting instead of postponing the talks.")))
        assertEquals("I ____ to have lunch.", DrillQuestions.cloze(
            word.copy(spelling = "stop", example = "I stopped to have lunch.")))
        assertEquals("Two ____ share a ____ farm.", DrillQuestions.cloze(
            word.copy(spelling = "family", partOfSpeech = "n.", example = "Two families share a family farm.")))
        assertNull(DrillQuestions.cloze(word.copy(spelling = "make", example = "We made a cake.")))
    }

    @Test fun phrasesPunctuationAndUnicodeDoNotExposeTheTarget() {
        assertEquals("Visit our ____ today.", DrillQuestions.cloze(
            word.copy(spelling = "post office", example = "Visit our POST   office today.")))
        assertEquals("A ____ is missing.", DrillQuestions.cloze(
            word.copy(spelling = "T-shirt", example = "A T‑shirt is missing.")))
        assertEquals("It is five ____ now.", DrillQuestions.cloze(
            word.copy(spelling = "o'clock", example = "It is five o’clock now.")))
        assertEquals("Send a ____ or a ____.", DrillQuestions.cloze(
            word.copy(spelling = "cheque/check", example = "Send a cheque or a check.")))
        assertNull(DrillQuestions.cloze(word.copy(spelling = ".*", example = "Do not erase this.")))
    }

    @Test fun cueUsesOnlyRequestedDefinitionAndWithholdsLeakyText() {
        assertEquals(word.chineseDefinition, DrillQuestions.safeCue(word, chinese = true))
        assertEquals(word.definition, DrillQuestions.safeCue(word, chinese = false))
        assertNull(DrillQuestions.safeCue(word.copy(definition = "See Postpone."), chinese = false))
        assertNull(DrillQuestions.safeCue(word.copy(chineseDefinition = "推迟（ＰＯＳＴＰＯＮＥ）"), chinese = true))
        assertNull(DrillQuestions.safeCue(word.copy(chineseDefinition = "推迟 post\u200bpone"), chinese = true))
        assertNull(DrillQuestions.safeCue(word.copy(chineseDefinition = "？"), chinese = true))
        assertNull(DrillQuestions.safeCue(word.copy(definition = "See postponement"), chinese = false))
    }
}
