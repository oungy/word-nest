package io.github.oungy.wordnest.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.oungy.wordnest.BuildConfig
import io.github.oungy.wordnest.R
import io.github.oungy.wordnest.data.local.settings.EditPreferences
import io.github.oungy.wordnest.data.local.settings.ThemeMode
import io.github.oungy.wordnest.data.local.settings.Accent
import io.github.oungy.wordnest.ui.theme.LocalNight
import io.github.oungy.wordnest.ui.theme.palette
import io.github.oungy.wordnest.ui.components.*
import io.github.oungy.wordnest.ui.theme.ControlShape
import io.github.oungy.wordnest.ui.theme.LocalGlass
import io.github.oungy.wordnest.ui.theme.LocalOptions

internal enum class SettingsPage { Main, Display, Service, Data, Credits }

@Composable
internal fun SettingsScreen(
    modifier: Modifier, onBack: () -> Unit, open: (SettingsPage) -> Unit, saveFailed: Boolean,
    update: (EditPreferences) -> Unit,
) {
    val options = LocalOptions.current
    val triggers = remember { SettingsPage.entries.associateWith { FocusRequester() } }
    var previous by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    val input = LocalInputModeManager.current
    LaunchedEffect(Unit) {
        if (input.inputMode == InputMode.Keyboard) previous?.let { triggers.getValue(it).requestFocus() }
        previous = null
    }
    fun visit(page: SettingsPage) {
        previous = page
        open(page)
    }
    fun trigger(page: SettingsPage) = Modifier.focusRequester(triggers.getValue(page))
    Column(modifier, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        PageTitle(stringResource(R.string.settings), back = onBack)
        if (saveFailed) Notice(stringResource(R.string.settings_save_failed), true)
        Tile(inset = 0.dp, gap = 0.dp) {
            ActionRow(stringResource(R.string.screen_appearance), { visit(SettingsPage.Display) },
                trigger(SettingsPage.Display), icon = Glyph.Display,
                detail = stringResource(R.string.appearance) + " · " + stringResource(R.string.display_language) +
                    " · " + stringResource(R.string.reading_size))
            Line()
            ActionRow("DeepSeek", { visit(SettingsPage.Service) }, trigger(SettingsPage.Service), icon = Glyph.Ai,
                detail = stringResource(R.string.privacy_ai))
        }
        SectionLabel(stringResource(R.string.screen_learning))
        Tile(inset = 0.dp, gap = 0.dp) {
            ChooseSetting(stringResource(R.string.voice_setting),
                linkedMapOf("" to R.string.voice_default, "US" to R.string.voice_us, "GB" to R.string.voice_uk),
                options.voice, stringResource(R.string.voice_description), Glyph.Speaker) { update { copy(voice = it) } }
            Line()
            ToggleSetting(R.string.auto_speak, options.autoSpeak, R.string.auto_speak_note, Glyph.Read) {
                update { copy(autoSpeak = it) }
            }
            Line()
            ReminderSetting { update { copy(reminderMinutes = it) } }
        }
        SectionLabel(stringResource(R.string.screen_data))
        Tile(inset = 0.dp, gap = 0.dp) {
            ActionRow(stringResource(R.string.backup_title), { visit(SettingsPage.Data) }, trigger(SettingsPage.Data),
                detail = stringResource(R.string.import_book), icon = Glyph.Backup)
            Line()
            ActionRow(stringResource(R.string.screen_about), { visit(SettingsPage.Credits) }, trigger(SettingsPage.Credits),
                icon = Glyph.Leaf, detail = "WordNest  " + BuildConfig.VERSION_NAME)
        }
    }
}

@Composable
internal fun AppearanceScreen(
    modifier: Modifier, onBack: () -> Unit, saveFailed: Boolean, update: (EditPreferences) -> Unit,
) {
    val options = LocalOptions.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        PageTitle(stringResource(R.string.screen_appearance), back = onBack)
        if (saveFailed) Notice(stringResource(R.string.settings_save_failed), true)
        SectionLabel(stringResource(R.string.theme_label))
        OptionStrip(ThemeMode.entries, options.theme, label = {
            stringResource(when (it) {
                ThemeMode.System -> R.string.theme_system
                ThemeMode.Light -> R.string.theme_light
                ThemeMode.Dark -> R.string.theme_dark
            })
        }, onSelect = { update { copy(theme = it) } }, preview = { ThemePreview(it) })
        if (options.accent != Accent.Tide || options.landscape) {
            Tile(color = MaterialTheme.colorScheme.surfaceContainer, inset = 16.dp) {
                Caption(stringResource(R.string.new_look_note))
                StudyButton(stringResource(R.string.new_look), {
                    update { copy(accent = Accent.Tide, landscape = false) }
                }, Modifier.fillMaxWidth())
            }
        }
        Tile(inset = 0.dp, gap = 0.dp) {
            ChooseSetting(stringResource(R.string.accent),
                linkedMapOf(Accent.Tide to R.string.tide, Accent.Pine to R.string.pine, Accent.Berry to R.string.berry),
                options.accent, icon = Glyph.Display) { update { copy(accent = it) } }
            Line()
            ChooseSetting(stringResource(R.string.display_language),
                linkedMapOf("" to R.string.language_system, "zh-CN" to R.string.language_chinese,
                    "en" to R.string.language_english), options.language, icon = Glyph.TextSize) { update { copy(language = it) } }
            Line()
            ToggleSetting(R.string.landscape, options.landscape) { update { copy(landscape = it) } }
            Line()
            ToggleSetting(R.string.reduce_transparency, options.reduceTransparency, R.string.reduce_transparency_description) {
                update { copy(reduceTransparency = it) }
            }
        }
        SectionLabel(stringResource(R.string.reading))
        Tile {
            val highlight = MaterialTheme.colorScheme.primaryContainer
            val ink = MaterialTheme.colorScheme.onPrimaryContainer
            Text(androidx.compose.ui.text.buildAnnotatedString {
                append("The first train travels north, past the ")
                if (options.highlight) pushStyle(androidx.compose.ui.text.SpanStyle(background = highlight, color = ink))
                append("lake")
                if (options.highlight) pop()
                append(" and into the hills.")
            },
                fontFamily = FontFamily.Serif, fontSize = options.readingSize.sp,
                lineHeight = (options.readingSize * 1.6f).sp)
        }
        Tile(inset = 0.dp, gap = 0.dp) {
            ChooseSetting(stringResource(R.string.reading_size), readingSizes, options.readingSize) {
                update { copy(readingSize = it) }
            }
            Line()
            ToggleSetting(R.string.reading_highlight, options.highlight) { update { copy(highlight = it) } }
        }
    }
}

internal val readingSizes = linkedMapOf(17 to R.string.reading_small, 19 to R.string.reading_normal, 23 to R.string.reading_large)

@Composable
internal fun ToggleSetting(
    label: Int, value: Boolean, detail: Int? = null, icon: Glyph? = null, change: (Boolean) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).onFocusChanged { focused = it.isFocused }
            .pressFeedback(source, .987f).clip(ControlShape)
            .then(if (keyboardFocus(focused)) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, ControlShape) else Modifier)
            .toggleable(value, source, ripple(), role = Role.Switch, onValueChange = change)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null && !tightLayout()) ActionIcon(icon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(stringResource(label), style = MaterialTheme.typography.titleMedium)
            if (detail != null) Caption(stringResource(detail))
        }
        Switch(checked = value, onCheckedChange = null)
    }
}

@Composable
internal fun <T> ChooseSetting(
    title: String, choices: Map<T, Int>, current: T, description: String? = null, icon: Glyph? = null,
    select: (T) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    RestoreSheetFocus(open, focus)
    ActionRow(title, { open = true }, Modifier.focusRequester(focus),
        detail = stringResource(choices.getValue(current)), icon = icon)
    if (open) {
        WordNestSheet(title, LocalGlass.current, { open = false }) {
            if (description != null) Caption(description)
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((value, label) in choices) {
                    ChoiceRow(stringResource(label), current == value, { open = false; select(value) }) {
                        if (value is Accent) {
                            Box(Modifier.size(20.dp).background(palette(LocalNight.current, value).primary, CircleShape))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun CreditsScreen(modifier: Modifier, onBack: () -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PageTitle(stringResource(R.string.screen_about), back = onBack)
        Tile {
            Text("WordNest  " + BuildConfig.VERSION_NAME, style = MaterialTheme.typography.titleLarge)
            Caption(stringResource(R.string.screen_about_text))
            Text(stringResource(R.string.privacy_ai), style = MaterialTheme.typography.titleMedium)
            Caption(stringResource(R.string.privacy_detail))
            Line()
            Text(stringResource(R.string.code_license), style = MaterialTheme.typography.titleMedium)
            SelectionContainer {
                Text("https://github.com/oungy/word-nest", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary)
            }
        }
        SectionLabel(stringResource(R.string.screen_sources))
        Tile {
            Text(stringResource(R.string.credit_main), style = MaterialTheme.typography.titleMedium)
            Text("Word Atlas contributors — CC BY 4.0")
            Caption(stringResource(R.string.credit_note))
            SelectionContainer {
                Text("https://github.com/designfuchen/word-atlas\nhttps://creativecommons.org/licenses/by/4.0/",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            Line()
            Caption(stringResource(R.string.credit_local))
            Caption(stringResource(R.string.credit_user))
            Line()
            Caption(stringResource(R.string.review_credits))
        }
    }
}
