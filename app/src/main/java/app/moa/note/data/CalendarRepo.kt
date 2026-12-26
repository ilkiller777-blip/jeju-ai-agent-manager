package app.moa.note.data

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

data class CalendarInfo(val id: Long, val name: String, val account: String)

data class CalEvent(val title: String, val detail: String, val begin: Long, val allDay: Boolean)

data class EventTimes(val start: Long, val end: Long, val zone: String, val allDay: Boolean)

object CalendarRepo {
    val PERMISSIONS = arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)

    fun canRead(context: Context) = granted(context, Manifest.permission.READ_CALENDAR)

    fun canUse(context: Context) = PERMISSIONS.all { granted(context, it) }

    private fun granted(context: Context, permission: String) =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /** 시각이 없으면 하루 종일 일정(UTC 자정 기준), 있으면 현지 시간대의 1시간 일정. */
    fun times(date: LocalDate, time: LocalTime?, zone: ZoneId): EventTimes =
        if (time == null) {
            val start = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
            EventTimes(start, start + 86_400_000L, "UTC", true)
        } else {
            val start = date.atTime(time).atZone(zone).toInstant().toEpochMilli()
            EventTimes(start, start + 3_600_000L, zone.id, false)
        }

    /** 쓸 수 있는 달력 목록. 권한이 없으면 빈 목록. */
    fun writableCalendars(context: Context): List<CalendarInfo> {
        if (!canUse(context)) return emptyList()
        return context.contentResolver.query(
            Calendars.CONTENT_URI,
            arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME),
            "${Calendars.CALENDAR_ACCESS_LEVEL} >= ${Calendars.CAL_ACCESS_CONTRIBUTOR}",
            null,
            "${Calendars.IS_PRIMARY} DESC, ${Calendars.CALENDAR_DISPLAY_NAME}",
        )?.use { c ->
            buildList {
                while (c.moveToNext()) add(CalendarInfo(c.getLong(0), c.getString(1).orEmpty(), c.getString(2).orEmpty()))
            }
        }.orEmpty()
    }

    /** 사용자가 확인 버튼을 눌렀을 때만 부른다. */
    fun insert(context: Context, calendarId: Long, title: String, description: String, times: EventTimes): Boolean {
        val values = ContentValues().apply {
            put(Events.CALENDAR_ID, calendarId)
            put(Events.TITLE, title)
            put(Events.DESCRIPTION, description)
            put(Events.DTSTART, times.start)
            put(Events.DTEND, times.end)
            put(Events.EVENT_TIMEZONE, times.zone)
            put(Events.ALL_DAY, if (times.allDay) 1 else 0)
        }
        return runCatching { context.contentResolver.insert(Events.CONTENT_URI, values) != null }.getOrDefault(false)
    }

    fun events(context: Context, from: Long, until: Long): List<CalEvent> {
        if (!canRead(context)) return emptyList()
        val uri = Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, from)
            ContentUris.appendId(it, until - 1)
        }.build()
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(Instances.TITLE, Instances.DESCRIPTION, Instances.EVENT_LOCATION, Instances.BEGIN, Instances.ALL_DAY),
                "${CalendarContract.Calendars.VISIBLE} = 1",
                null,
                "${Instances.BEGIN} DESC",
            )?.use { c ->
                buildList {
                    while (c.moveToNext()) {
                        val detail = listOfNotNull(c.getString(2), c.getString(1)).filter { it.isNotBlank() }.joinToString("\n")
                        add(CalEvent(c.getString(0).orEmpty(), detail, c.getLong(3), c.getInt(4) == 1))
                    }
                }
            }.orEmpty()
        }.getOrDefault(emptyList())
    }
}
