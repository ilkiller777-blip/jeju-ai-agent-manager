package app.moa.note

import android.content.ContentProvider
import android.content.ContentProviderOperation
import android.content.ContentProviderResult
import android.content.OperationApplicationException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import app.moa.note.core.Candidate
import app.moa.note.data.CalendarRepo
import app.moa.note.data.Picks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** 일정·알림을 담아 두는 가짜 달력. [applyBatch]는 진짜처럼 전부 되거나 전부 안 된다. */
class FakeCalendar : ContentProvider() {
    val events = LinkedHashMap<Long, ContentValues>()
    /** (일정 id, 몇 분 전, 방식) */
    val rows = mutableListOf<Triple<Long, Int, Int>>()
    val reminders get() = rows.map { it.second }
    var reminderFails = false
    var batchFails = false
    var maxReminders = 5
    private var last = 0L

    override fun onCreate() = true

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor {
        val path = uri.pathSegments
        val cursor = MatrixCursor(p)
        when (path.first()) {
            "calendars" -> cursor.addRow(arrayOf<Any>(1L, "내 달력", "a", maxReminders))
            "events" -> {
                val wanted = if (path.size > 1) events.filterKeys { it == path[1].toLong() }
                else events.filterValues { it.getAsString("title") == a!![0] && (it.getAsInteger("deleted") ?: 0) == 0 }
                for ((id, v) in wanted) cursor.addRow(
                    p!!.map {
                        when (it) {
                            "_id" -> id
                            "calendar_access_level" -> v.getAsInteger(it) ?: 700
                            "deleted", "allDay" -> v.getAsInteger(it) ?: 0
                            else -> v.get(it)
                        }
                    }.toTypedArray(),
                )
            }
            "reminders" -> rows.filter { it.first == a!![0].toLong() && it.third in listOf(0, 1, 4) && it.second >= 0 }
                .forEach { cursor.addRow(arrayOf<Any>(it.second)) }
        }
        return cursor
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        if (uri.pathSegments.first() == "reminders") {
            if (reminderFails) return null
            rows.add(Triple(values!!.getAsLong("event_id"), values.getAsInteger("minutes"), values.getAsInteger("method")))
            return ContentUris.withAppendedId(uri, 1)
        }
        events[++last] = ContentValues(values)
        return ContentUris.withAppendedId(uri, last)
    }

    override fun delete(uri: Uri, s: String?, a: Array<out String>?): Int {
        if (uri.pathSegments.first() == "reminders") {
            val gone = rows.filter { it.first == a!![0].toLong() && it.third in listOf(0, 1, 4) && it.second >= 0 }
            rows.removeAll(gone)
            return gone.size
        }
        return if (events.remove(ContentUris.parseId(uri)) != null) 1 else 0
    }

    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?): Int {
        val event = events[ContentUris.parseId(uri)] ?: return 0
        event.putAll(v)
        return 1
    }

    override fun applyBatch(operations: ArrayList<ContentProviderOperation>): Array<ContentProviderResult> {
        val oldEvents = events.mapValues { ContentValues(it.value) }
        val oldRows = rows.toList()
        try {
            val results = super.applyBatch(operations)
            if (batchFails) throw OperationApplicationException("fail")
            return results
        } catch (e: Exception) {
            events.clear()
            events.putAll(oldEvents)
            rows.clear()
            rows.addAll(oldRows)
            throw e
        }
    }

    override fun getType(uri: Uri): String? = null
}

@RunWith(RobolectricTestRunner::class)
class ReminderTest {
    private val app = RuntimeEnvironment.getApplication() as App
    private lateinit var calendar: FakeCalendar

    @Before fun setUp() {
        calendar = Robolectric.setupContentProvider(FakeCalendar::class.java, "com.android.calendar")
        shadowOf(app).grantPermissions(*CalendarRepo.PERMISSIONS)
    }

    private val day = LocalDate.now().plusDays(10)
    private val three = LocalTime.of(15, 0)

    private fun wait(draft: DraftViewModel) {
        val deadline = System.currentTimeMillis() + 10_000
        while (draft.saving && draft.savedId == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun draft(timed: Boolean = true) = DraftViewModel(app, SavedStateHandle()).apply {
        startNew("견적 회의", "공유")
        pickDate(day)
        if (timed) pickTime(three)
    }

    private fun save(picks: Picks? = null, timed: Boolean = true): DraftViewModel {
        val draft = draft(timed)
        picks?.let(draft::choosePicks)
        draft.save(toCalendar = true)
        wait(draft)
        return draft
    }

    private fun picks(day: Boolean, hour: Boolean, vararg custom: LocalDateTime) = Picks(day, hour, custom.toList())

    @Test fun defaultsFollowTimeAndLastChoiceIsRememberedSeparately() {
        assertEquals(picks(false, true), draft().picks())
        assertEquals(picks(true, false), draft(timed = false).picks())
        draft().choosePicks(picks(true, false))
        assertEquals(picks(true, false), draft().picks())
        assertEquals(picks(true, false), draft(timed = false).picks())
        draft(timed = false).choosePicks(picks(false, false))
        assertEquals(picks(false, false), draft(timed = false).picks())
        assertEquals(picks(true, false), draft().picks())
        // 직접 정한 시각은 기억하지 않는다
        draft().choosePicks(picks(true, false, day.atTime(8, 0)))
        assertEquals(picks(true, false), draft().picks())
        // 시간이 생기면 직접 안 고른 줄은 시간 있는 쪽의 기억을 따른다
        val d = draft(timed = false)
        d.pickTime(three)
        assertEquals(picks(true, false), d.picks())
    }

    @Test fun oldSingleChoiceIsIgnoredAndNewDefaultIsShown() {
        val prefs = app.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
        prefs.edit().putInt("reminder", -1).commit()
        assertEquals(picks(false, true), draft().picks())
        assertEquals(picks(true, false), draft(timed = false).picks())
    }

    @Test fun pressingOneHourWithoutTimeKeepsWhatWasShownAndRemembersOnlyOneHour() {
        val d = draft(timed = false)
        d.pickHourTime(three)
        assertEquals(three, d.time)
        assertEquals(picks(true, true), d.picks())
        assertEquals(picks(false, true), draft().picks())
    }

    @Test fun passedOnesAreNotCounted() {
        val d = draft()
        d.choosePicks(picks(true, true, day.atTime(10, 0)))
        fun at(t: LocalDateTime) = t.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        assertEquals(3, d.alertCount(at(day.minusDays(2).atTime(9, 0))))
        assertEquals(2, d.alertCount(at(day.minusDays(1).atTime(9, 0))))
        assertEquals(1, d.alertCount(at(day.atTime(13, 0))))
        assertEquals(0, d.alertCount(at(day.atTime(14, 0))))
    }

    @Test fun oneCalendarRowPerChoiceAsMinutesBefore() {
        assertNull(save(picks(true, true, day.atTime(14, 0), day.minusDays(2).atTime(15, 0))).notice)
        // 14:00 직접 = 1시간 전과 같은 시각이라 하나
        assertEquals(listOf(30 * 60, 60, 2 * 24 * 60), calendar.reminders)
        calendar.rows.clear()
        save(picks(true, false, day.minusDays(1).atTime(18, 30)), timed = false)
        assertEquals(listOf(15 * 60, 5 * 60 + 30), calendar.reminders)
        calendar.rows.clear()
        save(picks(false, false))
        assertEquals(emptyList<Int>(), calendar.reminders)
    }

    @Test fun whatTheCalendarCannotHoldBlocksSaving() {
        val allDay = save(picks(true, false, day.atTime(14, 0)), timed = false)
        assertEquals("이 알림은 시간을 정해야 넣을 수 있어요.", allDay.message)
        val after = save(picks(false, false, day.atTime(16, 0)))
        assertEquals("약속 시각보다 뒤의 알림은 달력에 넣을 수 없어요. 앞당기거나 빼 주세요.", after.message)
        calendar.maxReminders = 1
        val many = save(picks(true, true))
        assertEquals("이 달력은 알림을 1개까지만 넣을 수 있어요. 알림을 줄여 주세요.", many.message)
        assertEquals(0, calendar.events.size)
        assertEquals(0L, app.store.totals().first)
    }

    @Test fun savedEventIsLinkedToTheRecord() {
        val id = save().savedId!!
        assertEquals(listOf(calendar.events.keys.single()), app.store.links(id))
    }

    @Test fun vagueTimeIsGuessedSoOneHourBeforeWorks() {
        val spoken = LocalDateTime.of(day.minusDays(0), LocalTime.of(14, 0))
        fun found(s: String, at: LocalDateTime = spoken) = DraftViewModel(app, SavedStateHandle()).apply {
            startEvent(Candidate(s, day, null), "카카오톡", at)
        }
        val d = found("오늘 저녁에 시장보러 가야돼")
        assertEquals("저녁" to LocalTime.of(18, 0), d.guessed to d.time)
        assertEquals(picks(false, true), d.picks())
        d.pickTime(null)
        assertNull(d.guessed)
        assertEquals(picks(true, false), d.picks())
        // 이미 지난 저녁이거나 낱말이 날짜에 붙어 있지 않으면 짐작하지 않는다
        assertNull(found("오늘 저녁에 시장보러 가야돼", spoken.withHour(19)).time)
        assertNull(found("오늘 회의하고 저녁은 각자 먹자").time)
        d.pickTime(LocalTime.of(19, 30))
        d.save(toCalendar = true)
        wait(d)
        assertEquals(listOf(60), calendar.reminders)
    }

    @Test fun reminderFailureKeepsEvent() {
        calendar.reminderFails = true
        val draft = save()
        assertEquals("일정은 저장했지만 알림 1개는 넣지 못했어요.", draft.notice)
        assertEquals(1, calendar.events.size)
        assertEquals(1L, app.store.totals().first)
    }

    @Test fun recordFailureLeavesNoEvent() {
        app.store.writableDatabase.execSQL("DROP TABLE idx")
        val draft = save()
        assertNull(draft.savedId)
        assertEquals("저장하지 못했어요. 저장 공간을 확인해 주세요.", draft.message)
        assertEquals(0, calendar.events.size)
    }

    @Test fun sharingFromChatGptIsLabelled() {
        val intent = Intent(app, ShareActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "답").putExtra(Intent.EXTRA_REFERRER, Uri.parse("android-app://com.openai.chatgpt"))
        val activity = Robolectric.buildActivity(ShareActivity::class.java, intent).setup().get()
        val draft = androidx.lifecycle.ViewModelProvider(activity)[DraftViewModel::class.java]
        assertEquals("GPT", draft.source)
    }
}
