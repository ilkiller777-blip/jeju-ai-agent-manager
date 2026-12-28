package app.moa.note.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.moa.note.data.Alerts
import app.moa.note.data.Appointment
import app.moa.note.data.Appointments
import app.moa.note.data.CalendarRepo
import app.moa.note.data.EventDetail
import app.moa.note.data.Picks
import app.moa.note.data.Remind
import app.moa.note.data.Target
import java.time.LocalDate
import java.time.LocalTime

private const val MEMO = "memo"
private const val EVENT = "event:"
private const val NEW = "new:"

/** 기록 화면의 "약속 시간과 알림". 달력은 저장 버튼을 눌러야 바뀐다. */
@Composable
fun AppointmentSection(
    info: Appointments,
    suggested: Pair<LocalDate, LocalTime?>?,
    onSave: (Target, LocalDate, LocalTime?, Picks, (String?) -> Unit) -> Unit,
    onAllowCalendar: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    // 열려 있는 편집: null(닫힘), "memo", "event:<id>", "new:<옛 일정 id 또는 0>", "choose"
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    var date by rememberSaveable { mutableStateOf<String?>(null) }
    var time by rememberSaveable { mutableStateOf<String?>(null) }
    var picks by rememberSaveable { mutableStateOf(Picks().encode()) }
    var calendar by rememberSaveable { mutableStateOf<Long?>(null) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var saving by rememberSaveable { mutableStateOf(false) }
    var pickDate by rememberSaveable { mutableStateOf(false) }
    var pickTime by rememberSaveable { mutableStateOf(false) }
    val ask = rememberNotifyRequest {}

    fun edit(what: String, day: LocalDate?, clock: LocalTime?, chosen: Picks = Picks()) {
        target = what
        date = day?.toString()
        time = clock?.toString()
        picks = chosen.encode()
        error = null
        saving = false
    }
    fun new(replaces: Long = 0) = edit("$NEW$replaces", suggested?.first, suggested?.second)

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("약속 시간과 알림", style = MaterialTheme.typography.titleLarge)
            val open = target
            if (open == null) {
                for (linked in info.events) {
                    val event = linked.event
                    if (event == null) {
                        Text(Appointment.NOT_FOUND, style = MaterialTheme.typography.bodyLarge)
                        BigButton("달력에 새로 넣기", { new(linked.id) }, filled = false)
                        continue
                    }
                    EventText(event)
                    when {
                        event.recurring -> Text("반복 일정은 여기서 바꾸지 않아요. 달력 앱에서 바꿔 주세요.", style = MaterialTheme.typography.bodyLarge)
                        !event.writable -> Text("이 달력은 읽기만 할 수 있어 바꿀 수 없어요.", style = MaterialTheme.typography.bodyLarge)
                        else -> BigButton("시간·알림 바꾸기", {
                            edit("$EVENT${event.id}", event.date, event.time, Alerts.fromMinutes(event.date, event.time, event.minutes))
                        })
                    }
                }
                info.note?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
                if (info.offerNew) BigButton("달력에 새로 넣기", { new() }, filled = false)
                if (info.needPermission) {
                    Text("달력 일정을 보려면 달력 사용을 허용해 주세요.", style = MaterialTheme.typography.bodyLarge)
                    BigButton("달력 사용 허용하기", onAllowCalendar, filled = false)
                }
                val first = info.alerts.firstOrNull()
                if (first != null) {
                    Text(
                        "모아 알림 · 약속 ${formatDate(first.date)} ${first.time?.let(::formatTime) ?: "(시간 없음)"}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    for (r in info.alerts) Text("• ${alertText(r)}", style = MaterialTheme.typography.bodyLarge)
                    BigButton("시간·알림 바꾸기", { edit(MEMO, first.date, first.time, Alerts.picksOf(info.alerts)) })
                    if (info.alerts.any { !it.fired }) AlertNotes(ask)
                }
                if (info.events.isEmpty() && first == null && info.note == null && !info.needPermission) {
                    BigButton("약속 시간·알림 넣기", { edit("choose", null, null) }, filled = false)
                }
                return@Column
            }
            if (open == "choose") {
                BigButton("달력에 넣기", { new() })
                BigButton("모아 알림만", { edit(MEMO, suggested?.first, suggested?.second) }, filled = false)
                TextButton({ target = null }, Modifier.heightIn(min = 56.dp)) { Text("그만두기") }
                return@Column
            }

            val day = date?.let(LocalDate::parse)
            val clock = time?.let(LocalTime::parse)
            val chosen = Picks.decode(picks)
            val shown = Alerts.resolve(prefs, chosen, clock != null)
            val inCalendar = open != MEMO
            val calendarId = calendar ?: prefs.getLong("calendar", -1).takeIf { id -> info.calendars.any { it.id == id } }
                ?: info.calendars.firstOrNull()?.id
            BigButton(day?.let { "날짜: ${formatDate(it)}" } ?: "날짜 넣기", { pickDate = true }, filled = false)
            if (day != null) {
                BigButton("시간: ${clock?.let(::formatTime) ?: "하루 종일"}", { pickTime = true }, filled = false)
                AlertPicker(day, clock, shown, {
                    picks = Alerts.choose(prefs, Picks.decode(picks), it, time != null).encode()
                    error = null
                }) {
                    picks = Alerts.hourPicked(prefs, shown).encode()
                    time = it.toString()
                    error = null
                }
                if (!inCalendar && Alerts.reminds(0, day, clock, shown, System.currentTimeMillis()).isNotEmpty()) AlertNotes(ask)
            }
            if (open.startsWith(NEW)) {
                if (CalendarRepo.canUse(context)) {
                    CalendarChooser(info.calendars, calendarId) { calendar = it }
                } else {
                    Text("달력에 넣으려면 달력 사용을 허용해 주세요.", style = MaterialTheme.typography.bodyLarge)
                    BigButton("달력 사용 허용하기", onAllowCalendar, filled = false)
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge) }
            BigButton(
                if (open.startsWith(NEW)) "달력에 넣기" else "바꾸기 저장",
                {
                    val to = when {
                        open == MEMO -> Target.Memo
                        open.startsWith(EVENT) -> Target.Event(open.removePrefix(EVENT).toLong())
                        else -> Target.NewEvent(calendarId!!, open.removePrefix(NEW).toLong().takeIf { it != 0L })
                    }
                    if (to == Target.Memo && shown != Picks(false, false)) ask()
                    if (open.startsWith(NEW)) prefs.edit().putLong("calendar", calendarId!!).apply()
                    saving = true
                    onSave(to, day!!, clock, shown) {
                        saving = false
                        error = it
                        if (it == null) target = null
                    }
                },
                enabled = day != null && !saving && (!open.startsWith(NEW) || calendarId != null),
            )
            TextButton({ target = null }, Modifier.heightIn(min = 56.dp)) { Text("그만두기") }

            fun move(newDay: LocalDate, newClock: LocalTime?) {
                if (day != null) picks = Alerts.moved(chosen, day to clock, newDay to newClock).encode()
                date = newDay.toString()
                time = newClock?.toString()
                error = null
            }
            if (pickDate) DatePick(day, { pickDate = false }) { move(it, clock) }
            if (pickTime) TimePick(clock, { pickTime = false }, { move(day!!, null) }) { move(day!!, it) }
        }
    }
}

@Composable
private fun EventText(event: EventDetail) {
    Text(
        "달력 · ${formatDate(event.date)} ${event.time?.let(::formatTime) ?: "하루 종일"}\n${event.title}",
        style = MaterialTheme.typography.titleMedium,
    )
    val picks = Alerts.fromMinutes(event.date, event.time, event.minutes)
    val lines = listOfNotNull("전날 오전 9시".takeIf { picks.day == true }, "약속 1시간 전".takeIf { picks.hour == true }) +
        picks.custom.map { "${formatDate(it.toLocalDate())} ${formatTime(it.toLocalTime())}" }
    Text(if (lines.isEmpty()) "알림 없음" else lines.joinToString("\n") { "• $it" }, style = MaterialTheme.typography.bodyLarge)
}

private fun alertText(r: Remind): String = alertLabel(r) + when {
    r.fired -> " · 지났어요"
    r.snooze != null -> " · ${formatTime(r.snooze.toTime())}에 다시 알려요"
    else -> ""
}
