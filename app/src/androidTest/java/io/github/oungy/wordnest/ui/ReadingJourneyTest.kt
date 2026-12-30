package io.github.oungy.wordnest.ui

import android.os.Bundle
import android.os.Build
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
import io.github.oungy.wordnest.data.local.study.LibraryRepository
import io.github.oungy.wordnest.data.local.study.StudyDatabase
import io.github.oungy.wordnest.data.local.study.WordNote
import io.github.oungy.wordnest.data.local.study.seedFixtures
import io.github.oungy.wordnest.data.remote.deepseek.TutorService
import io.github.oungy.wordnest.data.security.ApiKeyStore
import io.github.oungy.wordnest.domain.chat.Prompt
import io.github.oungy.wordnest.ui.learning.StudyViewModel
import io.github.oungy.wordnest.ui.reading.PassageField
import io.github.oungy.wordnest.ui.theme.WordNestTheme
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReadingJourneyTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation get() = instrumentation.uiAutomation

    private class SlowStory : TutorService {
        val started = AtomicInteger()
        val stopped = AtomicInteger()
        override suspend fun models(key: String) = listOf("reading-fixture")
        override suspend fun complete(
            key: String, model: String, prompt: Prompt, reading: Boolean, onPart: (String) -> Unit,
        ): String {
            check(reading && prompt.messages.any { "aisle" in it.text })
            started.incrementAndGet()
            try {
                awaitCancellation()
            } finally {
                stopped.incrementAndGet()
            }
        }
    }

    private fun withReader(dark: Boolean, action: (StudyDatabase, SlowStory) -> Unit) {
        val context = instrumentation.targetContext
        val name = "reading-journey.db"
        context.deleteDatabase(name)
        val db = StudyDatabase.open(context, name)
        val service = SlowStory()
        val keys = ApiKeyStore(context, "wordnest.test.reading")
        try {
            keys.replace(UUID.randomUUID().toString(), listOf("reading-fixture"))
            runBlocking { db.seedFixtures() }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val factory = object : ViewModelProvider.Factory {
                        override fun <T : ViewModel> create(modelClass: Class<T>): T =
                            checkNotNull(modelClass.cast(StudyViewModel(activity.application, db, keys, service)))
                    }
                    val study = ViewModelProvider(activity, factory)["reading-test", StudyViewModel::class.java]
                    val prefs = PreferencesStore(activity)
                    study.refresh()
                    activity.setContent {
                        WordNestTheme(darkTheme = dark) {
                            WordNestApp(AppearancePreferences(language = "zh-CN"), prefs, study)
                        }
                    }
                }
                openTab("阅读")
                action(db, service)
            }
        } finally {
            keys.clear()
            if (db.isOpen) db.close()
            context.deleteDatabase(name)
        }
    }

    private fun visible() = automation.rootInActiveWindow?.let(::descendants)
        ?.filter { it.isVisibleToUser }.orEmpty()

    // "今日阅读" and "保存并阅读" are distinct actions on the same screen.
    private fun openTab(label: String, generating: Boolean = false) {
        val deadline = SystemClock.uptimeMillis() + 6000
        while (SystemClock.uptimeMillis() < deadline) {
            for (node in visible()) {
                // Some devices combine an in-progress tab's label and state.
                val matches = node.text?.toString() == label || node.contentDescription?.toString() == label ||
                    generating && (node.text?.contains(label) == true || node.contentDescription?.contains(label) == true ||
                        Build.VERSION.SDK_INT >= 30 && node.stateDescription?.contains("正在生成短文") == true)
                if (!matches) continue
                val button = generateSequence(node) { it.parent }.firstOrNull {
                    it.refresh() && it.isClickable && it.isEnabled
                }
                if (button?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) {
                    instrumentation.waitForIdleSync()
                    return
                }
            }
            SystemClock.sleep(60)
        }
        error("Could not activate tab $label, controls=" +
            visible().mapNotNull { (it.text ?: it.contentDescription)?.toString()?.take(24) }.toList())
    }

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("wordnestProof") != "yes") return
        automation.waitForIdle(400, 4_000)
        val image = automation.takeScreenshot()
        java.io.File(instrumentation.targetContext.cacheDir, "proof-$name.png").outputStream().use {
            check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
        }
        image.recycle()
    }

    private fun enter(node: AccessibilityNodeInfo, text: String) {
        check(node.refresh() && node.isEditable) { "Passage editor is no longer attached" }
        assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }))
        automation.waitForIdle(250, 3_000)
    }

    private fun assertSaveBlocked() {
        automation.waitForIdle(250, 3000)
        find("保存并阅读")
        val label = visible().first { it.text?.toString() == "保存并阅读" }
        assertTrue(generateSequence(label) { it.parent }.any { it.refresh() && !it.isEnabled })
    }

    @Test fun offlineWordListReturnsToFilterThenToTheArticle() = withReader(false) { _, service ->
        clickText("我的阅读")
        find("方便离线重读")
        clickText("离线短文")
        find("The Quiet Carriage")
        capture("offline-collection")
        clickText("The Quiet Carriage")
        find("On the first train")
        capture("article")
        clickText("文章查词")
        find("搜索") // The field uses a shorter label on narrow screens.
        automation.waitForIdle(300, 4_000)
        enter(visible().first { it.isEditable }, "tra")
        clickText("train")
        find("问问这个词")
        capture("article-definition")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        find("清除搜索")
        find("train")
        clickText("清除搜索")
        find("first")
        clickText("取消")
        automation.waitForIdle(350, 4_000)
        find("On the first train")
        assertEquals(0, service.started.get())
    }

    @Test fun removingAReadingWordFromNotebooksKeepsTheNoteAndFavorite() = withReader(true) { db, _ ->
        val library = LibraryRepository(db)
        val wordId = "aisle-noun"
        val title = "旅行阅读中第一次遇到的短语和单词"
        runBlocking {
            library.saveNotebook(null, title, wordId)
            library.saveNotebook(null, "车站对话", wordId)
            library.setSaved(wordId, true)
            db.journal().writeNote(WordNote(wordId, "An aisle seat"))
        }
        openTab("词本")
        find("选择词书")
        capture("notebooks")
        clickText("旅行阅读")
        clickText("词本更多操作")
        find("重命名词本")
        capture("notebook-actions")
        clickText("删除词本")
        find("学习记录都会保留")
        clickText("取消")
        clickText("添加或移除单词")
        // Both the page and modal show the word. Wait for the editable list.
        find("完成 · 1")
        automation.waitForIdle(300, 4_000)
        clickText("aisle")
        capture("notebook-clear")
        clickText("清空此词本的词条")
        find("词本还是空的")
        val afterOne = runBlocking { library.snapshot() }
        assertEquals(afterOne.notebooks.single { it.name == "车站对话" }.id,
            afterOne.memberships.single { it.wordId == wordId }.notebookId)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        clickText("车站对话")
        clickText("aisle")
        clickText("选择所属词本")
        find("完成 · 1")
        automation.waitForIdle(300, 4_000)
        clickText("车站对话")
        clickText("移出所有词本")
        find("这个词尚未加入词本")
        runBlocking {
            assertTrue(library.snapshot().memberships.none { it.wordId == wordId })
            assertTrue(db.libraryDao().isSaved(wordId).first())
            assertEquals("An aisle seat", db.journal().note(wordId).first())
        }
    }

    @Test fun rejectedPastesBlockSaveAcrossFieldsAndTabsUntilConfirmed() = withReader(false) { db, service ->
        clickText("粘贴短文")
        find("粘贴英文")
        automation.waitForIdle(300, 4_000)
        enter(visible().first { it.isEditable }, "On the train")
        // API 26 can expose the previous EditableText in a fresh hierarchy.
        // Keep the same editor for both edits. Verify the actual text from Room below.
        val body = visible().filter { it.isEditable }.elementAt(1)
        enter(body, "The train is quiet.")
        enter(body, "x".repeat(6001))
        find("保留当前正文")
        find("保存并阅读")
        automation.waitForIdle(250, 3000)
        enter(visible().last { it.isEditable }, "车厢很安静。")
        assertSaveBlocked()
        openTab("词本")
        find("选择词书")
        openTab("阅读")
        find("保留当前正文")
        assertSaveBlocked()
        capture("passage-rejected")
        enter(visible().last { it.isEditable }, "译".repeat(6001))
        clickText("保留当前正文")
        assertSaveBlocked()
        assertTrue(runBlocking { db.journal().articles().first().isEmpty() })
        clickText("保留当前译文")
        clickText("保存并阅读")
        find("展开译文")
        find("The train is quiet.")
        val saved = runBlocking {
            val id = db.journal().articles().first().single().id
            checkNotNull(db.journal().article(id))
        }
        assertEquals("On the train", saved.title)
        assertEquals("The train is quiet.", saved.body)
        assertEquals("车厢很安静。", saved.translation)
        assertEquals(0, service.started.get())
    }

    @Test fun correctingOneFieldDoesNotAcceptTheOtherRejectedInput() {
        val title = PassageField("Original", 160)
        val translation = PassageField("", 6000)
        title.edit("a".repeat(161))
        assertEquals("Original", title.text)
        translation.edit("译".repeat(6001))
        title.edit("a".repeat(160))
        assertFalse(title.blocked)
        assertTrue(translation.blocked)
        translation.edit("")
        assertTrue(translation.blocked)
        translation.edit("译".repeat(6000))
        assertFalse(translation.blocked)
        assertEquals(6000, translation.text.length)
    }

    @Test fun slowStorySurvivesTabsAndCanBeStoppedOrCancelledWithBack() = withReader(true) { db, service ->
        clickText("选词与难度")
        clickText("选择目标词")
        chooseFirstAisle()
        fun start(expected: Int) {
            clickText("生成并保存")
            find("返回会停止生成")
            val deadline = SystemClock.uptimeMillis() + 4000
            while (service.started.get() < expected && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(50)
            assertEquals(expected, service.started.get())
            assertTrue(visible().any { it.text?.toString() == "停止" })
        }
        start(1)
        capture("reading-wait")
        openTab("词本")
        find("选择词书")
        capture("reading-tab")
        openTab("阅读", generating = true)
        find("正在生成短文")
        clickText("停止")
        find("已停止本次请求")
        assertEquals(1, service.started.get())
        assertEquals(1, service.stopped.get())
        start(2)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        find("选词与难度")
        assertEquals(2, service.stopped.get())
        assertTrue(runBlocking { db.journal().articles().first().isEmpty() })
    }
}
