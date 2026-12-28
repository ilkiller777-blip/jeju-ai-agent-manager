package app.moa.note.data

import android.content.Context
import app.moa.note.core.DateParser
import app.moa.note.notify.Alarms
import app.moa.note.notify.Finder
import app.moa.note.ui.formatDate
import app.moa.note.ui.formatTime
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** 기록에 이어진 달력 일정. [event]가 null이면 달력에서 지워진 것. */
data class Linked(val id: Long, val event: EventDetail?)

/** 기록 화면의 "약속 시간과 알림". */
data class Appointments(
    val events: List<Linked> = emptyList(),
    val alerts: List<Remind> = emptyList(),
    /** 0.4까지 저장한 일정을 찾지 못한 까닭 */
    val note: String? = null,
    /** "달력에 새로 넣기"를 보일지 */
    val offerNew: Boolean = false,
    val needPermission: Boolean = false,
    val calendars: List<CalendarInfo> = emptyList(),
)

sealed interface Target {
    /** 달력에 있는 그 일정을 바꾼다. */
    data class Event(val id: Long) : Target
    /** 달력에 새로 넣는다. [replaces]는 지워진 일정의 옛 연결. */
    data class NewEvent(val calendar: Long, val replaces: Long? = null) : Target
    /** 모아 알림만. */
    data object Memo : Target
}

/** [error]가 있으면 아무것도 바뀌지 않았다. [rec]은 (글을 고쳐 바뀌었을 수 있는) 기록 id. */
data class Changed(val rec: Long, val error: String? = null, val warning: String? = null)

object Appointment {
    const val NOT_FOUND = "달력에서 이 일정을 찾지 못했어요."

    private val LINE = Regex(
        """^\[일정] (?:(\d{4})년 )?(\d{1,2})월 (\d{1,2})일 \(.\) (?:(오전|오후) (\d{1,2}):(\d{2})|하루 종일)$""",
        RegexOption.MULTILINE,
    )

    /** "달력에 넣고 저장"이 글 끝에 적은 줄. 연도가 없으면 저장한 해. */
    private fun line(rec: Rec): Pair<MatchResult, Pair<LocalDate, LocalTime?>>? {
        val m = LINE.findAll(rec.body).lastOrNull() ?: return null
        val (year, month, day, half, hour, minute) = m.destructured
        return runCatching {
            val saved = Instant.ofEpochMilli(rec.ts).atZone(ZoneId.systemDefault()).year
            val date = LocalDate.of(year.toIntOrNull() ?: saved, month.toInt(), day.toInt())
            val time = if (half.isEmpty()) null else LocalTime.of(hour.toInt() % 12 + if (half == "오후") 12 else 0, minute.toInt())
            m to (date to time)
        }.getOrNull()
    }

    private class Expected(val title: String, val date: LocalDate, val time: LocalTime?, val anyTime: Boolean)

    /** 이 기록으로 달력에 넣었을 일정(0.4까지는 연결을 남기지 않았다). */
    private fun expected(store: Store, rec: Rec): List<Expected> {
        val written = line(rec)?.second?.let { (date, time) -> Expected(rec.title, date, time, false) }
        val found = store.founds(rec.id).filter { it.state == Found.ADDED }.map {
            // 확인 화면이 채우던 제목 그대로
            val spoken = LocalDateTime.ofInstant(Instant.ofEpochMilli(it.ts), ZoneId.systemDefault())
            val title = "${it.title} · ${DateParser.suggestTitle(it.sentence, spoken)}".take(40)
            Expected(title, it.date, it.time, it.time == null)
        }
        return listOfNotNull(written) + found
    }

    /** 달력을 지금 읽는다. 연결이 없는 옛 기록은 딱 하나만 맞을 때 잇는다. 달력은 바꾸지 않는다. */
    fun load(context: Context, store: Store, rec: Rec): Appointments {
        val alerts = store.reminds(rec.id)
        var links = store.links(rec.id)
        val expected = if (links.isEmpty()) expected(store, rec) else emptyList()
        if (!CalendarRepo.canUse(context)) {
            return Appointments(alerts = alerts, needPermission = links.isNotEmpty() || expected.isNotEmpty())
        }
        var ambiguous = false
        for (e in expected) {
            val matches = CalendarRepo.find(context, e.title, e.date, e.time, e.anyTime)
            if (matches.size == 1) store.link(rec.id, matches[0])
            if (matches.size > 1) ambiguous = true
        }
        links = store.links(rec.id)
        val missed = links.isEmpty() && expected.isNotEmpty()
        return Appointments(
            events = links.map { Linked(it, CalendarRepo.event(context, it)) },
            alerts = alerts,
            note = when {
                !missed -> null
                ambiguous -> "달력에 같은 일정이 여러 개라 어느 것인지 알 수 없어요. 달력 앱에서 바꿔 주세요."
                else -> NOT_FOUND
            },
            offerNew = missed && !ambiguous,
            calendars = CalendarRepo.writableCalendars(context),
        )
    }

    /** 사용자가 저장 버튼을 눌렀을 때만 부른다. [picks]는 [Alerts.resolve]를 거친 것. */
    fun change(
        context: Context,
        store: Store,
        rec: Rec,
        target: Target,
        date: LocalDate,
        time: LocalTime?,
        picks: Picks,
        now: Long = System.currentTimeMillis(),
    ): Changed {
        fun fail(why: String) = Changed(rec.id, why)
        return when (target) {
            Target.Memo -> {
                Alarms.replace(context, rec.id, Alerts.reminds(rec.id, date, time, picks, now), now)
                Changed(rec.id)
            }
            is Target.Event -> {
                if (!CalendarRepo.canUse(context)) return fail("달력 사용을 허용해 주세요.")
                // 화면을 연 뒤에 달라졌을 수 있어 다시 읽는다
                val event = CalendarRepo.event(context, target.id) ?: return fail(NOT_FOUND)
                if (event.recurring) return fail("반복 일정은 여기서 바꾸지 않아요. 달력 앱에서 바꿔 주세요.")
                if (!event.writable) return fail("이 달력은 읽기만 할 수 있어 바꿀 수 없어요.")
                Alerts.calendarError(date, time, picks, now, maxReminders(context, event.id))?.let { return fail(it) }
                if (!CalendarRepo.update(context, event, date, time, Alerts.minutes(date, time, picks, now))) {
                    return fail("바꾸지 못했어요. 달력 앱에서 확인해 주세요.")
                }
                runCatching { Changed(rewrite(context, store, rec, event.date to event.time, date, time)) }
                    .getOrElse { Changed(rec.id, warning = "달력은 바꿨지만 기록의 글은 고치지 못했어요.") }
            }
            is Target.NewEvent -> {
                val max = CalendarRepo.writableCalendars(context).firstOrNull { it.id == target.calendar }?.maxReminders ?: 0
                Alerts.calendarError(date, time, picks, now, max)?.let { return fail(it) }
                val times = CalendarRepo.times(date, time, ZoneId.systemDefault())
                val event = CalendarRepo.insert(context, target.calendar, rec.title, rec.body, times)
                    ?: return fail("달력에 넣지 못했어요. 다른 달력을 골라 보세요.")
                runCatching { store.link(rec.id, event) }.onFailure {
                    CalendarRepo.delete(context, event)
                    return fail("저장하지 못했어요. 저장 공간을 확인해 주세요.")
                }
                val failed = Alerts.minutes(date, time, picks, now).count { !CalendarRepo.addReminder(context, event, it) }
                var warning = if (failed > 0) "일정은 넣었지만 알림 ${failed}개는 넣지 못했어요." else null
                // 같은 날의 '찾은 약속'은 넣은 것으로 해서 한 번 더 넣지 않게 한다
                store.founds(rec.id).filter { it.state == Found.NEW && it.date == date }
                    .forEach { Finder.settle(context, it.id, Found.ADDED) }
                val new = runCatching {
                    target.replaces?.let { store.unlink(rec.id, it) }
                    rewrite(context, store, rec, line(rec)?.second, date, time)
                }.getOrElse {
                    warning = "달력에는 넣었지만 기록의 글은 고치지 못했어요."
                    rec.id
                }
                Changed(new, warning = warning)
            }
        }
    }

    private fun maxReminders(context: Context, event: Long): Int = CalendarRepo.calendarOf(context, event)
        ?.let { id -> CalendarRepo.writableCalendars(context).firstOrNull { it.id == id }?.maxReminders } ?: 0

    /** 글의 "[일정]" 줄과 '찾은 약속'의 날짜·시각을 맞춘다. [old]는 바꾸기 전. */
    private fun rewrite(
        context: Context,
        store: Store,
        rec: Rec,
        old: Pair<LocalDate, LocalTime?>?,
        date: LocalDate,
        time: LocalTime?,
    ): Long {
        if (old == date to time) return rec.id
        val added = store.founds(rec.id).filter { it.state == Found.ADDED }
        if (old != null) {
            (added.singleOrNull { it.date == old.first && (it.time == null || it.time == old.second) } ?: added.singleOrNull())
                ?.let { store.moveFound(it.id, date, time) }
        }
        val (match, written) = line(rec) ?: return rec.id
        if (written != old && store.links(rec.id).size != 1) return rec.id
        val saved = Instant.ofEpochMilli(rec.ts).atZone(ZoneId.systemDefault()).year
        var day = formatDate(date)
        if (date.year != saved && "년" !in day) day = "${date.year}년 $day"
        val body = rec.body.replaceRange(match.range, "[일정] $day ${time?.let(::formatTime) ?: "하루 종일"}")
        if (body == rec.body) return rec.id
        val new = store.edit(rec.id, rec.title, body) ?: return rec.id
        Alarms.moved(context, rec.id, new)
        return new
    }
}
