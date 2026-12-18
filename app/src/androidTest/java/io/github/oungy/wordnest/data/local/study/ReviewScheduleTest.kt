package io.github.oungy.wordnest.data.local.study

import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.oungy.wordnest.data.backup.BackupRepository
import io.github.oungy.wordnest.data.local.study.StudyMode.New
import io.github.oungy.wordnest.data.local.study.StudyMode.Review
import io.github.oungy.wordnest.domain.Rating
import io.github.oungy.wordnest.domain.Rating.Forgot
import io.github.oungy.wordnest.domain.Rating.Remembered
import io.github.oungy.wordnest.domain.Rating.Unsure
import io.github.oungy.wordnest.domain.learning.FsrsRuleVersion
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReviewScheduleTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "review-scheduling.db"
    private var date = LocalDate.ofEpochDay(20000)
    private lateinit var db: StudyDatabase
    private lateinit var study: StudyRepository
    private val dao get() = db.studyDao()
    private val file = File(context.cacheDir, "schedule-test.json")

    private fun open() {
        db = StudyDatabase.open(context, name)
        study = StudyRepository(db, context.assets) { date }
    }

    @Before fun setup() {
        context.deleteDatabase(name)
        open()
        runBlocking {
            db.seedFixtures()
            study.selectPacks(setOf(CampusPackId))
        }
    }

    @After fun close() {
        db.close()
        context.deleteDatabase(name)
        file.delete()
    }

    @Test fun tomorrowIsFiveForgottenThreeHardAndThreeOlderCardsWithoutTheTwelveFamiliar() = runBlocking {
        study.setDailyLimit(3)
        repeat(3) {
            val id = study.ensurePlan(date).nextNewWord!!.id
            assertTrue(study.rate(date, New, id, Remembered).accepted)
        }
        date = date.plusDays(1)
        study.setDailyLimit(20)
        val forgotten = mutableListOf<String>()
        val hard = mutableListOf<String>()
        val familiar = mutableListOf<String>()
        repeat(20) { i ->
            val id = study.ensurePlan(date).nextNewWord!!.id
            val choice = when (i) {
                in 0..11 -> Remembered.also { familiar.add(id) }
                in 12..16 -> Forgot.also { forgotten.add(id) }
                else -> Unsure.also { hard.add(id) }
            }
            assertTrue(study.rate(date, New, id, choice).accepted)
        }
        val finished = study.dashboard(date)
        assertEquals(20, finished.newCompleted)
        assertEquals(0, finished.dueCount)
        assertEquals(11, finished.tomorrowCount)
        assertEquals(listOf(11, 12, 0, 0, 0, 0, 0), finished.upcoming)
        assertEquals(20, finished.practiceActivity?.total)
        study.selectPacks(emptySet())
        date = date.plusDays(1)
        assertEquals(11, study.dashboard(date).dueCount)
        assertEquals(12, study.dashboard(date).tomorrowCount)
        val queue = mutableListOf<String>()
        repeat(11) {
            val id = study.dashboard(date).nextDueWord!!.id
            queue.add(id)
            val answer = study.rate(date, Review, id, if (it == 0) Forgot else Remembered)
            assertTrue(answer.accepted)
            assertEquals(it + 1, answer.dashboard.reviewedToday)
        }
        assertEquals(forgotten.sorted() + hard.sorted(), queue.take(8))
        assertEquals(11, queue.toSet().size)
        assertTrue(familiar.none { it in queue })
        assertEquals(0, study.dashboard(date).dueCount)
        assertEquals(13, study.dashboard(date).tomorrowCount)
        assertEquals(date.toEpochDay() + 1, dao.reviewState(queue.first())!!.dueDay)
    }

    @Test fun hintsAndRevealSurviveReopeningButOnlyAConfirmedFirstAnswerCounts() = runBlocking {
        val word = study.ensurePlan(date).nextNewWord!!.id
        study.markCard(date, New, word, hint = true)
        db.close()
        open()
        val hinted = study.dashboard(date).attempt(New, word)!!
        assertTrue(hinted.hinted && !hinted.revealed)
        study.markCard(date, New, word, hint = false)
        db.close()
        open()
        val revealed = study.dashboard(date).attempt(New, word)!!
        assertTrue(revealed.hinted && revealed.revealed)
        assertEquals(0, study.dashboard(date).newCompleted)
        assertTrue(dao.todayIds(date.toEpochDay()).isEmpty())
        val answers = List(4) { async { study.rate(date, New, word, Remembered) } }.awaitAll()
        assertEquals(1, answers.count { it.accepted })
        val evidence = dao.evidence(date.toEpochDay(), New.name, word)!!
        assertEquals(Remembered.name, evidence.choice)
        assertTrue(evidence.hinted)
        assertEquals(Forgot.name, dao.eventsFor(word).single().rating)
        assertEquals(1, dao.reviewState(word)!!.intervalDays)
        assertNull(study.dashboard(date).attempt(New, word))
        assertEquals(0, dao.memory(word)!!.successes)
        val other = study.dashboard(date).nextNewWord!!.id
        study.markCard(date, New, other, hint = false)
        assertTrue(study.rate(date, New, other, Remembered).accepted)
        assertEquals(2, dao.reviewState(other)!!.intervalDays)
        assertFalse(dao.evidence(date.toEpochDay(), New.name, other)!!.hinted)
        assertTrue(study.dashboard(date).pendingRecalls.isEmpty())
    }

    @Test fun emptyQueueAllowsOptionalPracticeButDoesNotBringForwardAnyScheduledWord() = runBlocking {
        val initial = study.ensurePlan(date)
        assertNull(initial.practiceActivity)
        assertTrue(initial.showRatingGuide)
        val id = initial.nextNewWord!!.id
        val result = study.rate(date, New, id, Remembered).dashboard
        assertFalse(result.showRatingGuide)
        val start = date.toEpochDay()
        date = date.plusDays(1)
        val quietDay = study.dashboard(date)
        assertEquals(0, quietDay.dueCount)
        assertNull(quietDay.todayActivity)
        assertEquals(start, quietDay.practiceActivity!!.day)
        assertEquals(id, dao.practiceWords(start).single().id)
        assertEquals(listOf(1, 0, 0, 0, 0, 0, 0), quietDay.upcoming)
        date = date.plusDays(1)
        assertNull(study.dashboard(date).practiceActivity)
        study.rate(date, Review, id, Remembered)
        val dueDay = dao.reviewState(id)!!.dueDay
        date = date.plusDays(7)
        val later = study.dashboard(date)
        assertTrue(later.activity.isEmpty())
        assertEquals(start + 2, later.practiceActivity!!.day)
        assertEquals(1, later.upcoming[(dueDay - date.toEpochDay() - 1).toInt()])
        assertEquals(2, dao.eventsFor(id).size)
        assertEquals(dueDay, dao.reviewState(id)!!.dueDay)
    }

    @Test fun midnightRollbackAndStaleCardsDoNotSubmitOrRetainYesterdayHint() = runBlocking {
        val yesterday = date
        val id = study.ensurePlan(date).nextNewWord!!.id
        study.markCard(date, New, id, hint = true)
        date = date.plusDays(1)
        assertFalse(study.rate(yesterday, New, id, Remembered).accepted)
        study.markCard(yesterday, New, id, hint = true)
        val today = study.ensurePlan(date)
        assertTrue(today.pendingRecalls.isEmpty())
        assertEquals(id, today.nextNewWord!!.id)
        assertTrue(study.rate(date, New, id, Remembered).accepted)
        val first = dao.memory(id)!!
        date = yesterday
        assertFalse(study.rate(date, Review, id, Forgot).accepted)
        assertFalse(study.rate(date, New, id, Remembered).accepted)
        assertTrue(study.dashboard(date).pendingRecalls.isEmpty())
        assertEquals(first, dao.memory(id))
        date = yesterday.plusDays(3)
        study.markCard(date, Review, id, hint = true)
        val wrongDate = date
        date = date.plusDays(7)
        assertFalse(study.rate(wrongDate, Review, id, Remembered).accepted)
        val late = study.dashboard(date)
        assertEquals(1, late.overdueCount)
        assertNull(late.attempt(Review, id))
        assertTrue(study.rate(date, Review, id, Remembered).accepted)
        assertEquals(2, dao.eventsFor(id).size)
        assertTrue(dao.reviewState(id)!!.intervalDays > 11)
        assertFalse(LibraryRepository(db).snapshot().words.single { it.word.id == id }.mastered)
    }

    @Test fun overduePrecedesTodaysWeakerWordAndResumingKeepsTheDailyCount() = runBlocking {
        val first = study.ensurePlan(date).nextNewWord!!.id
        val second = study.rate(date, New, first, Remembered).dashboard.nextNewWord!!.id
        study.rate(date, New, second, Unsure)
        date = date.plusDays(1)
        val newer = study.ensurePlan(date).nextNewWord!!.id
        study.rate(date, New, newer, Forgot)
        date = date.plusDays(1)
        val queue = study.dashboard(date)
        assertEquals(3, queue.dueCount)
        assertEquals(1, queue.overdueCount)
        assertEquals(second, queue.nextDueWord!!.id)
        val submitted = List(2) { async { study.rate(date, Review, second, Forgot) } }.awaitAll()
        assertEquals(1, submitted.count { it.accepted })
        study.markCard(date, Review, newer, hint = false)
        db.close()
        open()
        val resumed = study.dashboard(date)
        assertEquals(2, resumed.dueCount)
        assertEquals(1, resumed.reviewedToday)
        assertEquals(0, resumed.overdueCount)
        assertEquals(newer, resumed.nextDueWord!!.id)
        assertTrue(resumed.attempt(Review, newer)!!.revealed)
        assertEquals(first, study.rate(date, Review, newer, Remembered).dashboard.nextDueWord!!.id)
        assertEquals(1, study.dashboard(date).tomorrowCount)
    }

    @Test fun repeatedMembershipAndIdenticalSpellingsFollowIdsInALargeLegacyBacklog() = runBlocking {
        val size = 2_000
        val past = date.toEpochDay() - 18
        val ids = List(size) { "entry-${10_000 + it}" }
        val packs = listOf("custom-a", "custom-b")
        db.withTransaction {
            dao.insertPacks(packs.mapIndexed { i, id -> StudyPack(id, 100 + i, 1) })
            // The first two share a spelling but have different senses. All IDs occur in both packs.
            dao.insertWords(ids.mapIndexed { i, id ->
                StudyWord(id, if (i < 2) "bank" else "word-$i", "n.", "sense $i", "义项 $i", "", "")
            })
            for (pack in packs) dao.insertPackWords(ids.mapIndexed { i, id -> StudyPackWord(pack, id, i) })
            dao.insertPlan(DailyPlan(past, 20))
            dao.insertPlanPacks(packs.mapIndexed { i, id -> DailyPlanPack(past, id, i) })
            dao.insertPlanWords(ids.mapIndexed { i, id -> DailyPlanWord(past, id, i) })
            for (id in ids) {
                dao.insertEvent(LearningEvent(past, New.name, id, Forgot.name, 1))
                dao.saveReviewState(ReviewState(id, past + 1, 1, 1))
            }
        }
        val initial = study.dashboard(date)
        assertEquals(size, initial.dueCount)
        assertEquals(size, initial.overdueCount)
        assertEquals(ids[0], initial.nextDueWord!!.id)
        for (id in ids.take(6)) {
            assertEquals(id, study.markCard(date, Review, id, hint = false)!!.single().wordId)
            assertTrue(study.rate(date, Review, id, Remembered).accepted)
        }
        val remaining = study.dashboard(date)
        assertEquals(size - 6, remaining.overdueCount)
        assertEquals(6, remaining.reviewedToday)
        assertEquals(ids[6], remaining.nextDueWord!!.id)
        assertEquals(2, dao.eventsFor(ids[0]).size)
        assertEquals(2, dao.eventsFor(ids[1]).size)
    }

    @Test fun legacyMasterySurvivesAnIndependentGoodButCanBeLostAndReearned() = runBlocking {
        val id = study.ensurePlan(date).nextNewWord!!.id
        val library = LibraryRepository(db)
        suspend fun mastered() = library.snapshot().words.single { it.word.id == id }.mastered
        suspend fun due(rating: Rating) {
            date = LocalDate.ofEpochDay(dao.reviewState(id)!!.dueDay)
            assertTrue(study.rate(date, Review, id, rating).accepted)
        }
        dao.insertEvent(LearningEvent(date.toEpochDay(), New.name, id, Remembered.name, 23))
        dao.saveReviewState(ReviewState(id, date.toEpochDay() + 24, 24, 1))
        assertTrue(mastered())
        due(Remembered)
        assertTrue(mastered())
        assertEquals(1, dao.memory(id)!!.successes)
        due(Forgot)
        assertFalse(mastered())
        assertEquals(0, dao.memory(id)!!.successes)
        assertEquals(1, dao.reviewState(id)!!.intervalDays)
        due(Remembered)
        assertFalse(mastered())
        due(Remembered)
        assertEquals(2, dao.memory(id)!!.successes)
        assertEquals(12, dao.reviewState(id)!!.intervalDays)
        assertFalse(mastered())
        due(Remembered)
        assertEquals(28, dao.reviewState(id)!!.intervalDays)
        assertTrue(mastered())
    }

    @Test fun longIntervalsAndAnUnfinishedPromptRoundTripWithLegacyDates() = runBlocking {
        val id = study.ensurePlan(date).nextNewWord!!.id
        val other = study.rate(date, New, id, Remembered).dashboard.nextNewWord!!.id
        dao.insertEvent(LearningEvent(date.toEpochDay(), New.name, other, Unsure.name, 12))
        val original = ReviewState(other, date.toEpochDay() + 25, 25, 1)
        dao.saveReviewState(original)
        repeat(2) {
            date = LocalDate.ofEpochDay(dao.reviewState(id)!!.dueDay)
            assertTrue(study.rate(date, Review, id, Remembered).accepted)
        }
        val state = dao.reviewState(id)!!
        val memory = dao.memory(id)!!
        assertEquals(FsrsRuleVersion, state.ruleVersion)
        assertEquals(46, state.intervalDays)
        assertTrue(memory.mastered)
        val pending = study.ensurePlan(date).nextNewWord!!.id
        study.markCard(date, New, pending, hint = true)
        study.markCard(date, New, pending, hint = false)
        val backups = BackupRepository(db)
        val bytes = ByteArrayOutputStream()
        backups.export(file) { bytes }
        val raw = bytes.toString("UTF-8")
        assertTrue(raw.contains("\"version\":4"))
        val preview = backups.preview(bytes.toByteArray().inputStream(), file)
        study.rate(date, New, pending, Forgot)
        backups.restore(file, preview)
        assertEquals(state, dao.reviewState(id))
        assertEquals(memory, dao.memory(id))
        assertEquals(original, dao.reviewState(other))
        assertNull(dao.memory(other))
        assertEquals(0, study.dashboard(date).newCompleted)
        val prompt = study.dashboard(date).attempt(New, pending)!!
        assertTrue(prompt.revealed && prompt.hinted)
        assertEquals(Remembered.name, dao.evidence(memory.lastDay, Review.name, id)!!.choice)
        val before = study.dashboard(date)
        file.writeText(raw.replace(memory.stability.toString(), "0.0"))
        assertTrue(runCatching { backups.restore(file, preview) }.isFailure)
        assertEquals(before, study.dashboard(date))
        assertEquals(memory, dao.memory(id))
    }

    @Test fun evenRehashedInvalidMemoryEvidenceAndPromptReferencesCannotReplaceTheLibrary() = runBlocking {
        val word = study.ensurePlan(date).nextNewWord!!.id
        val pending = study.rate(date, New, word, Remembered).dashboard.nextNewWord!!.id
        study.markCard(date, New, pending, hint = true)
        val backups = BackupRepository(db)
        val bytes = ByteArrayOutputStream()
        backups.export(file) { bytes }
        val raw = bytes.toString("UTF-8")
        val original = study.dashboard(date)
        val memory = dao.memory(word)
        LibraryRepository(db).saveNotebook(null, "Keep")
        suspend fun rejects(table: String, index: Int, invalid: Any, edit: (JSONObject) -> Unit = {}) {
            val json = JSONObject(raw)
            val tables = json.getJSONObject("tables")
            tables.getJSONArray(table).getJSONArray(0).put(index, invalid)
            edit(tables)
            val digest = MessageDigest.getInstance("SHA-256")
            fun add(v: Any) {
                val data = v.toString().toByteArray()
                for (shift in 24 downTo 0 step 8) digest.update((data.size ushr shift).toByte())
                digest.update(data)
            }
            add(4)
            add(json.getLong("created"))
            for (name in tables.keys()) {
                add(name)
                val rows = tables.getJSONArray(name)
                for (r in 0 until rows.length()) {
                    val row = rows.getJSONArray(r)
                    for (i in 0 until row.length()) {
                        if (name == "review_memory" && i in 2..3) add(row.getDouble(i).toBits()) else add(row.get(i))
                    }
                }
            }
            json.put("sha256", digest.digest().joinToString("") { "%02x".format(it) })
            val error = runCatching {
                val preview = backups.preview(json.toString().byteInputStream(), file)
                backups.restore(file, preview)
            }.exceptionOrNull()
            assertNotNull("Accepted $table column $index = $invalid", error)
            assertEquals(original, study.dashboard(date))
            assertEquals(memory, dao.memory(word))
            assertEquals("Keep", LibraryRepository(db).snapshot().notebooks.single().name)
        }
        rejects("review_memory", 0, pending)
        rejects("review_memory", 1, date.toEpochDay() + 1)
        rejects("review_memory", 2, -1.0)
        rejects("review_memory", 3, 10.7)
        rejects("review_memory", 6, 1)
        rejects("recall_evidence", 4, 1)
        rejects("pending_recalls", 2, word)
        rejects("pending_recalls", 3, 2)
        rejects("review_states", 3, 99)
        rejects("review_states", 2, 36501)
        // A valid digest and distinct mode keys do not permit two formal answers on a single day.
        rejects("review_memory", 5, 0) { tables ->
            val today = date.toEpochDay()
            tables.getJSONArray("learning_events").put(
                JSONArray(listOf(today, "Review", word, "Remembered", 42)))
            tables.getJSONArray("recall_evidence").put(
                JSONArray(listOf(today, "Review", word, "Remembered", 0)))
        }
        rejects("review_memory", 5, 0) { tables ->
            val next = tables.getJSONArray("daily_plan_words").getJSONArray(2).getString(1)
            tables.getJSONArray("pending_recalls").put(
                JSONArray(listOf(date.toEpochDay(), "New", next, 1, 0, 1)))
        }
        assertTrue(runCatching {
            backups.preview(raw.replace(memory!!.stability.toString(), "1e999").byteInputStream(), file)
        }.isFailure)
    }
}
