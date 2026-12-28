package app.moa.note.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.moa.note.DraftViewModel
import app.moa.note.data.CalendarRepo
import app.moa.note.notify.Notices
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

/** 공유 확인, 새 메모, 고치기에 함께 쓰는 화면. */
@Composable
fun DraftScreen(draft: DraftViewModel, onClose: () -> Unit) {
    val context = LocalContext.current
    val editing = draft.editId != null
    var askDiscard by rememberSaveable { mutableStateOf(false) }
    var denied by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // 권한만 받는다. 달력에 넣는 것은 사용자가 버튼을 다시 눌렀을 때.
        denied = !CalendarRepo.canUse(context)
        draft.refreshCalendars()
    }

    // 메모·고치기에서 실수로 나가면 글이 사라지지 않게 한 번 묻는다
    val typed = draft.source == "메모" || draft.source == "말로"
    val close = { if (!typed && !editing) onClose() else if (draft.dirty) askDiscard = true else onClose() }
    BackHandler { close() }

    val date = draft.date
    val memoAlert = date != null && !editing && !draft.calendarOnly
    val alert = draft.alert()
    var notify by remember { mutableStateOf(Notices.allowed(context)) }
    var saveAfterAsk by rememberSaveable { mutableStateOf(false) }
    val askNotify = rememberNotifyRequest {
        notify = it
        if (saveAfterAsk) {
            saveAfterAsk = false
            draft.save(toCalendar = false) // 거절해도 저장은 한다
        }
    }
    var canUse by remember { mutableStateOf(CalendarRepo.canUse(context)) }
    // 설정에서 권한을 바꾸고 돌아온 경우도 반영
    LifecycleResumeEffect(Unit) {
        canUse = CalendarRepo.canUse(context)
        notify = Notices.allowed(context)
        draft.refreshCalendars()
        onPauseOrDispose {}
    }
    val ready = !draft.saving && draft.savedId == null && draft.text.isNotBlank()

    Page(
        title = when {
            editing -> "고치기"
            draft.calendarOnly -> "달력에 넣기"
            draft.source == "메모" -> "새 메모"
            else -> "저장할까요?"
        },
        onBack = close,
        backText = "← 취소",
        bottom = {
            Surface(tonalElevation = 3.dp) {
                Column(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    draft.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (!editing && date != null) {
                        BigButton(
                            if (draft.calendarOnly) "달력에 넣기" else "달력에 넣고 저장",
                            {
                                if (!canUse) permission.launch(CalendarRepo.PERMISSIONS) else draft.save(toCalendar = true)
                            },
                            enabled = ready && (!canUse || draft.calendarId != null),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BigButton(
                            "취소",
                            close,
                            Modifier.weight(1f),
                            filled = false,
                        )
                        if (!draft.calendarOnly) BigButton(
                            when {
                                editing -> "저장"
                                !memoAlert -> "메모만 저장"
                                alert == NO_ALERT -> "메모만 저장 (알림 없음)"
                                !notify -> "메모만 저장 (알림 꺼짐)"
                                alert == 0 -> "메모만 저장 (${alertLabel(draft.time != null, 0)} 알림)"
                                else -> "메모만 저장 (알림 ${alertLabel(draft.time != null, alert)})"
                            },
                            {
                                // 처음이면 '알림' 허용부터 묻는다(안드로이드 13 이상)
                                val asked = context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
                                    .getBoolean("askedNotify", false)
                                if (memoAlert && alert != NO_ALERT && !notify && !asked && android.os.Build.VERSION.SDK_INT >= 33) {
                                    saveAfterAsk = true
                                    askNotify()
                                } else {
                                    draft.save(toCalendar = false)
                                }
                            },
                            Modifier.weight(2f),
                            enabled = ready,
                            filled = editing || date == null,
                        )
                    }
                }
            }
        },
    ) {
        // 말하기를 취소했거나 쓸 수 없으면 바로 글자를 칠 수 있게
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { if (draft.source == "말로" && draft.text.isEmpty()) focus.requestFocus() }
        OutlinedTextField(
            value = draft.text,
            onValueChange = draft::changeText,
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
            label = { Text("내용") },
            textStyle = MaterialTheme.typography.bodyLarge,
            minLines = 3,
            maxLines = if (editing) Int.MAX_VALUE else 8,
        )
        OutlinedTextField(
            value = draft.title,
            onValueChange = draft::changeTitle,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("제목") },
            singleLine = true,
        )
        if (!editing) WhenSection(draft)
        if (memoAlert) {
            AlertButton("메모 알림", draft.time != null, alert) {
                draft.chooseAlert(it)
                if (it != NO_ALERT && !notify) askNotify()
            }
            if (alert != NO_ALERT) AlertNotes(askNotify)
        }
        if (!editing && date != null) {
            if (!canUse) {
                Text("'${if (draft.calendarOnly) "달력에 넣기" else "달력에 넣고 저장"}'를 누르면 달력 사용을 허용할지 먼저 물어봐요.", style = MaterialTheme.typography.bodyLarge)
                if (denied) {
                    Text("허용하지 않아도 글은 저장할 수 있어요. 창이 안 뜨면 설정에서 켜 주세요.")
                    TextButton({
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                        )
                    }) { Text("휴대폰 설정 열기") }
                }
            } else {
                CalendarChooser(draft)
                ReminderChooser(draft)
            }
        }
    }

    if (askDiscard) {
        AlertDialog(
            onDismissRequest = { askDiscard = false },
            title = { Text("저장하지 않고 나갈까요?") },
            confirmButton = { TextButton({ askDiscard = false; onClose() }) { Text("나가기") } },
            dismissButton = { TextButton({ askDiscard = false }) { Text("계속 쓰기") } },
        )
    }
}

@Composable
private fun WhenSection(draft: DraftViewModel) {
    var pickDate by rememberSaveable { mutableStateOf(false) }
    var pickTime by rememberSaveable { mutableStateOf(false) }
    val date = draft.date
    val time = draft.time

    if (date == null) {
        BigButton("날짜 넣기", { pickDate = true }, filled = false)
    } else {
        BigButton("날짜: ${formatDate(date)}", { pickDate = true }, filled = false)
        BigButton("시간: ${time?.let(::formatTime) ?: "하루 종일"}", { pickTime = true }, filled = false)
        draft.guessed?.let {
            Text("말에 '$it'만 있어서 ${formatTime(time!!)}로 넣었어요. 다르면 시간을 눌러 바꿔 주세요.", style = MaterialTheme.typography.bodyLarge)
        }
        TextButton({ draft.pickDate(null) }, Modifier.heightIn(min = 48.dp)) { Text("날짜 빼기") }
    }

    if (pickDate) DatePick(date, { pickDate = false }) { draft.pickDate(it) }
    if (pickTime) TimePick(time, { pickTime = false }, { draft.pickTime(null) }) { draft.pickTime(it) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DatePick(initial: LocalDate?, onDismiss: () -> Unit, onPick: (LocalDate) -> Unit) {
    val state = rememberDatePickerState(
        initialSelectedDateMillis = (initial ?: LocalDate.now()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton({
                state.selectedDateMillis?.let { onPick(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                onDismiss()
            }) { Text("확인") }
        },
        dismissButton = { TextButton(onDismiss) { Text("취소") } },
    ) { DatePicker(state) }
}

/** [onAllDay]가 없으면 "하루 종일로"를 보이지 않는다. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimePick(initial: LocalTime?, onDismiss: () -> Unit, onAllDay: (() -> Unit)?, onPick: (LocalTime) -> Unit) {
    val state = rememberTimePickerState(initial?.hour ?: 9, initial?.minute ?: 0, is24Hour = false)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("시간") },
        text = {
            Column {
                TimeInput(state)
                if (onAllDay != null) TextButton({ onAllDay(); onDismiss() }) { Text("하루 종일로") }
            }
        },
        confirmButton = { TextButton({ onPick(LocalTime.of(state.hour, state.minute)); onDismiss() }) { Text("확인") } },
        dismissButton = { TextButton(onDismiss) { Text("취소") } },
    )
}

@Composable
private fun CalendarChooser(draft: DraftViewModel) {
    var open by rememberSaveable { mutableStateOf(false) }
    val chosen = draft.calendars.firstOrNull { it.id == draft.calendarId }
    if (chosen == null) {
        Text("쓸 수 있는 달력이 없어요. 달력 앱에서 계정을 먼저 확인해 주세요.")
        return
    }
    Box {
        BigButton("넣을 달력: ${chosen.name}", { open = true }, filled = false)
        DropdownMenu(open, { open = false }) {
            for (c in draft.calendars) {
                DropdownMenuItem(
                    text = { Column { Text(c.name); Text(c.account, style = MaterialTheme.typography.bodySmall) } },
                    onClick = { draft.chooseCalendar(c.id); open = false },
                )
            }
        }
    }
}

private val reminders = listOf(
    DraftViewModel.NO_REMINDER to "없음",
    10 to "10분 전",
    30 to "30분 전",
    60 to "1시간 전",
    24 * 60 to "하루 전",
)

@Composable
private fun ReminderChooser(draft: DraftViewModel) {
    var open by rememberSaveable { mutableStateOf(false) }
    // 시간이 없는데 "1시간 전"처럼 고르면 시간부터 묻는다
    var waiting by rememberSaveable { mutableStateOf<Int?>(null) }
    val timed = draft.time != null
    val label = if (!timed && draft.reminder != DraftViewModel.NO_REMINDER) "전날 오전 9시"
    else reminders.firstOrNull { it.first == draft.reminder }?.second ?: "없음"
    Box {
        BigButton("달력 알림: $label", { open = true }, filled = false)
        DropdownMenu(open, { open = false }) {
            for ((minutes, name) in reminders) {
                val before = !timed && minutes in 1..60
                val text = when {
                    before -> "$name (시간 정하기)"
                    !timed && minutes == 24 * 60 -> "전날 오전 9시"
                    else -> name
                }
                DropdownMenuItem(
                    text = { Text(text, style = MaterialTheme.typography.titleMedium) },
                    onClick = { open = false; if (before) waiting = minutes else draft.chooseReminder(minutes) },
                )
            }
        }
    }
    if (draft.reminderPassed()) Text("이 알림은 울릴 시각이 이미 지났어요. 다른 알림을 골라 주세요.", color = MaterialTheme.colorScheme.error)
    waiting?.let { minutes ->
        TimePick(null, { waiting = null }, null) {
            draft.pickTime(it)
            draft.chooseReminder(minutes)
        }
    }
}
