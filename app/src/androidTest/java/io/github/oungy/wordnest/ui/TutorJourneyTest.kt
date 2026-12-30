package io.github.oungy.wordnest.ui

import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.oungy.wordnest.MainActivity
import io.github.oungy.wordnest.data.local.settings.AppearancePreferences
import io.github.oungy.wordnest.data.local.settings.PreferencesStore
import io.github.oungy.wordnest.data.local.study.StudyDatabase
import io.github.oungy.wordnest.data.local.study.seedFixtures
import io.github.oungy.wordnest.data.remote.deepseek.TutorService
import io.github.oungy.wordnest.data.security.ApiKeyStore
import io.github.oungy.wordnest.domain.chat.Citation
import io.github.oungy.wordnest.domain.chat.SearchOutcome
import io.github.oungy.wordnest.domain.chat.WebEvidence
import io.github.oungy.wordnest.domain.chat.Effort
import io.github.oungy.wordnest.domain.chat.ModelInfo
import io.github.oungy.wordnest.domain.chat.Prompt
import io.github.oungy.wordnest.domain.chat.TokenUsage
import io.github.oungy.wordnest.ui.learning.StudyViewModel
import io.github.oungy.wordnest.ui.theme.WordNestTheme
import java.util.UUID
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TutorJourneyTest {
    private class LocalReplies : TutorService {
        var chats = 0
        var stories = 0
        @Volatile var checks = 0
        var longReply = false
        val requests = mutableListOf<String>()
        override suspend fun models(key: String) = listOf("ui-fixture")
        val efforts = mutableListOf<Effort>()
        val searched = mutableListOf<Effort>()
        val finishSearch = kotlinx.coroutines.CompletableDeferred<Unit>()
        override suspend fun search(
            key: String, model: ModelInfo, prompt: Prompt, effort: Effort, onThinking: () -> Unit,
            onUsage: (TokenUsage) -> Unit, onSearching: (Boolean) -> Unit, onPart: (String) -> Unit,
        ): Pair<String, WebEvidence> {
            check(model.id == "deepseek-flash")
            searched.add(effort)
            onSearching(true)
            finishSearch.await()
            onSearching(false)
            val first = "quiet 是形容词，常用来形容环境安静。"
            val second = "quite 是副词，可以表示程度。"
            val cited = first + "\n\n" + second
            val text = if (longReply) cited + "\n\n" + "A quiet afternoon.\n".repeat(48) else cited
            onPart(text)
            return text to WebEvidence(SearchOutcome.Cited, listOf(
                Citation("https://english.example.org/quiet", "Quiet · 形容词的用法", "2026-06-12", 0, first.length),
                Citation("https://dictionary.example.com/quite", "Quite · 程度副词", null,
                    first.length + 2, cited.length),
            ))
        }

        override suspend fun chat(
            key: String, model: ModelInfo, prompt: Prompt, effort: Effort,
            onThinking: () -> Unit, onUsage: (TokenUsage) -> Unit, onPart: (String) -> Unit,
        ): String {
            if (model.id != "deepseek-flash") return complete(key, model.id, prompt, false, onPart)
            check(prompt.messages.any { "quiet" in it.text })
            efforts.add(effort)
            if (efforts.size == 1) {
                onThinking()
                awaitCancellation()
            }
            return "quiet 表示安静，quite 表示相当。".also(onPart)
        }

        override suspend fun complete(
            key: String, model: String, prompt: Prompt, reading: Boolean, onPart: (String) -> Unit,
        ): String {
            if (prompt.messages.singleOrNull()?.text?.contains("noun nest") == true) {
                if (++checks == 1) awaitCancellation()
                return "A robin built a nest."
            }
            check(prompt.messages.any { it.text.contains("aisle") })
            requests.add(model)
            if (longReply) return (1..48).joinToString("\n\n") { "Example $it. Please keep the aisle clear." }
            if (reading) {
                stories++
                return """{"title":"Window or aisle","body":"I sat by the aisle and watched the passengers board the train.","translation":"我坐在过道边，看着乘客们上车。"}"""
            }
            if (++chats == 1) {
                onPart("第一段测试回复")
                awaitCancellation()
            }
            check(prompt.messages.none { it.text.contains("第一段测试回复") })
            return "Please keep the aisle clear."
        }
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation get() = instrumentation.uiAutomation

    private fun back() = instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)

    private fun nodes() = automation.rootInActiveWindow?.let(::descendants)
        ?.filter { it.isVisibleToUser }.orEmpty()

    private fun button(text: String): AccessibilityNodeInfo? {
        val label = nodes().firstOrNull { it.text?.toString() == text || it.contentDescription?.toString() == text }
        return generateSequence(label) { it.parent }.firstOrNull { it.refresh() && it.isClickable }
    }

    private fun waitUntil(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 6_000
        while (!condition()) {
            check(SystemClock.uptimeMillis() < deadline) { description }
            SystemClock.sleep(60)
        }
    }

    private fun withTutor(
        models: List<String> = listOf("ui-fixture"), dark: Boolean = false,
        refreshed: List<ModelInfo>? = null, action: (ApiKeyStore, LocalReplies) -> Unit,
    ) {
        val context = instrumentation.targetContext
        val name = "tutor-ui-test.db"
        context.deleteDatabase(name)
        val db = StudyDatabase.open(context, name)
        val keys = ApiKeyStore(context, "wordnest.test.ui")
        val service = LocalReplies()
        keys.preferEffort(Effort.Quick)
        try {
            if (models.isNotEmpty()) keys.replace(UUID.randomUUID().toString(), models) else keys.clear()
            if (refreshed != null) keys.replaceCatalog(UUID.randomUUID().toString(), refreshed)
            runBlocking { db.seedFixtures() }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val factory = object : ViewModelProvider.Factory {
                        override fun <T : ViewModel> create(modelClass: Class<T>): T =
                            checkNotNull(modelClass.cast(StudyViewModel(activity.application, db, keys, service)))
                    }
                    val study = ViewModelProvider(activity, factory)["fixture", StudyViewModel::class.java]
                    study.refresh()
                    val prefs = PreferencesStore(activity)
                    activity.setContent {
                        WordNestTheme(darkTheme = dark) { WordNestApp(AppearancePreferences(language = "zh-CN"), prefs, study) }
                    }
                }
                action(keys, service)
            }
        } finally {
            keys.clear()
            keys.preferEffort(Effort.Quick)
            if (db.isOpen) db.close()
            context.deleteDatabase(name)
        }
    }

    // Opt-in screenshots of synthetic conversations only, inside the debug app's cache.
    private fun captureFixture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("wordnestProof") != "yes") return
        automation.waitForIdle(450, 4_000)
        val image = automation.takeScreenshot()
        java.io.File(instrumentation.targetContext.cacheDir, "proof-$name.png").outputStream().use {
            check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
        }
        image.recycle()
    }

    @Test fun aRetiredModelRequiresAChoiceAndUnsupportedEffortsRemainDisabled() =
        withTutor(listOf("retired"), refreshed = listOf(
            ModelInfo("deepseek-flash", setOf(Effort.Quick, Effort.High)),
        )) { keys, service ->
            clickText("问答")
            clickText("quiet 和 quite")
            find("原模型已不可用")
            assertTrue(button("发送")?.isEnabled == false)
            clickText("选择模型")
            clickText("deepseek-flash")
            find("Flash")
            assertEquals("deepseek-flash", keys.config().model)
            clickText("Flash")
            find("当前模型暂不可用此档位")
            find("最高")
            assertTrue(button("最高")?.isEnabled == false)
            captureFixture("limited")
            clickText("深入")
            waitUntil("The selected effort and unsent question are retained") {
                button("深入")?.isEnabled == true &&
                    nodes().any { it.isEditable && it.text?.contains("quiet") == true }
            }
            assertTrue(service.efforts.isEmpty())
        }

    // Optional pixel-level check on the standard-size emulator, using text layout data
    // from accessibility rather than coordinates tied to one screenshot.
    private fun tapInlineReference(marker: String) {
        automation.waitForIdle(350, 4_000)
        val node = nodes().first { it.text?.contains(marker) == true }
        val digit = node.text.toString().indexOf(marker) + 1
        val key = AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY
        check(node.refreshWithExtraData(key, Bundle().apply {
            putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, digit)
            putInt(AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, 1)
        })) { "No character location" }
        @Suppress("DEPRECATION")
        val box = checkNotNull(node.extras.getParcelableArray(key)?.firstOrNull() as? android.graphics.RectF)
        val time = SystemClock.uptimeMillis()
        for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
            val event = android.view.MotionEvent.obtain(time, SystemClock.uptimeMillis(), action,
                box.centerX(), box.centerY(), 0)
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            check(automation.injectInputEvent(event, true))
            event.recycle()
        }
    }

    @Test fun searchEvidenceInLightMode() = webJourney(false)
    @Test fun searchEvidenceInDarkMode() = webJourney(true)

    private fun webJourney(night: Boolean) = withTutor(listOf("deepseek-flash"), dark = night) { keys, service ->
        val mode = if (night) "dark" else "light"
        clickText("问答")
        clickText("quiet 和 quite")
        clickText("Flash")
        clickText("深入")
        clickText("Flash")
        find("本次允许搜索")
        captureFixture("permission-$mode")
        clickText("本次允许搜索")
        waitUntil("Permission appears on header") { button("允许搜索") != null }
        captureFixture("ready-$mode")
        clickText("发送")
        find("正在搜索")
        captureFixture("search-$mode")
        service.finishSearch.complete(Unit)
        find("查看来源（2）")
        find("[1]")
        find("[2]")
        captureFixture("answer-$mode")
        assertEquals(Effort.High, keys.preferredEffort())
        assertTrue(button("允许搜索") == null)
        if (InstrumentationRegistry.getArguments().getString("wordnestLinks") == "yes") {
            tapInlineReference("[2]")
            find("dictionary.example.com")
            assertTrue(nodes().none { it.text?.contains("english.example.org") == true })
            captureFixture("inline-$mode")
            back()
            // Touch mode has no keyboard highlight. Check the original target is usable.
            waitUntil("Touch dismissal restores the chat") { button("查看来源（2）")?.isEnabled == true }
        }
        clickText("查看来源（2）")
        find("english.example.org")
        find("2026-06-12")
        captureFixture("source-$mode")
        find("dictionary.example.com")
        find("打开原文")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ESCAPE)
        waitUntil("Return to the full-size source button") { button("查看来源（2）")?.isFocused == true }
        clickText("会话历史")
        clickText("quiet 和 quite")
        clickText("查看来源（2）")
        find("english.example.org")
        back()
        clickText("新会话")
        find("深入")
        assertTrue(button("允许搜索") == null)
        assertEquals(listOf(Effort.High), service.searched)
        assertTrue(service.efforts.isEmpty())
        if (!night && InstrumentationRegistry.getArguments().getString("wordnestLinks") == "yes") {
            service.longReply = true
            clickText("quiet 和 quite")
            clickText("Flash")
            clickText("本次允许搜索")
            clickText("发送")
            find("[1]")
            automation.waitForIdle(450, 4_000)
            fun position(): Int {
                val paragraph = nodes().first { it.text?.contains("[1]") == true }
                return Rect().also(paragraph::getBoundsInScreen).top
            }
            val start = position()
            tapInlineReference("[1]")
            find("english.example.org")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ESCAPE)
            find("AI 讲解可能有误")
            automation.waitForIdle(450, 4_000)
            assertTrue(button("查看来源（2）") == null)
            assertEquals(start, position())
        }
    }

    @Test fun serviceCheckCanStopAndShowsItsOwnReplyNextToTheTrigger() = withTutor { _, service ->
        clickText("问答")
        clickText("DeepSeek 设置")
        clickText("发送测试问题")
        find("正在等待测试回复")
        waitUntil("One test request") { service.checks == 1 }
        clickText("停止")
        find("已停止本次请求")
        clickText("发送测试问题")
        find("A robin built a nest.")
        assertEquals(2, service.checks)
        assertTrue(service.requests.isEmpty())
    }

    @Test fun longRetryOnlySearchesWhenActuallyConfirmed() = withTutor(listOf("deepseek-flash")) { _, service ->
        clickText("问答")
        find("开启联网搜索")
        writeQuestion("quiet,\n".repeat(18) + "the final line")
        clickText("发送")
        find("正在思考")
        clickText("停止")
        find("未完成的回复")
        clickText("重试")
        find("展开完整问题")
        captureFixture("retry-long")
        clickText("展开完整问题")
        find("收起问题")
        clickText("收起问题")
        clickText("允许这次重试联网搜索")
        find("本次重试允许搜索")
        back()
        waitUntil("Cancel returns to the retry button") { button("重试")?.isEnabled == true }
        assertTrue(service.searched.isEmpty())
        clickText("重试")
        find("本次重试不开启搜索")
        clickText("允许这次重试联网搜索")
        find("本次重试允许搜索")
        clickText("确认发送")
        find("正在搜索")
        clickText("停止")
        assertEquals(listOf(Effort.Quick), service.searched)
        assertEquals(listOf(Effort.Quick), service.efforts)
    }

    @Test fun maximumEffortIsVisibleBeforeSendingWithKeyboard() = withTutor(listOf("deepseek-flash")) { keys, service ->
        clickText("问答")
        clickText("quiet 和 quite")
        clickText("Flash")
        clickText("最高")
        waitUntil("Model sheet closed") { button("最高")?.isEnabled == true && button("发送")?.isEnabled == true }
        assertTrue(nodes().first { it.isEditable }.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        automation.waitForIdle(500, 4_000)
        find("最高")
        captureFixture("effort-keyboard")
        val send = Rect().also(checkNotNull(button("发送"))::getBoundsInScreen)
        if (instrumentation.targetContext.resources.configuration.screenHeightDp < 480) {
            assertTrue("Max effort stays next to send in a short window", nodes().any {
                it.text?.contains("最高") == true &&
                    Rect().also(it::getBoundsInScreen).let { box -> box.centerY() in send.top..send.bottom }
            })
        }
        assertEquals(Effort.Max, keys.preferredEffort())
        assertTrue(service.efforts.isEmpty())
    }

    @Test fun stoppingSearchDoesNotEnableItForRetry() = withTutor(listOf("deepseek-flash")) { _, service ->
        clickText("问答")
        clickText("quiet 和 quite")
        clickText("Flash")
        clickText("本次允许搜索")
        clickText("发送")
        find("正在搜索")
        clickText("停止")
        find("本次联网问答未完成")
        clickText("重试")
        find("本次重试不开启搜索")
        clickText("确认发送")
        find("正在思考")
        clickText("停止")
        assertEquals(listOf(Effort.Quick), service.searched)
        assertEquals(listOf(Effort.Quick), service.efforts)
    }

    @Test fun thinkingStopsAndRetryNeedsConsentAtTheCurrentEffort() =
        withTutor(listOf("deepseek-flash", "deepseek-v4-pro"), dark = true) { _, service ->
            clickText("问答")
            clickText("quiet 和 quite")
            clickText("Flash")
            find("思考与模型")
            captureFixture("effort")
            find("最高")
            clickText("深入")
            waitUntil("Return to the effort selector") { button("深入")?.isFocused == true }
            clickText("发送")
            find("正在思考")
            assertTrue(button("深入")?.isEnabled == false)
            captureFixture("thinking")
            clickText("停止")
            find("未完成的回复")
            find("深入")
            clickText("重试")
            find("确认发送")
            captureFixture("retry")
            back()
            waitUntil("Cancel should return to retry") { button("重试")?.isFocused == true }
            clickText("重试")
            find("deepseek-flash · 深入")
            assertEquals(listOf(Effort.High), service.efforts)
            clickText("确认发送")
            find("quiet 表示安静")
            find("deepseek-flash · 深入")
            assertEquals(listOf(Effort.High, Effort.High), service.efforts)
        }

    @Test fun selectContextStopRetryReopenHistoryGenerateAndReadSavedArticle() =
        withTutor(listOf("ui-fixture", "deepseek-v4-pro")) { _, service ->
            clickText("问答")
            clickText("带入单词")
            chooseFirstAisle()
            clickText("这个词怎么用")
            assertTrue(nodes().first { it.isEditable }.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            automation.waitForIdle(450, 4_000)
            clickText("发送")
            find("第一段测试回复")
            waitUntil("Sending uncovers the navigation") { button("词本")?.isEnabled == true }
            assertTrue("The current request must keep its model", button("查看模型")?.isEnabled == false)
            clickText("停止")
            find("未完成的回复")
            clickText("查看模型")
            clickText("deepseek-v4-pro")
            find("V4 Pro")
            find("ui-fixture")
            clickText("重试")
            find("重新提问")
            assertEquals(1, service.chats)
            clickText("确认发送")
            find("Please keep the aisle clear.")
            clickText("会话历史")
            clickText("这个词怎么用")
            find("Please keep the aisle clear.")
            clickText("阅读")
            clickText("选词与难度")
            clickText("选择目标词")
            chooseFirstAisle()
            clickText("生成并保存")
            find("Window or aisle")
            find("覆盖 1 / 1")
            back()
            find("我的阅读")
            clickText("Window or aisle")
            clickText("展开译文")
            find("我坐在过道边")
            clickText("带着原文提问")
            find("选出文章里较难的一句")
            assertTrue("A contextual question has no bottom navigation", button("词本") == null)
            back()
            find("我坐在过道边")
            waitUntil("Return to the original article action") { button("带着原文提问")?.isFocused == true }
            assertEquals(2, service.chats)
            assertEquals(1, service.stories)
            assertEquals(listOf("ui-fixture", "deepseek-v4-pro", "deepseek-v4-pro"), service.requests)
        }

    @Test fun returningFromSettingsOrHistoryKeepsThePlaceInALongReply() = withTutor { _, service ->
        service.longReply = true
        clickText("问答")
        clickText("带入单词")
        chooseFirstAisle()
        clickText("这个词怎么用")
        clickText("发送")
        find("Example 1.")
        automation.waitForIdle(500, 4_000)
        fun awayFromStart() = nodes().any { it.text?.contains("Example 1.") == true } &&
            nodes().none { it.text?.toString() == "ui-fixture" }
        repeat(2) {
            assertTrue(nodes().first { it.isScrollable }.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))
            automation.waitForIdle(400, 4_000)
        }
        waitUntil("Scroll the answer away from its heading") { awayFromStart() }
        for (page in listOf("DeepSeek 设置", "会话历史")) {
            clickText(page)
            find(if (page == "会话历史") "这个词怎么用" else "验证并获取模型")
            back()
            find("AI 讲解可能有误")
            automation.waitForIdle(400, 4_000)
            assertTrue("Scrolled to the beginning after $page", awayFromStart())
        }
    }

    private fun writeQuestion(text: String) {
        waitUntil("Question editor") { nodes().any { it.isEditable } }
        assertTrue(nodes().first { it.isEditable }.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }))
        automation.waitForIdle(250, 3_000)
    }

    @Test fun rejectedPasteBlocksSendingAndDraftCanBeRecoveredFromHistory() = withTutor { _, service ->
        clickText("问答")
        val original = "Which seat is by the aisle?"
        writeQuestion(original)
        clickText("quiet 和 quite")
        find("用示例替换草稿")
        captureFixture("example-confirm")
        clickText("保留原文")
        waitUntil("Declining keeps the original") { nodes().any { it.isEditable && it.text?.toString() == original } }
        writeQuestion("x".repeat(2001))
        find("本次输入未生效")
        assertTrue(button("发送")?.isEnabled == false)
        captureFixture("question-rejected")
        clickText("新会话")
        clickText("会话历史")
        find("未发送的草稿")
        find(original)
        captureFixture("unsent-history")
        clickText("删除这份草稿")
        // Both the row and the sheet contain the title. Wait for the sheet's own
        // action before cancelling, otherwise Back can still target the history page.
        find("取消")
        find(original)
        clickText("取消")
        find("未发送的草稿")
        clickText(original)
        find("本次输入未生效")
        assertTrue(button("发送")?.isEnabled == false)
        clickText("保留原文")
        waitUntil("Explicit acknowledgement reenables send") { button("发送")?.isEnabled == true }
        assertTrue(nodes().any { it.isEditable && it.text?.toString() == original })
        assertTrue(service.requests.isEmpty())
    }

    @Test fun returningFromAnActiveArticleQuestionRestoresTheMainDraft() = withTutor(dark = true) { _, service ->
        clickText("问答")
        clickText("带入单词")
        chooseFirstAisle()
        find("查看上下文")
        val original = "Give me a synonym."
        writeQuestion(original)
        clickText("阅读")
        clickText("The Quiet Carriage")
        clickText("带着原文提问")
        find("选出文章里较难的一句")
        assertTrue(nodes().none { it.isEditable && it.text?.toString() == original })
        writeQuestion("Find the aisle.")
        clickText("发送")
        find("第一段测试回复")
        back()
        find("停止回复并返回")
        captureFixture("temporary-stop")
        clickText("继续等待")
        find("第一段测试回复")
        clickText("返回")
        clickText("停止并返回")
        find("带着原文提问")
        clickText("问答")
        find("查看上下文")
        find("aisle")
        waitUntil("Main input restored") { nodes().any { it.isEditable && it.text?.toString() == original } }
        assertTrue(nodes().none { it.text?.contains("第一段测试回复") == true })
        clickText("会话历史")
        find("Find the aisle.")
        clickText("删除这段会话")
        find("只删除本机会话")
        find("Find the aisle.")
        captureFixture("delete-title")
        back()
        assertEquals(1, service.chats)
    }

    @Test fun onlyTheSearchCapableFlashShowsThePermissionControl() =
        withTutor(listOf("deepseek-v4-flash", "deepseek-flash")) { keys, service ->
            clickText("问答")
            clickText("V4 Flash")
            clickText("切换模型")
            find("此版本不支持联网搜索")
            find("提问时可按次允许搜索")
            captureFixture("flash-pair")
            clickText("deepseek-flash")
            waitUntil("Choosing a supported model changes the header") { button("Flash")?.isEnabled == true }
            clickText("Flash")
            find("本次允许搜索")
            assertEquals("deepseek-flash", keys.config().model)
            assertTrue(service.requests.isEmpty())
        }

    @Test fun currentModelIsSeparateFromTheWarningAndChangesOnlyOnSelection() {
        val longId = "a-model-with-a-very-long-id-" + "x".repeat(48)
        withTutor(listOf("deepseek-v4-flash", "deepseek-v4-pro", longId)) { keys, service ->
            clickText("问答")
            find("AI 讲解可能有误")
            assertTrue("Model ID must not be glued to the warning",
                nodes().any { it.text?.toString() == "AI 讲解可能有误，请核对关键用法。" })
            clickText("quiet 和 quite")
            clickText("V4 Flash")
            find("思考与模型")
            find("当前模型列表没有 deepseek-flash")
            captureFixture("choices")
            find(longId)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ESCAPE)
            waitUntil("Restore focus to the model selector on Escape") {
                button("V4 Flash")?.isFocused == true
            }
            assertEquals("deepseek-v4-flash", keys.config().model)
            clickText("V4 Flash")
            clickText("deepseek-v4-pro")
            find("V4 Pro")
            assertEquals("deepseek-v4-pro", keys.config().model)
            clickText("V4 Pro")
            clickText(longId)
            find("查看模型")
            assertEquals(longId, keys.config().model)
            waitUntil("Keep the draft when switching models") {
                nodes().any { it.isEditable && it.text?.contains("quiet") == true }
            }
            assertEquals(0, service.chats)
        }
    }

    @Test fun inputDoesNotDropBelowItsRestingPositionWhenTheKeyboardCloses() = withTutor { _, _ ->
        clickText("问答")
        find("AI 讲解可能有误")
        val editor = nodes().first { it.isEditable }
        fun top(): Int {
            check(editor.refresh()) { "Editor was replaced during keyboard animation" }
            return Rect().also(editor::getBoundsInScreen).top
        }
        val initial = top()
        val cycles = InstrumentationRegistry.getArguments().getString("imeCycles")
            ?.toIntOrNull()?.coerceIn(1, 10) ?: 1
        repeat(cycles) { cycle ->
            assertTrue(editor.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            waitUntil("Input focus") { editor.refresh() && editor.isFocused }
            val tolerance = (2 * instrumentation.targetContext.resources.displayMetrics.density).toInt()
            // Accessibility can go idle before the IME has even started showing. Allow
            // a hardware keyboard with no bottom inset, but check actual geometry first.
            val opening = SystemClock.uptimeMillis() + 4_000
            while (top() >= initial - tolerance && SystemClock.uptimeMillis() < opening) {
                SystemClock.sleep(30)
            }
            if (cycles > 1) assertTrue("IME did not open in cycle ${cycle + 1}", top() < initial - tolerance)
            if (top() < initial - tolerance) {
                automation.waitForIdle(500, 4_000)
                waitUntil("The covered footer must be inaccessible") {
                    button("词本")?.isEnabled != true && nodes().none { it.text?.contains("AI 讲解") == true }
                }
                // Observe the transition itself. Waiting for idle first misses the 1B overshoot.
                back()
                // Animations on a busy emulator can outlast a fixed sampling window.
                // Check every sample, including the period after the field reaches rest.
                val until = SystemClock.uptimeMillis() + 5_000
                var stableSince = 0L
                while (SystemClock.uptimeMillis() < until) {
                    val position = top()
                    assertTrue("Input dropped from $initial to $position", position <= initial + tolerance)
                    val now = SystemClock.uptimeMillis()
                    if (position < initial - tolerance) stableSince = 0L
                    else if (stableSince == 0L) stableSince = now
                    else if (now - stableSince >= 400) break
                    SystemClock.sleep(10)
                }
                assertTrue("Input did not settle", stableSince > 0 && SystemClock.uptimeMillis() - stableSince >= 400)
            }
            // With a hardware keyboard the navigation and the composer should stay in place.
            assertEquals(initial.toDouble(), top().toDouble(), tolerance.toDouble())
            find("AI 讲解可能有误")
        }
        clickText("词本")
        find("选择词书")
    }

    @Test fun escapeClosesTheKeyboardWithoutLosingAMultilineDraft() = withTutor { _, service ->
        clickText("问答")
        find("AI 讲解可能有误")
        val editor = nodes().first { it.isEditable }
        val draft = (1..6).joinToString("\n") { "Example $it" }
        assertTrue(editor.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, draft)
        }))
        assertTrue(editor.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        automation.waitForIdle(500, 4_000)
        val cursor = draft.indexOf("Example 4")
        assertTrue(editor.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor + 7)
        }))
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ESCAPE)
        waitUntil("Esc reveals the tabs") { button("词本")?.isEnabled == true }
        assertTrue(editor.refresh())
        assertEquals(draft, editor.text.toString())
        assertEquals(cursor, editor.textSelectionStart)
        assertEquals(cursor + 7, editor.textSelectionEnd)
        assertEquals(0, service.chats)
    }

    @Test fun unconfiguredHeaderOpensSettingsWithoutSendingTheQuestion() = withTutor(emptyList()) { _, service ->
        clickText("问答")
        clickText("quiet 和 quite")
        val label = if (button("配置") != null) "配置" else "配置 DeepSeek"
        clickText(label)
        find("验证并获取模型", timeoutMillis = 3_000)
        back()
        find("AI 讲解可能有误")
        waitUntil("Return to the setup control") { button(label)?.isFocused == true }
        waitUntil("Retain the unsent question") {
            nodes().any { it.isEditable && it.text?.contains("quiet") == true }
        }
        assertEquals(0, service.chats)
    }
}
