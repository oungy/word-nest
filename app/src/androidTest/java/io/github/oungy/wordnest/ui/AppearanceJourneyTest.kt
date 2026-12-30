package io.github.oungy.wordnest.ui

import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.oungy.wordnest.MainActivity
import io.github.oungy.wordnest.R
import io.github.oungy.wordnest.data.local.settings.Accent
import io.github.oungy.wordnest.data.local.settings.AppearancePreferences
import io.github.oungy.wordnest.data.local.settings.EditPreferences
import io.github.oungy.wordnest.data.local.settings.ThemeMode
import io.github.oungy.wordnest.ui.settings.AppearanceScreen
import io.github.oungy.wordnest.ui.settings.ReminderSetting
import io.github.oungy.wordnest.ui.theme.LocalOptions
import io.github.oungy.wordnest.ui.theme.WordNestTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppearanceJourneyTest {
    @Test fun presetIsOnlyADraftAndInvalidTimeCannotBeSaved() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val saved = mutableStateOf(AppearancePreferences(reminderMinutes = 420))
        fun nodes() = focusedRoot()?.let(::descendants).orEmpty()
        fun hourField(hour: String, minute: String): AccessibilityNodeInfo {
            val deadline = SystemClock.uptimeMillis() + 5_000
            while (true) {
                val fields = nodes().filter { it.isEditable && it.refresh() && it.isVisibleToUser }.toList()
                val values = fields.map { it.text.toString() }
                if (values.size == 2 && values.containsAll(listOf(hour, minute))) {
                    return fields[values.indexOf(hour)]
                }
                check(SystemClock.uptimeMillis() < deadline) { "Expected $hour:$minute, fields=$values" }
                SystemClock.sleep(80)
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    WordNestTheme {
                        CompositionLocalProvider(LocalOptions provides saved.value) {
                            Column { ReminderSetting { saved.value = saved.value.copy(reminderMinutes = it) } }
                        }
                    }
                }
            }
            clickText(context.getString(R.string.reminder))
            clickText("12:30")
            instrumentation.uiAutomation.waitForIdle(300, 4_000)
            hourField("12", "30")
            assertEquals(420, saved.value.reminderMinutes)
            clickText(context.getString(R.string.cancel))
            find("07:00")
            clickText(context.getString(R.string.reminder))
            find("12:30")
            instrumentation.uiAutomation.waitForIdle(350, 4000)
            assertTrue(hourField("07", "00").performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "24")
            }))
            find(context.getString(R.string.reminder_range))
            val apply = context.getString(R.string.reminder_apply)
            find(apply)
            val button = nodes().first { it.text?.toString() == apply }
            assertFalse(button.isEnabled && button.parent?.isEnabled != false)
            assertEquals(420, saved.value.reminderMinutes)
            clickText(context.getString(R.string.cancel))
        }
    }

    @Test fun editsMadeBeforeTheNextFrameKeepTheirOrder() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pending = mutableListOf<EditPreferences>()
        val initial = AppearancePreferences(theme = ThemeMode.Light, reminderMinutes = 490)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    WordNestTheme {
                        CompositionLocalProvider(LocalOptions provides initial) {
                            Surface(Modifier.fillMaxSize()) {
                                AppearanceScreen(Modifier.verticalScroll(rememberScrollState()), {}, false) {
                                    pending.add(it)
                                }
                            }
                        }
                    }
                }
            }
            clickText(context.getString(R.string.theme_dark))
            clickText(context.getString(R.string.theme_system))
            clickText(context.getString(R.string.reduce_transparency))
            scenario.onActivity {
                assertEquals(3, pending.size)
                assertEquals(initial.copy(theme = ThemeMode.System, reduceTransparency = true),
                    pending.fold(initial) { old, edit -> old.edit() })
            }
        }
    }

    @Test fun applyingTheNewLookOnlyChangesTheAccentAndIllustration() {
        val initial = AppearancePreferences(
            theme = ThemeMode.Dark, accent = Accent.Berry, landscape = true, reduceTransparency = true,
            readingSize = 23, highlight = false, autoSpeak = true, voice = "US", reminderMinutes = 420,
        )
        val current = mutableStateOf(initial)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    val options = current.value
                    WordNestTheme(true, options.accent) {
                        CompositionLocalProvider(LocalOptions provides options) {
                            Surface(Modifier.fillMaxSize()) {
                                AppearanceScreen(Modifier.verticalScroll(rememberScrollState()), {}, false) {
                                    current.value = it(current.value)
                                }
                            }
                        }
                    }
                }
            }
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            clickText(context.getString(R.string.new_look))
            assertEquals(initial.copy(accent = Accent.Tide, landscape = false), current.value)
            clickText(context.getString(R.string.accent))
            clickText(context.getString(R.string.pine))
            assertEquals(Accent.Pine, current.value.accent)
        }
    }
}
