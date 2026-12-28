package app.moa.note

import android.content.ContentProvider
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

class FakeCalendar : ContentProvider() {
    val events = mutableListOf<Long>()
    val reminders = mutableListOf<Int>()
    var reminderFails = false

    override fun onCreate() = true
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor =
        MatrixCursor(arrayOf("_id", "name", "account")).apply { addRow(arrayOf<Any>(1L, "내 달력", "a")) }
    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        if (uri.pathSegments.first() == "reminders") {
            if (reminderFails) return null
            reminders.add(values!!.getAsInteger("minutes"))
            return ContentUris.withAppendedId(uri, 1)
        }
        val id = events.size + 1L
        events.add(id)
        return ContentUris.withAppendedId(uri, id)
    }
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = if (events.remove(ContentUris.parseId(uri))) 1 else 0
    override fun getType(uri: Uri): String? = null
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}

@RunWith(RobolectricTestRunner::class)
class ReminderTest {
    private val app = RuntimeEnvironment.getApplication() as App
    private lateinit var calendar: FakeCalendar

    @Before fun setUp() {
        calendar = Robolectric.setupContentProvider(FakeCalendar::class.java, "com.android.calendar")
        shadowOf(app).grantPermissions(*CalendarRepo.PERMISSIONS)
    }

    private fun save(reminder: Int? = null, timed: Boolean = true): DraftViewModel {
        val draft = DraftViewModel(app, SavedStateHandle())
        draft.startNew("견적 회의", "공유")
        draft.pickDate(LocalDate.of(2027, 1, 5))
        if (timed) draft.pickTime(LocalTime.of(15, 0))
        reminder?.let(draft::chooseReminder)
        draft.save(toCalendar = true)
        val deadline = System.currentTimeMillis() + 10_000
        while (draft.saving && draft.savedId == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
        }
        return draft
    }

    @Test fun defaultIsThirtyMinutesAndChoiceIsRemembered() {
        assertNull(save().notice)
        save(1440)
        save() // 마지막 선택
        save(DraftViewModel.NO_REMINDER)
        assertEquals(listOf(30, 1440, 1440), calendar.reminders)
        assertEquals(4, calendar.events.size)
    }

    @Test fun allDayEventRemindsTheMorningBefore() {
        save(30, timed = false)
        save(DraftViewModel.NO_REMINDER, timed = false)
        assertEquals(listOf(900), calendar.reminders)
    }

    @Test fun vagueTimeIsGuessedSoOneHourBeforeWorks() {
        val spoken = LocalDateTime.of(2027, 1, 5, 14, 0)
        fun draft(s: String, at: LocalDateTime = spoken) = DraftViewModel(app, SavedStateHandle()).apply {
            startEvent(Candidate(s, LocalDate.of(2027, 1, 5), null), "카카오톡", at)
        }
        val d = draft("오늘 저녁에 시장보러 가야돼")
        assertEquals("저녁" to LocalTime.of(18, 0), d.guessed to d.time)
        d.chooseReminder(60)
        assertEquals(false, d.reminderPassed(LocalDateTime.of(2027, 1, 5, 16, 59)))
        assertEquals(true, d.reminderPassed(LocalDateTime.of(2027, 1, 5, 17, 1)))
        d.pickTime(null)
        assertNull(d.guessed)
        assertEquals(true, d.reminderPassed(spoken)) // 전날 오전 9시
        // 이미 지난 저녁이거나 낱말이 날짜에 붙어 있지 않으면 짐작하지 않는다
        assertNull(draft("오늘 저녁에 시장보러 가야돼", spoken.withHour(19)).time)
        assertNull(draft("오늘 회의하고 저녁은 각자 먹자").time)
        d.pickTime(LocalTime.of(19, 30))
        d.save(toCalendar = true)
        val deadline = System.currentTimeMillis() + 10_000
        while (d.savedId == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(listOf(60), calendar.reminders)
    }

    @Test fun reminderFailureKeepsEvent() {
        calendar.reminderFails = true
        val draft = save()
        assertEquals("일정은 저장했지만 알림은 넣지 못했어요.", draft.notice)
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
