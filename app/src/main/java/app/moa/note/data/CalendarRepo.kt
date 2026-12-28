package app.moa.note.data

import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import android.provider.CalendarContract.Reminders
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/** [maxReminders]는 일정 하나에 받는 알림 수(모르면 0). */
data class CalendarInfo(val id: Long, val name: String, val account: String, val maxReminders: Int = 0)

/** 달력에서 지금 읽은 일정 하나. [time]이 없으면 하루 종일. [minutes]는 휴대폰 알림의 "몇 분 전". */
data class EventDetail(
    val id: Long,
    val title: String,
    val date: LocalDate,
    val time: LocalTime?,
    val length: Long,
    val recurring: Boolean,
    val writable: Boolean,
    val minutes: List<Int> = emptyList(),
)

data class CalEvent(val title: String, val detail: String, val begin: Long, val allDay: Boolean, val end: Long = begin)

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
            arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME, Calendars.MAX_REMINDERS),
            "${Calendars.CALENDAR_ACCESS_LEVEL} >= ${Calendars.CAL_ACCESS_CONTRIBUTOR}",
            null,
            "${Calendars.IS_PRIMARY} DESC, ${Calendars.CALENDAR_DISPLAY_NAME}",
        )?.use { c ->
            buildList {
                while (c.moveToNext()) add(
                    CalendarInfo(c.getLong(0), c.getString(1).orEmpty(), c.getString(2).orEmpty(), if (c.columnCount > 3) c.getInt(3) else 0),
                )
            }
        }.orEmpty()
    }

    /** 사용자가 확인 버튼을 눌렀을 때만 부른다. 만든 일정의 id, 실패하면 null. */
    fun insert(context: Context, calendarId: Long, title: String, description: String, times: EventTimes): Long? {
        val values = ContentValues().apply {
            put(Events.CALENDAR_ID, calendarId)
            put(Events.TITLE, title)
            put(Events.DESCRIPTION, description)
            put(Events.DTSTART, times.start)
            put(Events.DTEND, times.end)
            put(Events.EVENT_TIMEZONE, times.zone)
            put(Events.ALL_DAY, if (times.allDay) 1 else 0)
        }
        return runCatching { context.contentResolver.insert(Events.CONTENT_URI, values)?.let(ContentUris::parseId) }.getOrNull()
    }

    fun addReminder(context: Context, eventId: Long, minutes: Int): Boolean {
        val values = ContentValues().apply {
            put(Reminders.EVENT_ID, eventId)
            put(Reminders.MINUTES, minutes)
            put(Reminders.METHOD, Reminders.METHOD_ALERT)
        }
        return runCatching { context.contentResolver.insert(Reminders.CONTENT_URI, values) != null }.getOrDefault(false)
    }

    /** 방금 만든 일정을 되돌린다. */
    fun delete(context: Context, eventId: Long): Boolean = runCatching {
        context.contentResolver.delete(ContentUris.withAppendedId(Events.CONTENT_URI, eventId), null, null) > 0
    }.getOrDefault(false)

    /** 휴대폰에서 울리는 알림만 다룬다. 메일 알림과 '달력 기본값'은 건드리지 않는다. */
    private const val PHONE_REMINDERS = "${Reminders.EVENT_ID} = ? AND ${Reminders.METHOD} IN " +
        "(${Reminders.METHOD_DEFAULT}, ${Reminders.METHOD_ALERT}, ${Reminders.METHOD_ALARM}) AND ${Reminders.MINUTES} >= 0"

    /** 일정 하나. 지웠거나 읽을 수 없으면 null. */
    fun event(context: Context, id: Long, zone: ZoneId = ZoneId.systemDefault()): EventDetail? = runCatching {
        val resolver = context.contentResolver
        val found = resolver.query(
            ContentUris.withAppendedId(Events.CONTENT_URI, id),
            arrayOf(
                Events.TITLE, Events.DTSTART, Events.DTEND, Events.ALL_DAY, Events.RRULE, Events.RDATE,
                Events.ORIGINAL_ID, Events.CALENDAR_ACCESS_LEVEL, Events.DELETED,
            ),
            null, null, null,
        )?.use { c ->
            if (!c.moveToFirst() || c.getInt(8) != 0) return@use null
            val allDay = c.getInt(3) == 1
            val start = local(c.getLong(1), allDay, zone)
            EventDetail(
                id, c.getString(0).orEmpty(), start.toLocalDate(), start.toLocalTime().takeUnless { allDay },
                (c.getLong(2) - c.getLong(1)).coerceAtLeast(0),
                recurring = listOf(4, 5, 6).any { !c.getString(it).isNullOrEmpty() },
                writable = c.getInt(7) >= Calendars.CAL_ACCESS_CONTRIBUTOR,
            )
        }
        found?.copy(
            minutes = resolver.query(Reminders.CONTENT_URI, arrayOf(Reminders.MINUTES), PHONE_REMINDERS, arrayOf(id.toString()), null)
                ?.use { c -> buildList { while (c.moveToNext()) add(c.getInt(0)) } }!!,
        )
    }.getOrNull()

    /** 그 일정이 든 달력의 id. */
    fun calendarOf(context: Context, id: Long): Long? = runCatching {
        context.contentResolver.query(ContentUris.withAppendedId(Events.CONTENT_URI, id), arrayOf(Events.CALENDAR_ID), null, null, null)
            ?.use { if (it.moveToFirst()) it.getLong(0) else null }
    }.getOrNull()

    private fun local(millis: Long, allDay: Boolean, zone: ZoneId): LocalDateTime =
        LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), if (allDay) ZoneOffset.UTC else zone)

    /**
     * 제목이 똑같고 그 날짜·시각에 시작하는 일정의 id. [anyTime]이면 시각은 보지 않는다.
     * 그 밖에 [time]이 null이면 하루 종일 일정만.
     */
    fun find(context: Context, title: String, date: LocalDate, time: LocalTime?, anyTime: Boolean = false, zone: ZoneId = ZoneId.systemDefault()): List<Long> =
        runCatching {
            context.contentResolver.query(
                Events.CONTENT_URI,
                arrayOf(Events._ID, Events.DTSTART, Events.ALL_DAY),
                "${Events.TITLE} = ? AND ${Events.DELETED} = 0",
                arrayOf(title),
                null,
            )?.use { c ->
                buildList {
                    while (c.moveToNext()) {
                        val allDay = c.getInt(2) == 1
                        val start = local(c.getLong(1), allDay, zone)
                        if (start.toLocalDate() == date && (anyTime || start.toLocalTime().takeUnless { allDay } == time)) add(c.getLong(0))
                    }
                }
            }.orEmpty()
        }.getOrDefault(emptyList())

    /**
     * 사용자가 "바꾸기 저장"을 눌렀을 때만 부른다. 시각(바뀐 때만)과 알림을 한 번에 바꾸고, 하나라도 안 되면
     * 전부 그대로 둔다. 길이는 유지하고, 하루 종일 ↔ 시간 일정으로 바꿀 때만 하루/1시간이 된다.
     */
    fun update(context: Context, event: EventDetail, date: LocalDate, time: LocalTime?, minutes: List<Int>, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        val uri = ContentUris.withAppendedId(Events.CONTENT_URI, event.id)
        val ops = ArrayList<ContentProviderOperation>()
        if (date != event.date || time != event.time) {
            val times = times(date, time, zone)
            val same = (time == null) == (event.time == null) && event.length > 0
            ops += ContentProviderOperation.newUpdate(uri)
                .withValue(Events.DTSTART, times.start)
                .withValue(Events.DTEND, if (same) times.start + event.length else times.end)
                .withValue(Events.EVENT_TIMEZONE, times.zone)
                .withValue(Events.ALL_DAY, if (times.allDay) 1 else 0)
                .withExpectedCount(1)
                .build()
        }
        ops += ContentProviderOperation.newDelete(Reminders.CONTENT_URI)
            .withSelection(PHONE_REMINDERS, arrayOf(event.id.toString()))
            .build()
        for (m in minutes) {
            ops += ContentProviderOperation.newInsert(Reminders.CONTENT_URI)
                .withValue(Reminders.EVENT_ID, event.id)
                .withValue(Reminders.MINUTES, m)
                .withValue(Reminders.METHOD, Reminders.METHOD_ALERT)
                .build()
        }
        return runCatching { context.contentResolver.applyBatch(CalendarContract.AUTHORITY, ops) }.isSuccess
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
                arrayOf(Instances.TITLE, Instances.DESCRIPTION, Instances.EVENT_LOCATION, Instances.BEGIN, Instances.ALL_DAY, Instances.END),
                "${CalendarContract.Calendars.VISIBLE} = 1",
                null,
                "${Instances.BEGIN} DESC",
            )?.use { c ->
                buildList {
                    while (c.moveToNext()) {
                        val detail = listOfNotNull(c.getString(2), c.getString(1)).filter { it.isNotBlank() }.joinToString("\n")
                        add(CalEvent(c.getString(0).orEmpty(), detail, c.getLong(3), c.getInt(4) == 1, c.getLong(5)))
                    }
                }
            }.orEmpty()
        }.getOrDefault(emptyList())
    }
}
