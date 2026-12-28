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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.moa.note.data.Alerts
import app.moa.note.data.Picks
import app.moa.note.data.Remind
import app.moa.note.notify.Alarms
import app.moa.note.notify.Notices
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** 알림 하나를 말로. */
fun alertLabel(r: Remind): String = when {
    r.custom != null -> "${formatDate(r.custom.toLocalDate())} ${formatTime(r.custom.toLocalTime())}"
    r.isDayBefore -> "전날 오전 9시"
    r.isHourBefore -> "약속 1시간 전"
    r.time == null -> "당일 오전 9시"
    r.before == 0 -> "약속 시각에"
    r.before == 24 * 60 -> "하루 전"
    else -> "약속 ${r.before}분 전"
}

/**
 * 늘 펼쳐 보이는 알림 고르기. [picks]는 [Alerts.resolve]를 거친 것.
 * 시간이 없는데 "1시간 전"을 누르면 시간부터 묻고, 고르면 [onHourTime].
 */
@Composable
fun AlertPicker(
    date: LocalDate,
    time: LocalTime?,
    picks: Picks,
    onPicks: (Picks) -> Unit,
    onHourTime: (LocalTime) -> Unit,
) {
    var askTime by rememberSaveable { mutableStateOf(false) }
    // 직접 정하기: 고치는 자리(-1이면 새로)와 지금 묻는 것(날짜 → 시간)
    var editing by rememberSaveable { mutableStateOf(-1) }
    var askDate by rememberSaveable { mutableStateOf(false) }
    var pickedDate by rememberSaveable { mutableStateOf<String?>(null) }
    val now = LocalDateTime.now()

    Text("알림", style = MaterialTheme.typography.titleLarge)
    val dayPassed = Alerts.dayAt(date) <= now
    CheckRow("전날 오전 9시", picks.day == true && !dayPassed, !dayPassed, if (dayPassed) "이미 지났어요" else null) {
        onPicks(picks.copy(day = it))
    }
    val hourPassed = time != null && date.atTime(time).minusHours(1) <= now
    CheckRow(
        "약속 1시간 전",
        picks.hour == true && !hourPassed,
        !hourPassed,
        if (hourPassed) "이미 지났어요" else if (time == null) "누르면 시간부터 정해요" else null,
    ) {
        if (time == null) askTime = true else onPicks(picks.copy(hour = it))
    }
    picks.custom.forEachIndexed { i, at ->
        val passed = at <= now
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(!passed, { onPicks(picks.copy(custom = picks.custom.filterIndexed { n, _ -> n != i })) }, Modifier.size(56.dp))
            Column(Modifier.weight(1f).heightIn(min = 56.dp).clickable { editing = i; askDate = true }.padding(8.dp)) {
                Text("${formatDate(at.toLocalDate())} ${formatTime(at.toLocalTime())}", style = MaterialTheme.typography.titleMedium)
                Text(if (passed) "이미 지났어요 · 눌러서 바꾸기" else "눌러서 바꾸기", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    if (picks.custom.size < Alerts.MAX_CUSTOM) CheckRow("직접 정하기", false, true, "날짜와 시간을 골라요") { editing = -1; askDate = true }

    val chosen = picks.day == true || picks.hour == true || picks.custom.isNotEmpty()
    if (Alerts.reminds(0, date, time, picks, System.currentTimeMillis()).isEmpty()) {
        Text(
            if (chosen) "고른 알림의 시각이 모두 지났어요. 알림 없음" else "알림 없음",
            style = MaterialTheme.typography.titleMedium,
            color = if (chosen) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
    }
    if (time != null && picks.custom.any { it > date.atTime(time) }) {
        Text("약속 시각보다 뒤에 울리는 알림이 있어요.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge)
    }

    if (askTime) TimePick(null, { askTime = false }, null, onHourTime)
    val old = picks.custom.getOrNull(editing)
    if (askDate) DatePick(old?.toLocalDate() ?: date, { askDate = false }) { pickedDate = it.toString() }
    pickedDate?.let { day ->
        TimePick(old?.toLocalTime() ?: time, { pickedDate = null }, null) {
            val at = LocalDate.parse(day).atTime(it)
            val others = picks.custom.filterIndexed { n, _ -> n != editing }
            onPicks(picks.copy(custom = (others + at).distinct().sorted()))
        }
    }
}

@Composable
private fun CheckRow(label: String, checked: Boolean, enabled: Boolean, hint: String?, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked, null, Modifier.size(56.dp).padding(16.dp), enabled = enabled)
        Column(Modifier.padding(8.dp)) {
            val color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline
            Text(label, style = MaterialTheme.typography.titleMedium, color = color)
            if (hint != null) Text(hint, style = MaterialTheme.typography.bodyMedium, color = color)
        }
    }
}

/** 알림을 보낼 수 없거나 늦을 수 있으면 알린다. [ask]는 '알림 보내기' 허용 요청. */
@Composable
fun AlertNotes(ask: () -> Unit, lead: String = "") {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(Notices.allowed(context)) }
    var exact by remember { mutableStateOf(Alarms.exact(context)) }
    LifecycleResumeEffect(Unit) {
        allowed = Notices.allowed(context)
        exact = Alarms.exact(context)
        onPauseOrDispose {}
    }
    if (!allowed) {
        Text("${lead}알림을 보내려면 '알림' 허용이 필요해요. 허용하지 않으면 울리지 않아요.", style = MaterialTheme.typography.bodyLarge)
        TextButton(ask) { Text("알림 허용하기") }
    } else if (!exact && Build.VERSION.SDK_INT >= 31) {
        Text("${lead}지금은 알림이 몇 분 늦을 수 있어요. 정확히 울리려면 '알람 및 리마인더'를 허용해 주세요.", style = MaterialTheme.typography.bodyLarge)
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
