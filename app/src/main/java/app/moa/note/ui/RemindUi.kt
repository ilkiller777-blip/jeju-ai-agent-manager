package app.moa.note.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.moa.note.data.Remind
import app.moa.note.notify.Alarms
import app.moa.note.notify.Notices
import java.time.LocalDate
import java.time.LocalTime

const val NO_ALERT = -1

/** 고를 수 있는 알림. 값은 기준 시각보다 몇 분 전인지. 시간이 없으면 기준은 그날 오전 9시. */
fun alertChoices(timed: Boolean): List<Pair<Int, String>> =
    if (timed) listOf(NO_ALERT to "알림 없음", 0 to "그 시각에", 10 to "10분 전", 30 to "30분 전", 60 to "1시간 전", 24 * 60 to "하루 전")
    else listOf(NO_ALERT to "알림 없음", 0 to "당일 오전 9시", 24 * 60 to "전날 오전 9시")

fun alertLabel(timed: Boolean, before: Int) = alertChoices(timed).firstOrNull { it.first == before }?.second ?: "알림 없음"

@Composable
fun AlertButton(prefix: String, timed: Boolean, chosen: Int, onChoose: (Int) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Box {
        BigButton("$prefix: ${alertLabel(timed, chosen)}", { open = true }, filled = false)
        DropdownMenu(open, { open = false }) {
            for ((value, label) in alertChoices(timed)) {
                DropdownMenuItem(text = { Text(label, style = MaterialTheme.typography.titleMedium) }, onClick = { open = false; onChoose(value) })
            }
        }
    }
}

/** 알림을 보낼 수 없거나 늦을 수 있으면 알린다. [ask]는 '알림 보내기' 허용 요청. */
@Composable
fun AlertNotes(ask: () -> Unit) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(Notices.allowed(context)) }
    var exact by remember { mutableStateOf(Alarms.exact(context)) }
    LifecycleResumeEffect(Unit) {
        allowed = Notices.allowed(context)
        exact = Alarms.exact(context)
        onPauseOrDispose {}
    }
    if (!allowed) {
        Text("알림을 보내려면 '알림' 허용이 필요해요. 허용하지 않으면 울리지 않아요.", style = MaterialTheme.typography.bodyLarge)
        TextButton(ask) { Text("알림 허용하기") }
    } else if (!exact && Build.VERSION.SDK_INT >= 31) {
        Text("지금은 알림이 몇 분 늦을 수 있어요. 정확히 울리려면 '알람 및 리마인더'를 허용해 주세요.", style = MaterialTheme.typography.bodyLarge)
        TextButton({
            open(context, Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.fromParts("package", context.packageName, null)))
        }) { Text("설정 열기") }
    }
}

private fun open(context: Context, intent: Intent) {
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
    }
}

/** 권한이 없으면 물어보고, 이미 거절해 창이 안 뜨면 알림 설정을 연다. */
@Composable
fun rememberNotifyRequest(onResult: (Boolean) -> Unit): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onResult(Notices.allowed(context)) }
    return {
        val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("askedNotify", false)) {
            prefs.edit().putBoolean("askedNotify", true).apply()
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else if (!Notices.allowed(context)) {
            open(context, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        }
    }
}

/** 기록 화면의 알림 보기·바꾸기. */
@Composable
fun RemindSection(
    remind: Remind?,
    suggested: Pair<LocalDate, LocalTime?>?,
    onSet: (LocalDate, LocalTime?, Int) -> Unit,
    onRemove: () -> Unit,
) {
    var editing by rememberSaveable { mutableStateOf(false) }
    var date by rememberSaveable { mutableStateOf<String?>(null) }
    var time by rememberSaveable { mutableStateOf<String?>(null) }
    var before by rememberSaveable { mutableStateOf(NO_ALERT) }
    var pickDate by rememberSaveable { mutableStateOf(false) }
    var pickTime by rememberSaveable { mutableStateOf(false) }
    val ask = rememberNotifyRequest {}

    if (remind != null) {
        val state = when {
            remind.snooze != null && !remind.fired -> "${formatTime(remind.snooze.toTime())}에 다시 알려요"
            remind.fired -> "알림 시각이 지났어요"
            else -> alertLabel(remind.time != null, remind.before)
        }
        Text(
            "알림: ${formatDate(remind.date)} ${remind.time?.let(::formatTime) ?: ""} · $state",
            style = MaterialTheme.typography.titleMedium,
        )
    }
    if (!editing) {
        BigButton(
            if (remind == null) "알림 넣기" else "알림 바꾸기",
            {
                date = (remind?.date ?: suggested?.first)?.toString()
                time = (if (remind != null) remind.time else suggested?.second)?.toString()
                before = remind?.before ?: if (time != null) 30 else 0
                editing = true
            },
            filled = false,
        )
        if (remind != null) BigButton("알림 지우기", onRemove, filled = false)
        if (remind != null && !remind.fired) AlertNotes(ask)
        return
    }
    val day = date?.let(LocalDate::parse)
    val clock = time?.let(LocalTime::parse)
    BigButton(day?.let { "날짜: ${formatDate(it)}" } ?: "날짜 넣기", { pickDate = true }, filled = false)
    if (day != null) {
        BigButton("시간: ${clock?.let(::formatTime) ?: "하루 종일"}", { pickTime = true }, filled = false)
        val chosen = if (alertChoices(clock != null).any { it.first == before }) before else 0
        AlertButton("알림", clock != null, chosen) {
            before = it
            if (it != NO_ALERT) ask()
        }
        val past = chosen != NO_ALERT &&
            Remind(0, day, clock, chosen).at(java.time.ZoneId.systemDefault()) <= System.currentTimeMillis()
        if (past) Text("이미 지난 시각이에요.", color = MaterialTheme.colorScheme.error)
        if (chosen != NO_ALERT) AlertNotes(ask)
        BigButton("알림 저장", {
            if (chosen == NO_ALERT) onRemove() else onSet(day, clock, chosen)
            editing = false
        }, enabled = !past)
    }
    TextButton({ editing = false }) { Text("그만두기") }

    if (pickDate) DatePick(day, { pickDate = false }) { date = it.toString() }
    if (pickTime) TimePick(clock, { pickTime = false }, { time = null }) { time = it.toString() }
}
