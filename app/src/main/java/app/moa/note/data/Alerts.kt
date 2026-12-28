package app.moa.note.data

import android.content.SharedPreferences
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** 알림에서 고른 것. 두 줄(전날 오전 9시, 1시간 전)의 null은 "아직 안 골라서 기본값". */
data class Picks(val day: Boolean? = null, val hour: Boolean? = null, val custom: List<LocalDateTime> = emptyList()) {
    /** 화면 상태에 담는 글. */
    fun encode() = (listOf(day, hour) + custom).joinToString(",")

    companion object {
        fun decode(text: String): Picks {
            val parts = text.split(",")
            return Picks(parts[0].toBooleanStrictOrNull(), parts[1].toBooleanStrictOrNull(), parts.drop(2).map(LocalDateTime::parse))
        }
    }
}

/** 메모 알림과 달력 알림이 함께 쓰는 규칙. */
object Alerts {
    /** [Remind.before]에 적는 "전날 오전 9시". */
    const val DAY_BEFORE = -2
    const val HOUR_BEFORE = 60
    const val MAX_CUSTOM = 3

    fun dayAt(date: LocalDate): LocalDateTime = date.minusDays(1).atTime(Remind.DAY_START)

    /** 안 고른 줄은 마지막 선택(시간 있는 것과 없는 것을 따로), 처음이면 시간이 있으면 1시간 전, 없으면 전날 9시. */
    fun resolve(prefs: SharedPreferences, picks: Picks, timed: Boolean): Picks {
        return picks.copy(
            day = picks.day ?: prefs.getBoolean(if (timed) "alert.timed.day" else "alert.allday.day", !timed),
            hour = timed && (picks.hour ?: prefs.getBoolean("alert.timed.hour", true)),
        )
    }

    /** 화면에서 바꾼 결과 [new]를 담는다. 두 줄을 켜고 끈 것만 기억한다. */
    fun choose(prefs: SharedPreferences, old: Picks, new: Picks, timed: Boolean): Picks {
        val shown = resolve(prefs, old, timed)
        if (new.day == shown.day && new.hour == shown.hour) return old.copy(custom = new.custom)
        val edit = prefs.edit()
        if (timed) edit.putBoolean("alert.timed.day", new.day == true).putBoolean("alert.timed.hour", new.hour == true)
        else edit.putBoolean("alert.allday.day", new.day == true)
        edit.apply()
        return Picks(new.day, if (timed) new.hour else old.hour, new.custom)
    }

    /**
     * 저장해 둔 약속을 [from]에서 [to]로 옮기면 직접 정한 알림도 같은 만큼 옮긴다("30분 전"으로 넣었던 것이 옛 시각에 남지 않게).
     * 하루 종일 ↔ 시간 일정으로 바꿀 때는 그대로 둔다.
     */
    fun moved(picks: Picks, from: Pair<LocalDate, LocalTime?>, to: Pair<LocalDate, LocalTime?>): Picks {
        if ((from.second == null) != (to.second == null)) return picks
        val by = Duration.between(start(from.first, from.second), start(to.first, to.second))
        return picks.copy(custom = picks.custom.map { it.plus(by) })
    }

    /** 시간이 없을 때 "1시간 전"을 눌러 시간을 정한 뒤. 보이던 줄은 그대로 두고 1시간 전만 기억한다. */
    fun hourPicked(prefs: SharedPreferences, shown: Picks): Picks {
        prefs.edit().putBoolean("alert.timed.hour", true).apply()
        return shown.copy(hour = true)
    }

    /** 고른 것 가운데 아직 지나지 않은 것만. 같은 시각은 하나로. [picks]는 [resolve]를 거친 것. */
    fun reminds(rec: Long, date: LocalDate, time: LocalTime?, picks: Picks, now: Long, zone: ZoneId = ZoneId.systemDefault()): List<Remind> =
        buildList {
            if (picks.day == true) add(Remind(rec, date, time, DAY_BEFORE))
            if (picks.hour == true && time != null) add(Remind(rec, date, time, HOUR_BEFORE))
            for (at in picks.custom) add(Remind(rec, date, time, 0, custom = at))
        }.filter { it.at(zone) > now }.distinctBy { it.at(zone) }

    /** 저장해 둔 메모 알림을 화면의 선택으로. 두 줄에 맞지 않는 것은 직접 정한 시각이 된다. */
    fun picksOf(reminds: List<Remind>, zone: ZoneId = ZoneId.systemDefault()): Picks {
        var day = false
        var hour = false
        val custom = mutableListOf<LocalDateTime>()
        for (r in reminds) {
            val snoozed = r.snooze != null && !r.fired
            when {
                !snoozed && r.isDayBefore -> day = true
                !snoozed && r.isHourBefore -> hour = true
                else -> custom.add(LocalDateTime.ofInstant(Instant.ofEpochMilli(r.at(zone)), zone))
            }
        }
        return Picks(day, hour, custom.distinct().sorted())
    }

    /** 달력 일정이 시작하는 때. 하루 종일은 그날 현지 0시. */
    private fun start(date: LocalDate, time: LocalTime?) = date.atTime(time ?: LocalTime.MIDNIGHT)

    /** 달력에 적을 "시작 몇 분 전". 음수면 달력에 적을 수 없는 알림. */
    fun minutes(date: LocalDate, time: LocalTime?, picks: Picks, now: Long, zone: ZoneId = ZoneId.systemDefault()): List<Int> {
        val start = start(date, time).atZone(zone).toInstant()
        return reminds(0, date, time, picks, now, zone)
            .map { Duration.between(Instant.ofEpochMilli(it.at(zone)), start).toMinutes().toInt() }.distinct()
    }

    /** 달력에 넣을 수 없는 선택이면 까닭. [max]는 그 달력이 받는 알림 수(모르면 0). */
    fun calendarError(date: LocalDate, time: LocalTime?, picks: Picks, now: Long, max: Int): String? {
        val minutes = minutes(date, time, picks, now)
        return when {
            time == null && minutes.any { it <= 0 } -> "이 알림은 시간을 정해야 넣을 수 있어요."
            minutes.any { it < 0 } -> "약속 시각보다 뒤의 알림은 달력에 넣을 수 없어요. 앞당기거나 빼 주세요."
            max > 0 && minutes.size > max -> "이 달력은 알림을 ${max}개까지만 넣을 수 있어요. 알림을 줄여 주세요."
            else -> null
        }
    }

    /** 달력 일정의 알림들을 화면의 선택으로. */
    fun fromMinutes(date: LocalDate, time: LocalTime?, minutes: List<Int>, zone: ZoneId = ZoneId.systemDefault()): Picks {
        val start = start(date, time).atZone(zone).toInstant()
        var day = false
        var hour = false
        val custom = mutableListOf<LocalDateTime>()
        for (m in minutes) {
            val at = LocalDateTime.ofInstant(start.minusSeconds(m * 60L), zone)
            when {
                at == dayAt(date) -> day = true
                time != null && m == HOUR_BEFORE -> hour = true
                else -> custom.add(at)
            }
        }
        return Picks(day, hour, custom.distinct().sorted())
    }
}
