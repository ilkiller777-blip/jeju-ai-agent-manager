package app.moa.note

import android.content.ContentValues
import app.moa.note.data.Alerts
import app.moa.note.data.Appointment
import app.moa.note.data.CalendarRepo
import app.moa.note.data.Found
import app.moa.note.data.Kind
import app.moa.note.data.Picks
import app.moa.note.data.Rec
import app.moa.note.data.Target
import app.moa.note.ui.formatDate
import app.moa.note.ui.formatTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
class AppointmentTest {
    private val app = RuntimeEnvironment.getApplication() as App
    private val store get() = app.store
    private val zone = ZoneId.systemDefault()
    private val day = LocalDate.now().plusDays(10)
    private val three = LocalTime.of(15, 0)
    private lateinit var calendar: FakeCalendar

    @Before fun setUp() {
        calendar = Robolectric.setupContentProvider(FakeCalendar::class.java, "com.android.calendar")
        shadowOf(app).grantPermissions(*CalendarRepo.PERMISSIONS)
    }

    /** 0.4까지 저장한 모습: 달력 일정과 "[일정]" 줄은 있고 연결은 없다. */
    private fun old(title: String = "견적 회의", date: LocalDate = day, time: LocalTime? = three): Rec {
        val line = "[일정] ${formatDate(date)} ${time?.let(::formatTime) ?: "하루 종일"}"
        val id = store.insert(System.currentTimeMillis(), Kind.EVENT, title, "메모", "견적 얘기\n\n$line")
        return store.get(id)!!
    }

    private fun event(title: String = "견적 회의", date: LocalDate = day, time: LocalTime? = three, extra: ContentValues.() -> Unit = {}): Long {
        val id = CalendarRepo.insert(app, 1, title, "", CalendarRepo.times(date, time, zone))!!
        calendar.events.getValue(id).extra()
        return id
    }

    private fun start(id: Long) = calendar.events.getValue(id).getAsLong("dtstart")
    private fun millis(date: LocalDate, time: LocalTime) = date.atTime(time).atZone(zone).toInstant().toEpochMilli()
    private fun change(rec: Rec, target: Target, date: LocalDate, time: LocalTime?, picks: Picks = Picks(false, true)) =
        Appointment.change(app, store, rec, target, date, time, picks)

    @Test fun oldRecordIsLinkedOnlyWhenExactlyOneEventMatches() {
        val rec = old()
        val id = event()
        event(title = "다른 일")
        event(time = LocalTime.of(16, 0))
        val info = Appointment.load(app, store, rec)
        assertEquals(listOf(id), store.links(rec.id))
        assertEquals("견적 회의", info.events.single().event!!.title)
        assertNull(info.note)
    }

    @Test fun noneOrSeveralMatchesAreNeverTouched() {
        val none = Appointment.load(app, store, old())
        assertEquals(Appointment.NOT_FOUND to true, none.note to none.offerNew)
        event()
        event()
        val rec = old()
        val many = Appointment.load(app, store, rec)
        assertTrue("여러 개" in many.note!! && !many.offerNew)
        assertTrue(store.links(rec.id).isEmpty() && many.events.isEmpty())
    }

    @Test fun oldAllDayAndFoundRecordsAreRecognised() {
        val allDay = old("장날", time = null)
        val a = event("장날", time = null)
        Appointment.load(app, store, allDay)
        assertEquals(listOf(a), store.links(allDay.id))
        val msg = store.insert(System.currentTimeMillis(), Kind.MSG, "홍길동", "카카오톡", "내일 3시에 만나요")
        store.setFound(store.addFound(msg, day, three, "내일 3시에 만나요"), Found.ADDED)
        val b = event("홍길동 · 만나요")
        Appointment.load(app, store, store.get(msg)!!)
        assertEquals(listOf(b), store.links(msg))
    }

    @Test fun changingKeepsOneEventItsLengthAndReplacesPhoneReminders() {
        val rec = old()
        val id = event { put("dtend", getAsLong("dtstart") + 7_200_000) }
        calendar.rows += Triple(id, 30, 1)
        calendar.rows += Triple(id, 10, 2) // 메일 알림은 그대로
        Appointment.load(app, store, rec)
        val info = Appointment.load(app, store, rec).events.single().event!!
        val prefill = Alerts.fromMinutes(info.date, info.time, info.minutes)
        assertEquals(Picks(false, false, listOf(day.atTime(14, 30))), prefill)
        val next = day.plusDays(1)
        val done = change(rec, Target.Event(id), next, LocalTime.of(16, 0), Picks(true, true, prefill.custom))
        assertNull(done.error)
        assertEquals(1, calendar.events.size)
        assertEquals(millis(next, LocalTime.of(16, 0)), start(id))
        assertEquals(start(id) + 7_200_000, calendar.events.getValue(id).getAsLong("dtend"))
        // 직접 정한 시각은 그대로라 새 시작에서 다시 센다
        assertEquals(listOf(10, 31 * 60, 60, 25 * 60 + 30), calendar.reminders)
        val saved = store.get(done.rec)!!
        assertEquals("견적 얘기\n\n[일정] ${formatDate(next)} 오후 4:00", saved.body)
        assertEquals(listOf(id), store.links(done.rec))
        assertTrue(done.rec != rec.id)
    }

    @Test fun movingTheAppointmentMovesItsOwnAlertsToo() {
        val p = Picks(false, true, listOf(day.atTime(14, 30)))
        val next = day.plusDays(1)
        assertEquals(listOf(next.atTime(15, 30)), Alerts.moved(p, day to three, next to LocalTime.of(16, 0)).custom)
        assertEquals(p, Alerts.moved(p, day to three, next to null))
    }

    @Test fun allDayAndTimedBothWays() {
        val rec = old(time = null)
        val id = event(time = null)
        Appointment.load(app, store, rec)
        val timed = change(rec, Target.Event(id), day, three)
        assertEquals(millis(day, three), start(id))
        val v = calendar.events.getValue(id)
        assertEquals(0 to zone.id, v.getAsInteger("allDay") to v.getAsString("eventTimezone"))
        assertEquals(start(id) + 3_600_000, v.getAsLong("dtend"))
        val back = change(store.get(timed.rec)!!, Target.Event(id), day, null, Picks(true, false))
        assertNull(back.error)
        assertEquals(day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(), start(id))
        assertEquals(1 to "UTC", v.let { calendar.events.getValue(id).let { e -> e.getAsInteger("allDay") to e.getAsString("eventTimezone") } })
        assertEquals(listOf(900), calendar.reminders)
        assertTrue(store.get(back.rec)!!.body.endsWith("하루 종일"))
    }

    @Test fun failureChangesNothing() {
        val rec = old()
        val id = event()
        calendar.rows += Triple(id, 30, 1)
        Appointment.load(app, store, rec)
        val before = start(id)
        calendar.batchFails = true
        val done = change(rec, Target.Event(id), day.plusDays(1), three)
        assertEquals("바꾸지 못했어요. 달력 앱에서 확인해 주세요.", done.error)
        assertEquals(before, start(id))
        assertEquals(listOf(30), calendar.reminders)
        assertEquals(rec.body, store.get(rec.id)!!.body)
    }

    @Test fun recurringReadOnlyAndDeletedAreRefused() {
        val rec = old()
        val id = event { put("rrule", "FREQ=WEEKLY") }
        Appointment.load(app, store, rec)
        val before = start(id)
        assertTrue("반복" in change(rec, Target.Event(id), day.plusDays(1), three).error!!)
        calendar.events.getValue(id).apply { remove("rrule"); put("calendar_access_level", 200) }
        assertTrue("읽기만" in change(rec, Target.Event(id), day.plusDays(1), three).error!!)
        assertEquals(before, start(id))
        calendar.events.getValue(id).put("deleted", 1)
        assertEquals(Appointment.NOT_FOUND, change(rec, Target.Event(id), day.plusDays(1), three).error)
        assertNull(Appointment.load(app, store, rec).events.single().event)
        // 새로 넣으면 옛 연결은 바뀌고 글의 줄도 맞춘다
        val done = change(rec, Target.NewEvent(1, replaces = id), day.plusDays(1), three)
        assertNull(done.error)
        assertEquals(listOf(id + 1), store.links(done.rec))
        assertTrue(formatDate(day.plusDays(1)) in store.get(done.rec)!!.body)
        assertEquals(listOf(60), calendar.reminders)
    }

    @Test fun foundTimeFollowsTheChange() {
        val msg = store.insert(System.currentTimeMillis(), Kind.MSG, "홍길동", "카카오톡", "글")
        val found = store.addFound(msg, day, three, "내일 3시에 만나요")
        store.setFound(found, Found.ADDED)
        val id = event()
        store.link(msg, id)
        change(store.get(msg)!!, Target.Event(id), day.plusDays(2), LocalTime.of(11, 0))
        assertEquals(day.plusDays(2) to LocalTime.of(11, 0), store.found(found)!!.let { it.date to it.time })
    }

    @Test fun memoRecordTakesSeveralAlertsAndCanBeChanged() {
        val rec = store.get(store.insert(1, Kind.MEMO, "귤 주문", "메모", "귤 주문"))!!
        assertNull(change(rec, Target.Memo, day, three, Picks(true, true)).error)
        assertEquals(2, Appointment.load(app, store, rec).alerts.size)
        val ids = store.reminds(rec.id).map { it.id }
        change(rec, Target.Memo, day.plusDays(1), three, Alerts.picksOf(store.reminds(rec.id)))
        assertEquals(2, store.reminds(rec.id).size)
        assertTrue(store.reminds(rec.id).none { it.id in ids })
        change(rec, Target.Memo, day, three, Picks(false, false))
        assertTrue(store.reminds(rec.id).isEmpty())
        assertEquals(0, calendar.events.size)
    }

    @Test fun addingFromARecordLinksWithoutASecondEventOnLaterChange() {
        val rec = store.get(store.insert(1, Kind.MEMO, "귤 주문", "메모", "귤 주문"))!!
        assertNull(change(rec, Target.NewEvent(1), day, three).error)
        val id = store.links(rec.id).single()
        change(rec, Target.Event(id), day.plusDays(1), three)
        assertEquals(1, calendar.events.size)
        assertNotNull(Appointment.load(app, store, rec).events.single().event)
        store.delete(rec.id)
        assertTrue(store.links(rec.id).isEmpty())
        assertEquals(1, calendar.events.size) // 달력의 일정은 남는다
    }

    @Test fun withoutPermissionItAsksInsteadOfGuessing() {
        val rec = old()
        event()
        shadowOf(app).denyPermissions(*CalendarRepo.PERMISSIONS)
        assertTrue(Appointment.load(app, store, rec).needPermission)
        assertTrue(store.links(rec.id).isEmpty())
    }
}
