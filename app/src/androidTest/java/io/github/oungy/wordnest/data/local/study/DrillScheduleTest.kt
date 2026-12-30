package io.github.oungy.wordnest.data.local.study

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.oungy.wordnest.domain.Rating
import java.time.LocalDate
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DrillScheduleTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "drill-schedule.db"
    private lateinit var db: StudyDatabase
    private lateinit var repo: StudyRepository
    private var today = LocalDate.ofEpochDay(21000)
    private val epoch get() = today.toEpochDay()
    private fun open() {
        db = StudyDatabase.open(context, name)
        repo = StudyRepository(db, context.assets) { today }
    }

    @Before fun setup() {
        context.deleteDatabase(name)
        open()
        runBlocking {
            db.seedFixtures()
            repo.selectPacks(setOf(CampusPackId))
            repo.setDailyLimit(15)
        }
    }

    @After fun tearDown() {
        db.close()
        context.deleteDatabase(name)
    }

    private suspend fun grade(rating: Rating = Rating.Remembered): StudyAnswer {
        val word = repo.ensurePlan(today).nextNewWord!!
        return repo.rate(today, StudyMode.New, word.id, rating)
    }

    @Test fun afterThreeThenFiveOnlyFirstAnswerAffectsDueDateAndTotals() = runBlocking {
        val word = repo.ensurePlan(today).nextNewWord!!
        val id = word.id
        assertNull(grade(Rating.Forgot).drill)
        val state = db.studyDao().reviewState(id)!!
        repeat(2) { assertNull(grade().drill) }
        val first = grade().drill!!
        assertEquals(1, first.record.turn)
        assertEquals(id, first.word.id)
        assertFalse(first.manual)
        assertEquals("Choice", first.record.kind)
        assertEquals(4, first.options.distinctBy { it.id }.size)
        val pick = DrillAction.Pick(first.options.indexOf(word))
        val picked = repo.answerDrill(first, pick).card!!
        assertTrue(picked.record.revealed)
        db.close()
        open()
        val resumed = repo.openDrills(today).card!!
        assertEquals(picked.copy(manual = true), resumed)
        assertFalse(repo.answerDrill(first, DrillAction.Pick(4)).accepted)
        assertFalse(repo.answerDrill(resumed, DrillAction.Skip).accepted)
        assertEquals(resumed, repo.openDrills(today).card)
        val submissions = List(3) { async { repo.answerDrill(resumed, DrillAction.Continue) } }.awaitAll()
        assertEquals(1, submissions.count { it.accepted })
        repeat(4) { assertNull(grade().drill) }
        val second = grade().drill!!
        assertEquals("Recall", second.record.kind)
        assertFalse(second.record.revealed)
        assertTrue(second.recognized)
        assertFalse(second.reviewed)
        assertFalse(repo.answerDrill(second, DrillAction.Right).accepted)
        val revealed = repo.answerDrill(second, DrillAction.Reveal).card!!
        assertFalse(repo.answerDrill(revealed, DrillAction.Skip).accepted)
        val result = repo.answerDrill(revealed, DrillAction.Right)
        assertTrue(result.accepted)
        assertNull(result.card)
        assertEquals(0, result.dashboard.drills.pending)
        assertEquals(9, result.dashboard.newCompleted)
        assertEquals(9, result.dashboard.todayActivity!!.total)
        assertEquals(1, result.dashboard.tomorrowCount)
        assertEquals(1, db.studyDao().eventsFor(id).size)
        assertEquals(state, db.studyDao().reviewState(id))
        val practiceDay = epoch
        val evidence = db.drills().evidence(id, practiceDay)
        assertTrue(evidence.recognized && evidence.recalled && !evidence.reviewed)
        today = today.plusDays(1)
        assertEquals(id, repo.dashboard(today).nextDueWord!!.id)
        assertTrue(repo.rate(today, StudyMode.Review, id, Rating.Remembered).accepted)
        assertTrue(db.drills().evidence(id, practiceDay).reviewed)
        val reviewed = repo.dashboard(today)
        assertEquals(1, reviewed.drills.remembered)
        assertEquals(DrillRecap(word.spelling, true, true, true), reviewed.recap.single())
    }

    @Test fun tooFewCardsCanPracticeEarlyRetryOnlyWeakStepAndStopAtTwo() = runBlocking {
        repo.setDailyLimit(1)
        val word = repo.ensurePlan(today).nextNewWord!!
        repo.markCard(today, StudyMode.New, word.id, true)
        val result = grade()
        assertTrue(result.offerBreak)
        assertEquals(1, result.dashboard.drills.pending)
        assertNull(result.drill)
        val card = repo.openDrills(today).card!!
        val mistake = repo.answerDrill(card, DrillAction.Pick(4)).card!!
        assertTrue(mistake.record.revealed)
        assertNull(repo.answerDrill(mistake, DrillAction.Continue).card)
        val retry = repo.openDrills(today).card!!
        assertEquals(2, retry.record.turn)
        assertEquals("Choice", retry.record.kind)
        assertFalse(retry.recognized)
        assertFalse(retry.record.revealed)
        val again = repo.answerDrill(retry, DrillAction.Pick(4)).card!!
        assertNull(repo.answerDrill(again, DrillAction.Continue).card)
        assertNull(repo.openDrills(today).card)
        assertEquals(1, repo.dashboard(today).tomorrowCount)
        assertEquals(1, db.studyDao().eventsFor(word.id).size)
    }

    @Test fun invalidatingRevealedFeedbackExcludesItFromScoresAndKeepsFormalReview() = runBlocking {
        grade(Rating.Forgot)
        val card = repo.openDrills(today).card!!
        val id = card.word.id
        val prior = db.studyDao().reviewState(id)!!
        val feedback = repo.answerDrill(card, DrillAction.Pick(card.options.indexOf(card.word))).card!!
        assertFalse(repo.answerDrill(feedback, DrillAction.Skip).accepted)
        assertTrue(repo.answerDrill(feedback, DrillAction.Invalid).accepted)
        assertFalse(repo.answerDrill(feedback, DrillAction.Continue).accepted)
        assertFalse(repo.answerDrill(feedback, DrillAction.Invalid).accepted)
        val dashboard = repo.dashboard(today)
        assertEquals(0, dashboard.drills.pending)
        assertEquals(0, dashboard.drills.completed)
        assertFalse(db.drills().evidence(id, epoch).recognized)
        assertEquals(prior, db.studyDao().reviewState(id))
        assertEquals(1, db.studyDao().eventsFor(id).size)
        today = today.plusDays(1)
        assertEquals(id, repo.dashboard(today).nextDueWord!!.id)
    }

    @Test fun revisedDictionaryCannotTurnIdenticalDefinitionsIntoWrongAnswers() = runBlocking {
        grade(Rating.Forgot)
        val before = repo.openDrills(today).card!!
        val distractor = before.options.first { it.id != before.word.id }
        db.studyDao().putWords(listOf(distractor.copy(chineseDefinition = before.word.chineseDefinition)))
        val fallback = repo.openDrills(today).card!!
        assertEquals("Self", fallback.record.kind)
        assertTrue(fallback.options.isEmpty())
        assertFalse(repo.answerDrill(before, DrillAction.Pick(1)).accepted)
        assertFalse(repo.answerDrill(fallback, DrillAction.Right).accepted)
        val revealed = repo.answerDrill(fallback, DrillAction.Reveal).card!!
        assertTrue(repo.answerDrill(revealed, DrillAction.Right).accepted)
        assertEquals("Recall", repo.openDrills(today).card!!.record.kind)
        assertEquals(1, repo.dashboard(today).todayActivity!!.total)
    }

    @Test fun newlyAmbiguousFeedbackAfterAnEditCannotCreditTheWrongOption() = runBlocking {
        grade(Rating.Forgot)
        val card = repo.openDrills(today).card!!
        val picked = repo.answerDrill(card, DrillAction.Pick(card.options.indexOf(card.word))).card!!
        val other = picked.options.first { it.id != picked.word.id }
        db.studyDao().putWords(listOf(other.copy(definition = picked.word.definition)))
        val changed = repo.openDrills(today).card!!
        assertEquals("Self", changed.record.kind)
        assertTrue(changed.record.revealed)
        assertEquals(-1, changed.record.choice)
        assertFalse(repo.answerDrill(picked, DrillAction.Continue).accepted)
        assertTrue(repo.answerDrill(changed, DrillAction.Invalid).accepted)
        assertEquals(0, repo.dashboard(today).drills.pending)
    }

    @Test fun leaveDoesNotBlockFormalWorkAndReviewWithoutBooksCanTriggerDrills() = runBlocking {
        grade(Rating.Unsure)
        assertEquals(0, repo.dashboard(today).drills.pending)
        grade(Rating.Forgot)
        grade(Rating.Forgot)
        assertNull(grade().drill)
        val paused = grade().drill!!
        assertNull(grade().drill)
        assertTrue(repo.dashboard(today).drills.paused)
        val manual = repo.openDrills(today).card!!
        assertEquals(paused.record, manual.record)
        val next = repo.answerDrill(manual, DrillAction.Invalid).card!!
        assertNotEquals(paused.word.id, next.word.id)
        assertNull(repo.answerDrill(next, DrillAction.Skip).card)
        assertEquals(0, repo.dashboard(today).drills.pending)
        today = today.plusDays(1)
        repo.selectPacks(emptySet())
        val id = repo.dashboard(today).nextDueWord!!.id
        val result = repo.rate(today, StudyMode.Review, id, Rating.Forgot)
        assertEquals(1, result.dashboard.drills.pending)
        val practice = repo.openDrills(today).card!!
        assertEquals(id, practice.word.id)
        assertEquals("Review", practice.record.mode)
        today = today.plusDays(1)
        assertFalse(repo.answerDrill(practice, DrillAction.Skip).accepted)
        assertNull(repo.openDrills(today).card)
        assertEquals(0, repo.dashboard(today).drills.pending)
    }
}
