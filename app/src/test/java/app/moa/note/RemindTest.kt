package app.moa.note

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import app.moa.note.data.Remind
import app.moa.note.notify.AlarmReceiver
import app.moa.note.notify.Alarms
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlarmManager
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
class RemindTest {
    private val app = RuntimeEnvironment.getApplication() as App
    private val store get() = app.store
    private val zone = ZoneId.systemDefault()
    private val day = LocalDate.now().plusDays(3)
    private val three = LocalTime.of(15, 0)
    private val alarms get() = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
        .filter { shadowOf(it.operation).savedIntent.action == Alarms.RING }
    private val notices get() = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications

    @Before fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    private fun millis(t: LocalDateTime) = t.atZone(zone).toInstant().toEpochMilli()

    private fun wait(draft: DraftViewModel) {
        val deadline = System.currentTimeMillis() + 10_000
        while (draft.savedId == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertNotNull(draft.savedId)
    }

    private fun memo(date: LocalDate?, time: LocalTime?, choose: Int? = null): DraftViewModel {
        val draft = DraftViewModel(app, SavedStateHandle())
        draft.startNew("귤 상자 주문", "메모")
        draft.pickDate(date)
        if (time != null) draft.pickTime(time)
        choose?.let(draft::chooseAlert)
        return draft
    }

    private fun save(draft: DraftViewModel): Long {
        draft.save(toCalendar = false)
        wait(draft)
        return draft.savedId!!
    }

    @Test fun defaults() {
        assertEquals(30, memo(day, three).alert())
        assertEquals(DraftViewModel.NO_REMINDER, memo(day, null).alert())
        assertEquals(DraftViewModel.NO_REMINDER, memo(null, null).alert())
        assertEquals(DraftViewModel.NO_REMINDER, memo(LocalDate.now().minusDays(1), three).alert())
        // 30분이 안 남았으면 그 시각에
        assertEquals(0, memo(day, three).alert(millis(day.atTime(14, 45))))
        assertEquals(1440, memo(day, null, 1440).alert())
        // 시간이 없어지면 맞지 않는 선택은 버린다
        assertEquals(DraftViewModel.NO_REMINDER, memo(day, null, 10).alert())
    }

    @Test fun savingSchedulesAnExactAlarm() {
        val id = save(memo(day, three))
        assertEquals(Remind(id, day, three, 30), store.remind(id))
        val alarm = alarms.single()
        assertEquals(millis(day.atTime(14, 30)), alarm.triggerAtMs)
        assertTrue(alarm.isAllowWhileIdle)
        assertEquals(0L, alarm.windowLengthMs)
    }

    @Test fun inexactWhenNotAllowedAndDateOnlyUsesNineOClock() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        save(memo(day, null, 1440))
        val alarm = alarms.single()
        assertEquals(millis(day.minusDays(1).atTime(9, 0)), alarm.triggerAtMs)
        assertTrue(alarm.isAllowWhileIdle)
        assertTrue(alarm.windowLengthMs != 0L)
    }

    @Test fun noneMeansNoAlarmAndDeniedNotificationsStillSaves() {
        save(memo(day, three, DraftViewModel.NO_REMINDER))
        assertTrue(alarms.isEmpty())
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val draft = memo(day, three)
        save(draft)
        assertEquals("저장했어요. 알림이 꺼져 있어 울리지 않아요.", draft.notice)
    }

    @Test fun ringDoneAndSnooze() {
        val id = save(memo(day, three))
        val due = millis(day.atTime(14, 30))
        Alarms.handle(app, Alarms.RING, id, due)
        assertEquals(listOf("완료", "10분 뒤 다시"), notices.single().actions.map { it.title.toString() })
        assertTrue(store.remind(id)!!.fired)
        Alarms.handle(app, Alarms.RING, id, due) // 두 번 와도 한 번
        assertEquals(1, notices.size)
        Alarms.handle(app, Alarms.SNOOZE, id, due)
        assertTrue(notices.isEmpty())
        assertEquals(due + 600_000, alarms.single().triggerAtMs)
        Alarms.handle(app, Alarms.RING, id, due + 600_000)
        assertEquals(1, notices.size)
        Alarms.handle(app, Alarms.DONE, id)
        assertNull(store.remind(id))
        assertTrue(notices.isEmpty())
        assertNotNull(store.get(id))
    }

    @Test fun bootRestoresAndShowsMissedOnlyWithinADayAndOnce() {
        val future = save(memo(day, three))
        fun past(hours: Long): Long {
            val id = store.insert(1, "memo", "놓친 것 $hours", "메모", "글")
            val at = LocalDateTime.now().minusHours(hours)
            store.setRemind(Remind(id, at.toLocalDate(), at.toLocalTime(), 0))
            return id
        }
        val recent = past(2)
        val old = past(30)
        app.getSystemService(AlarmManager::class.java).let { m -> alarms.forEach { m.cancel(it.operation!!) } }
        val receiver = AlarmReceiver()
        receiver.onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        receiver.onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertEquals(millis(day.atTime(14, 30)), alarms.single().triggerAtMs)
        assertEquals(listOf("놓친 것 2"), notices.map { it.extras.getCharSequence("android.title").toString() })
        assertTrue(store.remind(recent)!!.fired && store.remind(old)!!.fired)
        assertTrue(!store.remind(future)!!.fired)
    }

    @Test fun editCarriesOverAndDeleteCancels() {
        val id = save(memo(day, three))
        val draft = DraftViewModel(app, SavedStateHandle())
        draft.startEdit(id, "귤 상자", "귤 상자 주문 고침")
        draft.save(toCalendar = false)
        wait(draft)
        val new = draft.savedId!!
        assertNull(store.remind(id))
        assertEquals(30, store.remind(new)!!.before)
        assertEquals("moa://${Alarms.RING}/$new", shadowOf(alarms.single().operation).savedIntent.dataString)
        val model = MainViewModel(app)
        model.delete(new)
        val deadline = System.currentTimeMillis() + 10_000
        while (store.get(new) != null || alarms.isNotEmpty()) {
            check(System.currentTimeMillis() < deadline)
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertNull(store.remind(new))
    }
}
