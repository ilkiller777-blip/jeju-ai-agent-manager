package app.moa.note

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import android.database.sqlite.SQLiteDatabase
import app.moa.note.data.Picks
import app.moa.note.ui.alertLabel
import app.moa.note.data.Remind
import app.moa.note.notify.AlarmReceiver
import app.moa.note.notify.Alarms
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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

    private fun memo(date: LocalDate?, time: LocalTime?, choose: Picks? = null): DraftViewModel {
        val draft = DraftViewModel(app, SavedStateHandle())
        draft.startNew("귤 상자 주문", "메모")
        draft.pickDate(date)
        if (time != null) draft.pickTime(time)
        choose?.let(draft::choosePicks)
        return draft
    }

    private fun save(draft: DraftViewModel): Long {
        draft.save(toCalendar = false)
        wait(draft)
        return draft.savedId!!
    }

    private fun data() = alarms.map { shadowOf(it.operation).savedIntent.dataString }.toSet()

    @Test fun savingSchedulesOneExactAlarmPerAlert() {
        val custom = day.minusDays(2).atTime(20, 0)
        val id = save(memo(day, three, Picks(true, true, listOf(custom))))
        val saved = store.reminds(id)
        assertEquals(3, saved.size)
        assertEquals(
            setOf(millis(day.minusDays(1).atTime(9, 0)), millis(day.atTime(14, 0)), millis(custom)),
            alarms.map { it.triggerAtMs }.toSet(),
        )
        assertEquals(saved.map { "moa://${Alarms.RING}/${it.id}" }.toSet(), data())
        assertTrue(alarms.all { it.isAllowWhileIdle && it.windowLengthMs == 0L })
    }

    @Test fun inexactWhenNotAllowedAndDateOnlyUsesNineOClock() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        save(memo(day, null))
        val alarm = alarms.single()
        assertEquals(millis(day.minusDays(1).atTime(9, 0)), alarm.triggerAtMs)
        assertTrue(alarm.windowLengthMs != 0L)
    }

    @Test fun noneOrPassedMeansNoAlarmAndDeniedNotificationsStillSaves() {
        save(memo(day, three, Picks(false, false)))
        save(memo(LocalDate.now().minusDays(1), three))
        assertTrue(alarms.isEmpty())
        assertTrue(store.reminds().isEmpty())
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val draft = memo(day, three, Picks(false, true))
        save(draft)
        assertEquals("저장했어요. 알림이 꺼져 있어 울리지 않아요.", draft.notice)
    }

    @Test fun ringDoneAndSnoozeActOnOneAlert() {
        val id = save(memo(day, three, Picks(true, true)))
        val (first, second) = store.reminds(id)
        val due = millis(day.minusDays(1).atTime(9, 0))
        Alarms.handle(app, Alarms.RING, first.id, due)
        assertEquals(listOf("완료", "10분 뒤 다시"), notices.single().actions.map { it.title.toString() })
        Alarms.handle(app, Alarms.RING, first.id, due) // 두 번 와도 한 번
        assertEquals(1, notices.size)
        assertEquals(listOf(true, false), store.reminds(id).map { it.fired })
        Alarms.handle(app, Alarms.SNOOZE, first.id, due)
        assertTrue(notices.isEmpty())
        assertTrue(alarms.any { it.triggerAtMs == due + 600_000 })
        Alarms.handle(app, Alarms.RING, first.id, due + 600_000)
        Alarms.handle(app, Alarms.DONE, first.id)
        assertTrue(notices.isEmpty())
        assertEquals(listOf(second.id), store.reminds(id).map { it.id })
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
        assertEquals(millis(day.atTime(14, 0)), alarms.single().triggerAtMs)
        assertEquals(listOf("놓친 것 2"), notices.map { it.extras.getCharSequence("android.title").toString() })
        assertTrue(store.reminds(recent).single().fired && store.reminds(old).single().fired)
        assertTrue(!store.reminds(future).single().fired)
    }

    /** 0.4(DB 3)의 알림 표. 같은 시각에 울려야 하고, 옛 알람 때문에 두 번 울리면 안 된다. */
    @Test fun upgradeFromVersion3KeepsPendingSnoozedAndFired() {
        app.deleteDatabase("moa.db")
        val snooze = millis(day.atTime(8, 0))
        SQLiteDatabase.openOrCreateDatabase(app.getDatabasePath("moa.db").apply { parentFile!!.mkdirs() }, null).use { db ->
            db.execSQL(
                "CREATE TABLE rec(id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL, kind TEXT NOT NULL, " +
                    "title TEXT NOT NULL, source TEXT NOT NULL, body BLOB NOT NULL, codec INTEGER NOT NULL, " +
                    "len INTEGER NOT NULL, ext TEXT, seq INTEGER NOT NULL DEFAULT 0)",
            )
            db.execSQL("CREATE VIRTUAL TABLE idx USING fts4(content=\"\", t)")
            db.execSQL(
                "CREATE TABLE found(id INTEGER PRIMARY KEY AUTOINCREMENT, rec INTEGER NOT NULL, date TEXT NOT NULL, " +
                    "time TEXT, state TEXT NOT NULL, sentence TEXT NOT NULL)",
            )
            db.execSQL(
                "CREATE TABLE remind(rec INTEGER PRIMARY KEY, date TEXT NOT NULL, time TEXT, before INTEGER NOT NULL, " +
                    "snooze INTEGER, fired INTEGER NOT NULL DEFAULT 0)",
            )
            db.execSQL("CREATE TABLE seen(hash TEXT PRIMARY KEY, at INTEGER NOT NULL)")
            for (id in 1..4) db.execSQL("INSERT INTO rec VALUES($id, 5, 'memo', '옛 $id', '메모', CAST('글' AS BLOB), 0, 3, NULL, 0)")
            db.execSQL("INSERT INTO remind VALUES(1, '$day', '15:00', 30, NULL, 0)")
            db.execSQL("INSERT INTO remind VALUES(2, '$day', NULL, 1440, NULL, 0)")
            db.execSQL("INSERT INTO remind VALUES(3, '$day', '10:00', 0, $snooze, 0)")
            db.execSQL("INSERT INTO remind VALUES(4, '$day', '10:00', 0, NULL, 1)")
            db.version = 3
        }
        val manager = app.getSystemService(AlarmManager::class.java)
        for (rec in 1L..3L) manager.set(AlarmManager.RTC_WAKEUP, 1, Alarms.broadcast(app, Alarms.OLD_RING, rec))
        fun old() = shadowOf(manager).scheduledAlarms.count { shadowOf(it.operation).savedIntent.action == Alarms.OLD_RING }
        assertEquals(3, old())

        AlarmReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))

        assertEquals(0, old())
        assertEquals(
            listOf(millis(day.atTime(14, 30)), millis(day.minusDays(1).atTime(9, 0)), snooze).sorted(),
            alarms.map { it.triggerAtMs }.sorted(),
        )
        assertEquals(3, data().size)
        assertEquals(listOf(false, false, false, true), store.reminds().map { it.fired })
        assertEquals("전날 오전 9시", alertLabel(store.reminds(2).single()))
        assertEquals("약속 30분 전", alertLabel(store.reminds(1).single()))
        assertTrue(store.links(1).isEmpty())
        assertTrue(notices.isEmpty())
    }

    /** 업데이트 직후 옛 알람이나 옛 알림의 버튼이 먼저 도착한 경우. */
    @Test fun oldIntentsCarryRecordIds() {
        val id = save(memo(day, three))
        val due = millis(day.atTime(14, 0))
        Alarms.handle(app, Alarms.OLD_RING, id, due)
        Alarms.handle(app, Alarms.OLD_RING, id, due)
        assertEquals(1, notices.size)
        Alarms.restore(app, due)
        assertEquals(1, notices.size)
        Alarms.handle(app, Alarms.OLD_SNOOZE, id, due)
        assertEquals(due + 600_000, alarms.single().triggerAtMs)
        Alarms.handle(app, Alarms.RING, store.reminds(id).single().id, due + 600_000)
        Alarms.handle(app, Alarms.OLD_DONE, id)
        assertTrue(store.reminds(id).isEmpty())
    }

    @Test fun editCarriesOverAndDeleteCancels() {
        val id = save(memo(day, three, Picks(true, true)))
        store.link(id, 9)
        val before = data()
        val draft = DraftViewModel(app, SavedStateHandle())
        draft.startEdit(id, "귤 상자", "귤 상자 주문 고침")
        draft.save(toCalendar = false)
        wait(draft)
        val new = draft.savedId!!
        assertTrue(store.reminds(id).isEmpty() && store.links(id).isEmpty())
        assertEquals(2, store.reminds(new).size)
        assertEquals(listOf(9L), store.links(new))
        assertEquals(before, data())
        val model = MainViewModel(app)
        model.delete(new)
        val deadline = System.currentTimeMillis() + 10_000
        while (store.get(new) != null || alarms.isNotEmpty()) {
            check(System.currentTimeMillis() < deadline)
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertTrue(store.reminds(new).isEmpty() && store.links(new).isEmpty())
    }
}
