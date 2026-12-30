package io.github.oungy.wordnest.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.oungy.wordnest.MainActivity
import io.github.oungy.wordnest.data.backup.BackupRepository
import io.github.oungy.wordnest.data.local.settings.AppearancePreferences
import io.github.oungy.wordnest.data.local.settings.PreferencesStore
import io.github.oungy.wordnest.data.local.study.CampusPackId
import io.github.oungy.wordnest.data.local.study.StudyDatabase
import io.github.oungy.wordnest.data.local.study.seedFixtures
import io.github.oungy.wordnest.data.local.study.StudyMode
import io.github.oungy.wordnest.data.local.study.StudyRepository
import io.github.oungy.wordnest.domain.Rating
import io.github.oungy.wordnest.ui.learning.StudyViewModel
import io.github.oungy.wordnest.ui.theme.WordNestTheme
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LearningJourneyTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val automation get() = instrumentation.uiAutomation

    private fun proof(name: String) {
        if (InstrumentationRegistry.getArguments().getString("wordnestProof") != "yes") return
        // UI automation can be idle before a Compose animation emits its last frame.
        SystemClock.sleep(420)
        automation.waitForIdle(220, 4_000)
        val bitmap = requireNotNull(automation.takeScreenshot())
        try {
            java.io.File(context.cacheDir, "proof-$name.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun exercise(
        dark: Boolean = false, longCard: Boolean = false, review: Boolean = false, goal: Int = 1,
        language: String = "zh-CN", initialBooks: Set<String> = setOf(CampusPackId),
        replacement: Set<String>? = null, action: (StudyDatabase) -> Unit,
    ) {
        val name = "learning-journey.db"
        context.deleteDatabase(name)
        val db = StudyDatabase.open(context, name)
        try {
            if (initialBooks.isNotEmpty()) runBlocking {
                db.seedFixtures()
                val date = if (review) LocalDate.now().minusDays(1) else LocalDate.now()
                val repo = StudyRepository(db, context.assets) { date }
                repo.setDailyLimit(goal)
                repo.selectPacks(initialBooks)
                val word = repo.ensurePlan(date).nextNewWord!!
                if (replacement != null) repo.selectPacks(replacement)
                if (longCard) db.studyDao().putWords(listOf(word.copy(
                    chineseDefinition = "日程表，时间安排。".repeat(120),
                    phrases = "at the end｜词卡末尾",
                )))
                if (review) {
                    repeat(goal) {
                        val due = repo.ensurePlan(date).nextNewWord!!
                        repo.rate(date, StudyMode.New, due.id, Rating.Forgot)
                    }
                    repo.selectPacks(emptySet())
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val factory = object : ViewModelProvider.Factory {
                        override fun <T : ViewModel> create(modelClass: Class<T>): T =
                            checkNotNull(modelClass.cast(StudyViewModel(activity.application, db)))
                    }
                    val study = ViewModelProvider(activity, factory)["study-test", StudyViewModel::class.java]
                    val prefs = PreferencesStore(activity)
                    study.refresh()
                    activity.setContent {
                        WordNestTheme(darkTheme = dark) {
                            WordNestApp(AppearancePreferences(language = language, reduceTransparency = dark), prefs, study)
                        }
                    }
                }
                action(db)
            }
        } finally {
            if (db.isOpen) db.close()
            context.deleteDatabase(name)
        }
    }

    private fun nodes(): List<AccessibilityNodeInfo> {
        val root = automation.rootInActiveWindow ?: automation.windows.firstOrNull { it.isFocused }?.root
        return root?.let(::descendants)?.filter { it.isVisibleToUser }?.toList().orEmpty()
    }

    private fun node(text: String) = nodes().firstOrNull {
        it.text?.toString() == text || it.contentDescription?.toString() == text
    }

    private fun waitFor(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (!condition()) {
            check(SystemClock.uptimeMillis() < deadline) {
                "Missing $label, visible=" + nodes().map { node ->
                    listOf(node.text?.take(22), node.contentDescription?.take(22), node.isClickable, node.isFocused)
                }
            }
            SystemClock.sleep(100)
        }
    }

    private fun location(label: String): Rect {
        waitFor(label) { node(label) != null }
        return Rect().also { node(label)!!.getBoundsInScreen(it) }
    }

    private fun tap(box: Rect) {
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action,
                box.exactCenterX(), box.exactCenterY(), 0)
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
        }
    }

    // API 26 can keep a stale dialog as the active accessibility window after dismissal.
    private fun withDialogWindows(check: () -> Unit) {
        val prior = automation.serviceInfo.flags
        try {
            automation.serviceInfo = automation.serviceInfo.apply {
                flags = prior or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            check()
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { flags = prior }
        }
    }

    private fun back() = instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)

    @Test fun restAndReenterAllowsTheSecondAndThirdWordWithoutAnotherReminder() = exercise { db ->
        find("暂无到期词汇")
        proof("today-light")
        clickText("开始学习")
        clickText("查看释义")
        clickText("记得")
        waitFor("rest") { node("先休息") != null }
        clickText("先休息")
        find("暂无到期词汇")
        assertNull(node("今天已复习完"))
        find("复习安排")
        proof("today-goal-met")
        clickText("继续学习")
        find("deadline")
        clickText("查看释义")
        clickText("不认识")
        waitFor("next card") { node("查看释义") != null && node("先休息") == null }
        back()
        find("超出目标 1")
        clickText("继续学习")
        clickText("查看释义")
        clickText("模糊")
        waitFor("fourth card") { node("查看释义") != null }
        val today = LocalDate.now()
        val state = runBlocking { StudyRepository(db, context.assets).dashboard(today) }
        assertEquals(3, state.newCompleted)
        assertEquals(3, state.todayIds.size)
    }

    @Test fun continueFromTheBreakAndFromHomeUseTheSameQueue() = exercise { _ ->
        clickText("开始学习")
        clickText("查看释义")
        clickText("记得")
        clickText("继续学习")
        find("deadline")
        back()
        clickText("继续学习")
        find("deadline")
    }

    @Test fun inlineMeaningThenClozeDoesNotRevealWordInAccessibilityOrDisturbFormalQueue() =
        exercise(goal = 12) { db ->
            clickText("开始学习")
            fun answer(rating: String) {
                clickText("查看释义")
                clickText(rating)
            }
            answer("不认识")
            repeat(3) { answer("记得") }
            find("日内巩固")
            find("选出最贴切的释义")
            proof("drill-options")
            clickText("日程表，时间安排")
            find("选对了")
            assertNull(node("今天跳过这个词的巩固"))
            tap(location("记录并继续"))
            find("assignment")
            repeat(5) { answer("记得") }
            find("揭晓单词")
            find("____")
            proof("drill-cloze")
            val semantics = nodes().flatMap { listOfNotNull(it.text, it.contentDescription) }
            for (hidden in listOf("schedule", "问问这个词", "发音", "看例句提示")) {
                assertFalse(semantics.any { it.contains(hidden, ignoreCase = true) })
            }
            clickText("揭晓单词")
            find("schedule")
            clickText("想起来了")
            find("discuss")
            back()
            find("明天预计 1 词")
            proof("today-progress")
            withDialogWindows {
                clickText("复习安排")
                find("巩固回顾")
                find("今天已练 2 题")
                find("schedule")
                back()
            }
            val dashboard = runBlocking { StudyRepository(db, context.assets).dashboard(LocalDate.now()) }
            assertEquals(9, dashboard.newCompleted)
            assertEquals(2, dashboard.drills.completed)
            assertEquals(0, dashboard.drills.pending)
        }

    @Test fun shortSessionAllowsManualResumeAndSkipWithoutLosingTheBreak() = exercise(dark = true) { db ->
        clickText("开始学习")
        clickText("查看释义")
        clickText("不认识")
        clickText("巩固一下")
        clickText("不确定")
        find("一起核对释义")
        back()
        clickText("先休息")
        clickText("待巩固")
        find("一起核对释义")
        assertNull(node("今天跳过这个词的巩固"))
        tap(location("记录并继续"))
        clickText("待巩固")
        find("第 2 轮")
        find("不确定")
        clickText("今天跳过这个词的巩固")
        find("继续学习")
        val dashboard = runBlocking { StudyRepository(db, context.assets).dashboard(LocalDate.now()) }
        assertEquals(1, dashboard.newCompleted)
        assertEquals(1, dashboard.tomorrowCount)
        assertEquals(0, dashboard.drills.pending)
        assertEquals(1, dashboard.drills.completed)
    }

    @Test fun selectedAnswerSurvivesPauseAndMayBeInvalidatedWithoutScoring() = exercise { db ->
        clickText("开始学习")
        clickText("查看释义")
        clickText("不认识")
        clickText("巩固一下")
        clickText("日程表，时间安排")
        find("选对了")
        back()
        clickText("先休息")
        clickText("待巩固")
        find("选对了")
        assertNull(node("今天跳过这个词的巩固"))
        clickText("此题有误，跳过不计分")
        find("继续学习")
        val result = runBlocking { StudyRepository(db, context.assets).dashboard(LocalDate.now()) }
        assertEquals(1, result.tomorrowCount)
        assertEquals(0, result.drills.completed)
        assertEquals(0, result.drills.pending)
    }

    @Test fun exampleCanBeHiddenButItsEffectSurvivesExitAndReveal() = exercise(goal = 2) { db ->
        clickText("开始学习")
        find("使用提示后，这个词明天会再复习")
        proof("learn-before-hint")
        clickText("看例句提示")
        find("借助提示，明天再练")
        assertNull(node("使用提示后，这个词明天会再复习。"))
        clickText("收起例句提示")
        clickText("查看释义")
        find("记得")
        proof("learn-revealed")
        back()
        clickText("开始学习")
        find("借助提示，明天再练")
        find("记得")
        assertNull(node("查看释义"))
        clickText("记得")
        find("deadline")
        back()
        find("明天预计 1 词")
        val date = LocalDate.now()
        val data = runBlocking { StudyRepository(db, context.assets).dashboard(date) }
        assertEquals(1, data.newCompleted)
        val choice = runBlocking { db.studyDao().evidence(date.toEpochDay(), "New", data.todayIds.single())!! }
        assertTrue(choice.hinted)
        assertEquals("Remembered", choice.choice)
    }

    @Test fun scheduleIsReadOnlyAndKeyboardFocusReturnsWhenDismissed() =
        exercise(dark = true, review = true, goal = 3) { db ->
            withDialogWindows {
                find("还剩 3 词")
                proof("today-dark")
                clickText("复习安排")
                find("未来 7 天")
                proof("schedule-dark")
                find("明天")
                find("模糊")
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ESCAPE)
                waitFor("schedule focus restored") { button("复习安排")?.isFocused == true }
            }
            // On a scrolled phone the link "复习安排" may be visible before the title "复习".
            clickText("还剩 3 词")
            clickText("查看释义")
            find("忘记")
            proof("review-dark")
            clickText("模糊")
            find("1 / 3")
            back()
            find("还剩 2 词")
            clickText("还剩 2 词")
            find("1 / 3")
            clickText("查看释义")
            back()
            clickText("还剩 2 词")
            find("忘记")
            assertNull(node("查看释义"))
            val state = runBlocking { StudyRepository(db, context.assets).dashboard(LocalDate.now()) }
            assertEquals(1, state.reviewedToday)
            assertEquals(2, state.dueCount)
        }

    @Test fun englishFirstRatingGuideAndOptionalPracticeLeaveScheduleAlone() =
        exercise(language = "en", goal = 1) { db ->
            clickText("Start learning")
            clickText("Show meaning")
            find("Unsure means")
            clickText("Know")
            clickText("Take a break")
            find("No words due for review")
            withDialogWindows {
                clickText("Review schedule")
                find("Next 7 days")
                back()
                waitFor("sheet closed") { node("Review schedule") != null && node("Next 7 days") == null }
                clickText("Spelling practice")
            }
            find("Check")
            back()
            val state = runBlocking { StudyRepository(db, context.assets).dashboard(LocalDate.now()) }
            assertEquals(1, state.newCompleted)
            assertEquals(0, state.tomorrowCount)
            assertEquals(0, state.reviewedToday)
        }

    @Test fun correctSpellingAfterAReviewCannotEraseTodaysMiss() = exercise(review = true) { db ->
        clickText("还剩 1 词")
        clickText("查看释义")
        clickText("忘记")
        find("今天已复习完")
        find("明天预计 1 词")
        find("巩固一下 · 1 词")
        proof("review-complete")
        find("拼写加练")
        // Only compare coordinates when both controls are visible at once.
        if (node("巩固一下 · 1 词") != null) {
            assertTrue(location("巩固一下 · 1 词").top < location("拼写加练").top)
        }
        val date = LocalDate.now()
        val repo = StudyRepository(db, context.assets)
        val before = runBlocking { repo.dashboard(date) }
        val id = before.todayIds.single()
        val state = runBlocking { db.studyDao().reviewState(id) }
        clickText("拼写加练")
        find("输入英文拼写")
        waitFor("spelling input") { nodes().any { it.isEditable } }
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "schedule")
        }
        assertTrue(nodes().first { it.isEditable }.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
        clickText("核对拼写")
        find("拼写正确")
        proof("spelling-feedback")
        clickText("结束练习")
        find("答对 1 / 1 词")
        clickText("返回今日")
        find("今天已复习 1 词")
        find("明天预计 1 词")
        assertEquals(before, runBlocking { repo.dashboard(date) })
        assertEquals(state, runBlocking { db.studyDao().reviewState(id) })
        assertEquals(listOf("Forgot", "Forgot"), runBlocking { db.studyDao().eventsFor(id).map { it.rating } })
    }

    @Test fun longPracticePinsInputAndSubmitWhileTheClueScrolls() = exercise(longCard = true) { _ ->
        clickText("开始学习")
        clickText("查看释义")
        clickText("记得")
        clickText("先休息")
        clickText("拼写加练")
        waitFor("empty spelling disabled") { button("核对拼写")?.isEnabled == false }
        // Measure the anchored controls after the destination finishes entering.
        automation.waitForIdle(350, 4_000)
        val pinned = location("核对拼写")
        val input = nodes().first { it.isEditable }
        val original = Rect().also { input.getBoundsInScreen(it) }
        val scroll = nodes().first { it.isScrollable }
        assertTrue(scroll.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))
        automation.waitForIdle(350, 4_000)
        assertEquals(pinned, location("核对拼写"))
        assertEquals(original, Rect().also { box -> nodes().first { it.isEditable }.getBoundsInScreen(box) })
        withDialogWindows {
            waitFor("focus spelling") {
                nodes().firstOrNull { it.isEditable }?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            }
            waitFor("spelling field focused") { nodes().any { it.isEditable && it.isFocused } }
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "schedule")
            }
            assertTrue(nodes().first { it.isEditable }.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
            automation.waitForIdle(500, 4_000)
            assertReachable("核对拼写")
            val area = Rect().also { requireNotNull(button("核对拼写")).getBoundsInScreen(it) }
            automation.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.let { keyboard ->
                assertFalse(Rect.intersects(area, Rect().also { keyboard.getBoundsInScreen(it) }))
            }
            proof("spelling-ime")
            clickText("核对拼写")
            find("拼写正确")
            automation.waitForIdle(450, 4_000)
            assertReachable("结束练习")
            val finish = location("结束练习")
            assertTrue(nodes().first { it.isScrollable }.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))
            automation.waitForIdle(350, 4_000)
            assertEquals(finish, location("结束练习"))
            clickText("结束练习")
            find("答对 1 / 1 词")
        }
    }

    private fun assertRatingButtonsAreNeutral() {
        automation.waitForIdle(350, 3_000)
        val screenshot = requireNotNull(automation.takeScreenshot())
        val pixels = screenshot.copy(Bitmap.Config.ARGB_8888, false)
        try {
            // Sample just inside the top edge, away from the text, border and rounded corners.
            val fills = listOf("不认识", "模糊", "记得").map { label ->
                val box = Rect().also { requireNotNull(button(label)).getBoundsInScreen(it) }
                val inset = (context.resources.displayMetrics.density * 5).toInt()
                Color.red(pixels.getPixel(box.centerX(), box.top + inset))
            }
            // Allow a focus overlay, but never suggest a default grade by inverting one button.
            assertTrue("Unequal rating backgrounds: $fills", fills.max() - fills.min() < 64)
        } finally {
            pixels.recycle()
            screenshot.recycle()
        }
    }

    @Test fun longCardKeepsActionsInPlaceAndAskRestoresTheReadingPosition() =
        exercise(dark = true, longCard = true, goal = 2) { _ ->
            clickText("开始学习")
            find("查看释义")
            automation.waitForIdle(350, 4_000)
            val reveal = location("查看释义")
            clickText("查看释义")
            val rating = location("不认识")
            val ask = location("问问这个词")
            assertTrue(kotlin.math.abs(reveal.centerY() - rating.centerY()) < rating.height())
            assertTrue(ask.top > rating.bottom)
            assertRatingButtonsAreNeutral()
            assertNull(node("忘记"))
            assertFalse(nodes().any { it.text?.contains("天后") == true })
            val scroll = nodes().first { it.isScrollable }
            assertTrue(scroll.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))
            waitFor("scrolled past word") { node("schedule") == null }
            assertEquals(ask, location("问问这个词"))
            assertEquals(rating, location("不认识"))
            // At 320 dp and 200% font this fixture spans dozens of viewports.
            find("词卡末尾", timeoutMillis = 60_000)
            automation.waitForIdle(250, 4_000)
            clickText("问问这个词")
            find("查看上下文")
            back()
            waitFor("restored last phrase") { nodes().any { it.text?.contains("词卡末尾") == true } }
            assertEquals(ask, location("问问这个词"))
            waitFor("ask focus") { button("问问这个词")?.isFocused == true }
            clickText("模糊")
            waitFor("next word at top") { node("deadline") != null }
            assertNotNull(node("查看释义"))
        }

    @Test fun reviewUsesForgotAndKeepsItsOwnCountWithNoSelectedBooks() = exercise(review = true) { db ->
        clickText("复习")
        clickText("查看释义")
        location("忘记")
        assertNull(node("不认识"))
        assertFalse(nodes().any { it.text?.contains("天后") == true })
        clickText("问问这个词")
        find("查看上下文")
        assertNull(button("词本"))
        back()
        waitFor("return to review") { button("问问这个词")?.isFocused == true }
        assertEquals(1, runBlocking { StudyRepository(db, context.assets).dashboard(LocalDate.now()) }.dueCount)
        clickText("忘记")
        clickText("返回今日")
        find("今天已复习 1 词")
        val state = runBlocking { StudyRepository(db, context.assets).dashboard(LocalDate.now()) }
        assertEquals(0, state.newCompleted)
        assertEquals(0, state.dueCount)
    }

    @Test fun endOfReviewCountsAllOfTodaysSessions() = exercise(goal = 3, review = true) { _ ->
        clickText("复习")
        repeat(2) {
            clickText("查看释义")
            clickText("记得")
        }
        find("2 / 3")
        back()
        clickText("复习")
        clickText("查看释义")
        clickText("记得")
        find("返回今日")
        waitFor("all reviews today") { node("今天已复习 3 词") != null }
        clickText("返回今日")
        find("今天已复习 3 词")
    }

    private fun button(label: String): AccessibilityNodeInfo? =
        generateSequence(node(label)) { it.parent }.firstOrNull { it.refresh() && it.isClickable }

    private fun assertReachable(label: String) {
        val minimum = 48 * context.resources.displayMetrics.density - 1
        waitFor("full-height $label") {
            val area = Rect()
            // Accessibility treats the current tab as selected rather than clickable.
            generateSequence(node(label)) { it.parent }.firstOrNull {
                it.refresh() && (it.isClickable || it.isSelected)
            }?.getBoundsInScreen(area)
            area.height() >= minimum
        }
    }

    @Test fun goalAndBreakActionsAreReachableWithoutScrollingAtLargeText() = exercise(language = "en") { _ ->
        val flags = automation.serviceInfo.flags
        try {
            // On API 26, changing the service flags invalidates the active window's nodes.
            // Enable interactive windows before waiting for the dialog, not after finding it.
            automation.serviceInfo = automation.serviceInfo.apply {
                this.flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            // On API 26 a stale main window may still expose the same label.
            // Wait for the test book and for window focus to settle before opening.
            find("校园与项目协作")
            automation.waitForIdle(300, 4_000)
            clickText("Daily goal")
            waitFor("goal field") { nodes().any { it.isEditable } }
            automation.waitForIdle(300, 4_000)
            assertReachable("Save goal")
            waitFor("goal field accepts focus") {
                nodes().firstOrNull { it.isEditable }?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            }
            waitFor("goal input focused") { nodes().any { it.isEditable && it.isFocused } }
            automation.waitForIdle(500, 4_000)
            assertReachable("Save goal")
            val keyboard = automation.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            if (keyboard != null) {
                val area = Rect().also { requireNotNull(button("Save goal")).getBoundsInScreen(it) }
                val ime = Rect().also { keyboard.getBoundsInScreen(it) }
                assertFalse("Save goal $area hidden by keyboard $ime", Rect.intersects(area, ime))
            }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ESCAPE)
            waitFor("goal focus restored") { button("Daily goal")?.isFocused == true }
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { this.flags = flags }
        }
        clickText("Start learning")
        clickText("Show meaning")
        clickText("Know")
        assertReachable("Continue learning")
        assertReachable("Take a break")
    }

    @Test fun failedAnswerKeepsTheRevealedCardForRetry() = exercise { db ->
        val sql = db.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER fail_rate BEFORE INSERT ON learning_events BEGIN SELECT RAISE(ABORT, 'full'); END")
        clickText("开始学习")
        clickText("查看释义")
        clickText("不认识")
        find("保存失败")
        assertNotNull(node("不认识"))
        sql.execSQL("DROP TRIGGER fail_rate")
        clickText("不认识")
        find("先休息")
        val snapshot = runBlocking { StudyRepository(db, context.assets).dashboard(LocalDate.now()) }
        assertEquals(1, snapshot.newCompleted)
    }

    @Test fun changedBookNoticeNamesOnlyBooksThatContributedPendingCards() =
        exercise(initialBooks = setOf("fixture-foundations", "fixture-everyday"), replacement = setOf(CampusPackId)) {
            waitFor("only the source of the one queued word") {
                node("基础高频词 还剩 1 词，接着学 校园与项目协作。") != null
            }
        }

    @Test fun changedBookNoticeExcludesCardsAlreadyInTheOriginalQueue() =
        exercise(goal = 200, initialBooks = setOf("fixture-foundations", "fixture-everyday"), replacement = setOf("fixture-everyday")) {
            waitFor("all sixteen unique words already queued") {
                node("基础高频词、日常场景词汇 还剩 16 词，学完后可再选书。") != null
            }
        }

    @Test fun invalidGoalCannotBeAppliedAndValidEditUpdatesThePendingPlan() = exercise(goal = 3) { db ->
        clickText("每日目标")
        find("新词数量")
        automation.waitForIdle(300, 4_000)
        fun setGoal(text: String) {
            val input = nodes().first { it.isEditable }
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            assertTrue(input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
            if (text.isNotEmpty()) waitFor("goal field reflects $text") {
                nodes().any { it.isEditable && it.text?.toString() == text.take(9) }
            }
        }
        for (value in listOf("", "0", "00000001234", "201")) {
            setGoal(value)
            waitFor("invalid goal $value") { button("保存目标")?.isEnabled == false }
        }
        proof("goal-invalid")
        setGoal("200")
        waitFor("maximum goal enabled") { button("保存目标")?.isEnabled == true }
        setGoal("1")
        clickText("保存目标")
        find("/  1")
        clickText("开始学习")
        find("schedule")
        clickText("查看释义")
        clickText("不认识")
        clickText("继续学习")
        find("deadline")
        val state = runBlocking { StudyRepository(db, context.assets).dashboard(LocalDate.now()) }
        assertEquals(1, state.dailyLimit)
        assertEquals(1, state.plan?.goal)
        assertEquals(2, state.pendingCount)
    }

    @Test fun firstReadingCanChooseABookAndResumePickingWords() = exercise(initialBooks = emptySet()) { db ->
        // A tall screen also shows the "今日阅读" shortcut, which opens a specific article.
        waitFor("reading tab") { button("阅读")?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true }
        clickText("选词与难度")
        clickText("选择目标词")
        waitFor("first-use book shortcut") { button("选择词书") != null }
        clickText("选择词书")
        clickText("A1 ·")
        clickText("完成 · 1")
        waitFor("level installed") { runBlocking { db.studyDao().selectedPackIds() == listOf("atlas-A1") } }
        clickText("今日词汇")
        find("这里还没有匹配的词")
        clickText("全部单词")
        val first = runBlocking { db.libraryDao().pick("*", "", 0, 1).single() }
        clickText(first.spelling)
        clickText("已选 1 / 12")
        find("修改选词")
        find(first.spelling)
    }

    @Test fun firstChatCanCancelBookSelectionWithoutChangingTheLibrary() = exercise(initialBooks = emptySet()) { db ->
        clickText("问答")
        clickText("带入单词")
        clickText("选择词书")
        clickText("大学")
        clickText("学习与交流")
        find("完成 · 1")
        back()
        find("词库还是空的")
        back()
        find("带入单词")
        assertTrue(runBlocking { db.studyDao().selectedPackIds() }.isEmpty())
        assertTrue(runBlocking { StudyRepository(db, context.assets).dashboard(LocalDate.now()).packs }.isEmpty())
    }

    @Test fun askingAboutASavedWordReturnsToItsActionWithoutRatingIt() = exercise(goal = 2, longCard = true) { db ->
        clickText("开始学习")
        clickText("收藏为生词")
        find("取消收藏")
        back()
        tap(location("词本"))
        clickText("生词")
        clickText("schedule")
        find("我的笔记", timeoutMillis = 60_000)
        automation.waitForIdle(500, 4_000)
        val before = location("问问这个词")
        clickText("问问这个词")
        find("查看上下文")
        automation.waitForIdle(350, 4_000)
        assertFalse("No keyboard until a tap", nodes().any { it.isEditable && it.isFocused })
        assertNull(button("词本"))
        back()
        waitFor("return to word") { button("问问这个词")?.isFocused == true }
        automation.waitForIdle(500, 4_000)
        assertEquals(before, location("问问这个词"))
        assertEquals(0, runBlocking { StudyRepository(db, context.assets).dashboard(LocalDate.now()) }.newCompleted)
    }

    @Test fun removingTheLastReferenceKeepsTheOldWordOpenForUndo() = exercise { db ->
        val backup = BackupRepository(db)
        val file = context.cacheDir.resolve("old-saved-word.tmp")
        try {
            runBlocking {
                val preview = backup.preview(instrumentation.context.assets.open("backup-2-mixed.json"), file)
                backup.restore(file, preview)
            }
        } finally {
            file.delete()
        }
        clickText("词本")
        clickText("生词")
        clickText("saved")
        clickText("取消收藏")
        waitFor("can save the same archived word again") { node("收藏为生词") != null }
        clickText("收藏为生词")
        find("取消收藏")
        clickText("取消收藏")
        waitFor("archived detail remains open") { node("收藏为生词") != null }
        back()
        find("在单词详情中收藏后")
        back()
        find("浏览词书")
    }

    @Test fun clearingAllBooksExplainsWhatRemainsAndRequiresExplicitCommit() =
        exercise(goal = 2, initialBooks = setOf("atlas-B1")) { db ->
            val repository = StudyRepository(db, context.assets)
            val before = runBlocking { repository.dashboard(LocalDate.now()) }
            withDialogWindows {
                fun clearDraft() {
                    clickText("在学词书")
                    find("完成 · 1")
                    clickText("大学")
                    clickText("学习与交流")
                    find("已排新词和复习安排都会保留")
                    assertReachable("取消全部在学")
                }
                clearDraft()
                back()
                waitFor("cancelled book selection") { button("在学词书") != null }
                assertEquals(before.selectedPackIds, runBlocking { db.studyDao().selectedPackIds() })
                clearDraft()
                clickText("取消全部在学")
                waitFor("cleared books") { runBlocking { db.studyDao().selectedPackIds().isEmpty() } }
            }
            val after = runBlocking { repository.dashboard(LocalDate.now()) }
            assertEquals(before.nextNewWord, after.nextNewWord)
            assertEquals(2, after.pendingCount)
        }

    @Test fun closingAnEditedNoteAllowsResumingAndDiscardLeavesSavedTextIntact() = exercise { db ->
        val word = runBlocking { StudyRepository(db, context.assets).dashboard(LocalDate.now()).nextNewWord!! }
        clickText("开始学习")
        clickText("收藏为生词")
        find("取消收藏")
        back()
        tap(location("词本"))
        clickText("生词")
        clickText("schedule")
        withDialogWindows {
            fun enter(value: String) {
                waitFor("note editor") { nodes().any { it.isEditable } }
                automation.waitForIdle(300, 4_000)
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
                }
                assertTrue(nodes().first { it.isEditable }.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
                waitFor("note text") { nodes().any { it.isEditable && it.text?.contains(value) == true } }
            }
            clickText("编辑笔记")
            enter("on schedule")
            clickText("取消")
            clickText("继续编辑")
            waitFor("unsaved note restored") { nodes().any { it.isEditable && it.text?.contains("on schedule") == true } }
            clickText("保存")
            waitFor("saved note") { runBlocking { db.journal().note(word.id).first() == "on schedule" } }
            clickText("编辑笔记")
            enter("new draft")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ESCAPE)
            clickText("放弃修改")
            waitFor("returned to saved note") { button("编辑笔记") != null && node("on schedule") != null }
            assertEquals("on schedule", runBlocking { db.journal().note(word.id).first() })
        }
    }

    @Test fun selectionPersistsAcrossSearchAndCategoriesUntilCancelledOrApplied() = exercise { db ->
        clickText("在学词书")
        waitFor("category buttons") { node("大学") != null }
        automation.waitForIdle(300, 4_000)
        assertReachable("全部")
        assertReachable("大学")
        clickText("大学")
        clickText("学习与交流")
        assertReachable("完成 · 2")
        val input = nodes().first { it.isEditable }
        assertTrue(input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "b2")
        }))
        waitFor("matching book") { nodes().none { it.text?.contains("学习与交流") == true } && nodes().any { it.text?.contains("新闻与讨论") == true } }
        clickText("新闻与讨论")
        clickText("全部")
        assertReachable("完成 · 3")
        val flags = automation.serviceInfo.flags
        try {
            automation.serviceInfo = automation.serviceInfo.apply {
                this.flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ESCAPE)
            waitFor("book focus restored") { button("在学词书")?.isFocused == true }
            assertEquals(listOf(CampusPackId), runBlocking { db.studyDao().selectedPackIds() })
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { this.flags = flags }
        }
        find("完成 · 1")
        clickText("大学")
        clickText("学习与交流")
        clickText("完成 · 2")
        waitFor("selection saved") { runBlocking { db.studyDao().selectedPackIds().size == 2 } }
        assertEquals(setOf(CampusPackId, "atlas-B1"), runBlocking { db.studyDao().selectedPackIds().toSet() })
    }

    @Test fun shelfKeepsItsFilterAndReturnsFocusToManageBooks() = exercise(initialBooks = setOf("atlas-B1")) { db ->
        clickText("词本")
        // The library summary counts the shelf, not only the books already installed.
        // Six levels plus three personal test fixtures, with B1 counted only once.
        find("共 9 本 · 在学 1 本")
        assertReachable("选择词书")
        assertReachable("导入词表")
        // A touch can open the dialog before the first hardware key (Escape).
        automation.waitForIdle(350, 4_000)
        tap(location("选择词书"))
        find("完成 · 1")
        val originalFlags = automation.serviceInfo.flags
        try {
            automation.serviceInfo = automation.serviceInfo.apply {
                flags = originalFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ESCAPE)
            waitFor("quick picker focus") { button("选择词书")?.isFocused == true }
            // Older Android may leave the dismissed dialog as the active accessibility window.
            assertTrue(requireNotNull(button("浏览词书")).performAction(AccessibilityNodeInfo.ACTION_CLICK))
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { flags = originalFlags }
        }
        clickText("大学")
        find("适合大学阶段")
        clickText("学习与交流")
        clickText("管理在学词书")
        waitFor("book dialog") { node("大学") != null && node("完成 · 1") != null }
        val flags = automation.serviceInfo.flags
        try {
            automation.serviceInfo = automation.serviceInfo.apply {
                this.flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ESCAPE)
            waitFor("manage focus") { button("管理在学词书")?.isFocused == true }
            back()
            waitFor("college restored") { nodes().any { it.text?.contains("适合大学阶段") == true } }
            assertTrue(nodes().none { it.text?.contains("A1 ·") == true })
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { this.flags = flags }
        }
        assertEquals(listOf("atlas-B1"), runBlocking { db.studyDao().selectedPackIds() })
    }
}
