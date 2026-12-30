package io.github.oungy.wordnest.ui.settings

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.oungy.wordnest.R
import io.github.oungy.wordnest.data.local.settings.notificationsAvailable
import io.github.oungy.wordnest.domain.clockLabel
import io.github.oungy.wordnest.ui.components.*
import io.github.oungy.wordnest.ui.theme.ControlShape
import io.github.oungy.wordnest.ui.theme.LocalGlass
import io.github.oungy.wordnest.ui.theme.LocalOptions

@Composable
internal fun ReminderSetting(change: (Int) -> Unit) {
    val minutes = LocalOptions.current.reminderMinutes
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = remember { FocusRequester() }
    var show by rememberSaveable { mutableStateOf(false) }
    var blocked by remember { mutableStateOf(false) }
    var declined by rememberSaveable { mutableStateOf(false) }
    var openFailed by remember { mutableStateOf(false) }
    var pending by rememberSaveable { mutableIntStateOf(-1) }
    RestoreSheetFocus(show, focus)
    LifecycleResumeEffect(minutes, show) {
        blocked = (show || minutes >= 0) && !notificationsAvailable(context)
        onPauseOrDispose {}
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (show && granted && notificationsAvailable(context) && pending in 0..1439) {
            change(pending)
            show = false
        } else { blocked = true; declined = true }
        pending = -1
    }
    ActionRow(stringResource(R.string.reminder), { openFailed = false; show = true }, Modifier.focusRequester(focus),
        detail = when {
            minutes < 0 -> stringResource(R.string.reminder_disabled)
            blocked -> clockLabel(minutes) + " · " + stringResource(R.string.reminder_blocked)
            else -> clockLabel(minutes)
        }, icon = Glyph.Bell)
    if (!show) return
    val initial = clockLabel(if (minutes < 0) 20 * 60 else minutes)
    var hour by rememberSaveable { mutableStateOf(initial.take(2)) }
    var minute by rememberSaveable { mutableStateOf(initial.takeLast(2)) }
    val h = hour.toIntOrNull()?.takeIf { it in 0..23 }
    val m = minute.toIntOrNull()?.takeIf { it in 0..59 }
    val valid = h != null && m != null
    val needPermission = Build.VERSION.SDK_INT >= 33 &&
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    fun save() {
        if (!show || pending >= 0) return
        val currentHour = hour.toIntOrNull()?.takeIf { it in 0..23 } ?: return
        val currentMinute = minute.toIntOrNull()?.takeIf { it in 0..59 } ?: return
        keyboard?.hide()
        val next = currentHour * 60 + currentMinute
        if (Build.VERSION.SDK_INT >= 33 && needPermission) {
            pending = next
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else if (notificationsAvailable(context)) {
            change(next)
            show = false
        } else blocked = true
    }
    WordNestSheet(stringResource(R.string.reminder), LocalGlass.current, { keyboard?.hide(); show = false }) {
        Caption(stringResource(R.string.reminder_preset))
        OptionStrip(listOf(480, 750, 1200), if (h != null && m != null) h * 60 + m else null,
            label = { clockLabel(it) }, onSelect = {
                keyboard?.hide()
                val time = clockLabel(it)
                hour = time.take(2)
                minute = time.takeLast(2)
            })
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(hour, { hour = it.filter(Char::isDigit).take(2) },
                Modifier.weight(1f), shape = ControlShape, singleLine = true, isError = h == null,
                label = { FieldLabel(stringResource(R.string.reminder_hour)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next))
            OutlinedTextField(minute, { minute = it.filter(Char::isDigit).take(2) },
                Modifier.weight(1f), shape = ControlShape, singleLine = true, isError = m == null,
                label = { FieldLabel(stringResource(R.string.reminder_minute)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done))
        }
        if (!valid) Caption(stringResource(R.string.reminder_range))
        Caption(stringResource(R.string.reminder_note))
        if (blocked && (declined || !needPermission || minutes >= 0)) {
            Caption(stringResource(R.string.reminder_blocked))
            val system = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            StudyButton(stringResource(R.string.reminder_open), {
                openFailed = try {
                    context.startActivity(system)
                    false
                } catch (_: ActivityNotFoundException) {
                    true
                } catch (_: SecurityException) {
                    true
                }
            }, Modifier.fillMaxWidth(), primary = false, icon = Glyph.Settings)
            if (openFailed) Notice(stringResource(R.string.reminder_no_settings), true)
        }
        StudyButton(stringResource(R.string.reminder_apply), ::save, Modifier.fillMaxWidth(),
            enabled = valid && (needPermission || !blocked) && pending == -1)
        if (minutes >= 0) {
            StudyButton(stringResource(R.string.reminder_off), {
                keyboard?.hide()
                if (show && pending < 0) change(-1)
                show = false
            }, Modifier.fillMaxWidth(), primary = false)
        }
    }
}
