package io.github.oungy.wordnest.data.local.study

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.oungy.wordnest.data.backup.BackupRepository
import io.github.oungy.wordnest.domain.Rating
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DrillBackupTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "drill-backup.db"
    private val file = File(context.cacheDir, "drill-backup.tmp")
    private val day = LocalDate.ofEpochDay(20000)
    private val date = day.toEpochDay()
    private lateinit var db: StudyDatabase
    private lateinit var study: StudyRepository
    private lateinit var backups: BackupRepository
    private lateinit var raw: String
    private val options = JSONArray(listOf("choose-verb", "carry-verb", "notice-verb", "book-verb")).toString()

    @Before fun setup() = runBlocking {
        context.deleteDatabase(name)
        db = StudyDatabase.open(context, name)
        study = StudyRepository(db, context.assets) { day }
        backups = BackupRepository(db)
        db.seedFixtures()
        study.selectPacks(setOf("fixture-foundations"))
        var dashboard = study.ensurePlan(day)
        for (grade in listOf(Rating.Forgot, Rating.Forgot, Rating.Remembered)) {
            dashboard = study.rate(day, StudyMode.New, dashboard.nextNewWord!!.id, grade).dashboard
        }
        raw = export().toString()
    }

    @After fun close() {
        db.close()
        context.deleteDatabase(name)
        file.delete()
    }

    private suspend fun export(): JSONObject {
        val bytes = ByteArrayOutputStream()
        backups.export(file) { bytes }
        return JSONObject(bytes.toString("UTF-8"))
    }

    private suspend fun restore(json: JSONObject) {
        val preview = backups.preview(json.rehashedBackup().byteInputStream(), file)
        backups.restore(file, preview)
    }

    private fun JSONObject.drills() = getJSONObject("tables").getJSONArray("drill_turns")

    private fun fixture(): JSONObject {
        val json = JSONObject(raw)
        val rows = JSONArray()
        rows.put(JSONArray(listOf(date, "New", "notice-verb", 1, "Choice", options, 4, 1, 1, 2, "Correct", 2)))
        rows.put(JSONArray(listOf(date, "New", "steady-adjective", 1, "Self", "", 5, 0, 0, -1, "Pending", -1)))
        rows.put(JSONArray(listOf(date, "New", "notice-verb", 2, "Recall", "", 7, 1, 1, -1, "Pending", -1)))
        json.getJSONObject("tables").put("drill_turns", rows)
        return json
    }

    @Test fun reopensTheSameGeneratedQuestionAfterRestoringAnInProgressDrill() = runBlocking {
        val question = study.openDrills(day).card!!
        val action = if (question.record.kind == "Choice") DrillAction.Pick(4) else DrillAction.Reveal
        val opened = study.answerDrill(question, action).card!!
        assertTrue(opened.record.revealed)
        val snapshot = export()
        assertTrue(study.answerDrill(opened, DrillAction.Invalid).accepted)
        restore(snapshot)
        assertEquals(opened, study.openDrills(day).card)
        assertEquals(3, study.dashboard(day).todayActivity!!.total)
        assertEquals(2, study.dashboard(day).tomorrowCount)
    }

    @Test fun roundTripKeepsOrderAnswersAndOpenCardButFormatFourRestoresOnlyFormalMemory() = runBlocking {
        val json = fixture()
        assertEquals(5, json.getInt("version"))
        val expected = json.drills().toString()
        val before = db.studyDao().memory("notice-verb")
        restore(json)
        assertEquals(expected, export().drills().toString())
        val v4 = JSONObject(raw).put("version", 4)
        v4.getJSONObject("tables").remove("drill_turns")
        restore(v4)
        assertEquals(0, export().drills().length())
        assertEquals(before, db.studyDao().memory("notice-verb"))
        assertEquals(3, study.dashboard(day).newCompleted)
    }

    @Test fun pendingChoiceAndItsWrongSelectionSurviveUntilTheRetry() = runBlocking {
        val json = fixture()
        val rows = json.drills()
        rows.remove(2)
        rows.getJSONArray(0).put(9, 4).put(10, "Pending").put(11, -1)
        restore(json)
        assertEquals(rows.toString(), export().drills().toString())
        rows.getJSONArray(0).put(10, "Missed").put(11, 3)
        rows.put(JSONArray(listOf(date, "New", "notice-verb", 2, "Self", "", 8, 1, 0, -1, "Skipped", 3)))
        restore(json)
        assertEquals(rows.toString(), export().drills().toString())
        assertEquals(2, study.dashboard(day).tomorrowCount)
    }

    @Test fun clockRollbackKeepsNewerFormalEvidenceAndOnlyOneResumableCard() = runBlocking {
        restore(fixture())
        val next = day.plusDays(1)
        val later = StudyRepository(db, context.assets) { next }
        val due = later.dashboard(next).nextDueWord!!.id
        assertEquals("notice-verb", due)
        assertTrue(later.rate(next, StudyMode.Review, due, Rating.Remembered).accepted)
        // The old started turn for notice now has a newer formal result. Moving
        // back to day must allow steady to start without reviving notice.
        val available = study.openDrills(day).card!!
        assertEquals("steady-adjective", available.word.id)
        val snapshot = export()
        restore(snapshot)
        assertEquals(available, study.openDrills(day).card)
        assertEquals(1, study.dashboard(day).drills.pending)
        assertEquals(1, later.dashboard(next).reviewedToday)
    }

    @Test fun malformedOrInconsistentTurnsWithValidChecksumsCannotReplaceTheCurrentLibrary() = runBlocking {
        restore(fixture())
        LibraryRepository(db).saveNotebook(null, "Keep")
        val before = export().getJSONObject("tables").toString()
        suspend fun rejects(change: (JSONArray) -> Unit) {
            val bad = fixture()
            change(bad.drills())
            assertTrue("Accepted ${bad.drills()}", runCatching { restore(bad) }.isFailure)
            assertEquals(before, export().getJSONObject("tables").toString())
        }
        rejects { it.getJSONArray(0).put(5, JSONArray(options).put(0, "missing").toString()) }
        rejects { it.getJSONArray(0).put(5, JSONArray(options).put(0, "carry-verb").toString()) }
        rejects { it.getJSONArray(0).put(5, JSONArray(options).put(2, "missing").toString()) }
        rejects { it.getJSONArray(0).put(5, options + "[]") }
        rejects { it.getJSONArray(0).put(9, 0) }
        rejects { it.getJSONArray(1).put(2, "effort-noun") }
        rejects { it.getJSONArray(1).put(7, 1) }
        rejects { it.getJSONArray(1).put(8, 1) }
        rejects { it.getJSONArray(2).put(3, 3) }
        rejects { it.getJSONArray(2).put(6, 8) }
        rejects { it.getJSONArray(2).put(11, 3) }
        rejects { it.getJSONArray(2).put(10, "Correct").put(11, 4) }
        rejects { it.getJSONArray(0).put(10, "Missed").put(9, 1) }
        rejects { it.remove(2) }
        rejects { it.remove(0) }
    }
}
