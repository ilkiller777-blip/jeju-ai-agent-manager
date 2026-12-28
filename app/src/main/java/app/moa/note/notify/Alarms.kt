package app.moa.note.notify

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import app.moa.note.App
import app.moa.note.data.Found
import app.moa.note.data.Remind
import app.moa.note.data.Store
import java.time.ZoneId

/** 메모 알림 걸기·풀기. 저장해 둔 표(remind)가 원본이고, 휴대폰의 알람은 언제든 다시 만들 수 있다. */
object Alarms {
    // 알림 하나마다(번호는 알림의 id)
    const val RING = "app.moa.note.ALERT"
    const val DONE = "app.moa.note.ALERT_DONE"
    const val SNOOZE = "app.moa.note.ALERT_SNOOZE"
    // 0.4까지 걸어 둔 알람·알림 버튼(번호는 기록의 id). 업데이트 뒤에 도착해도 처리한다
    const val OLD_RING = "app.moa.note.RING"
    const val OLD_DONE = "app.moa.note.DONE"
    const val OLD_SNOOZE = "app.moa.note.SNOOZE"
    const val DISMISS = "app.moa.note.DISMISS"

    private const val MISSED = 86_400_000L
    private const val SNOOZE_FOR = 10 * 60_000L

    private fun store(context: Context): Store = (context.applicationContext as App).store

    private fun manager(context: Context) = context.getSystemService(AlarmManager::class.java)

    /** false면 알림이 몇 분 늦을 수 있다. */
    fun exact(context: Context) = Build.VERSION.SDK_INT < 31 || manager(context).canScheduleExactAlarms()

    fun broadcast(context: Context, action: String, id: Long): PendingIntent = PendingIntent.getBroadcast(
        context, 0,
        Intent(context, AlarmReceiver::class.java).setAction(action).setData(Uri.parse("moa://$action/$id")),
        PendingIntent.FLAG_IMMUTABLE,
    )

    fun set(context: Context, remind: Remind, now: Long = System.currentTimeMillis()) {
        schedule(context, store(context).setRemind(remind), now)
    }

    private fun schedule(context: Context, r: Remind, now: Long) {
        val at = r.at(ZoneId.systemDefault())
        val intent = broadcast(context, RING, r.id)
        if (r.fired || at <= now) {
            manager(context).cancel(intent)
            return
        }
        val alarms = manager(context)
        if (exact(context)) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
    }

    /** 알람과 떠 있는 알림만 없앤다. */
    fun cancel(context: Context, r: Remind) {
        manager(context).cancel(broadcast(context, RING, r.id))
        Notices.cancelAlert(context, r.id)
        cancelOld(context, r.rec)
    }

    private fun cancelOld(context: Context, rec: Long) {
        manager(context).cancel(broadcast(context, OLD_RING, rec))
        Notices.cancelRemind(context, rec)
    }

    /** 그 기록의 알림을 모두 지운다. */
    fun remove(context: Context, rec: Long) {
        store(context).reminds(rec).forEach { cancel(context, it) }
        store(context).deleteRemind(rec)
    }

    /** 그 기록의 알림을 [reminds]로 바꾼다. */
    fun replace(context: Context, rec: Long, reminds: List<Remind>, now: Long = System.currentTimeMillis()) {
        remove(context, rec)
        reminds.forEach { set(context, it.copy(rec = rec), now) }
    }

    /** 기록을 고쳐 id가 [old]에서 [new]로 바뀐 뒤. 옛 기록을 여는 알림은 지우고 다시 건다. */
    fun moved(context: Context, old: Long, new: Long) {
        cancelOld(context, old)
        for (r in store(context).reminds(new)) {
            Notices.cancelAlert(context, r.id)
            schedule(context, r, System.currentTimeMillis())
        }
    }

    /**
     * 다시 켠 뒤, 앱을 새로 설치한 뒤, 시각이 바뀐 뒤 모두 다시 건다.
     * 꺼져 있어 놓친 것은 하루가 안 지났으면 한 번 보여 준다.
     */
    fun restore(context: Context, now: Long = System.currentTimeMillis()) {
        for (r in store(context).reminds()) {
            manager(context).cancel(broadcast(context, OLD_RING, r.rec)) // 두 번 울리지 않게
            if (r.fired) continue
            val at = r.at(ZoneId.systemDefault())
            if (at > now) schedule(context, r, now)
            else ring(context, r, show = now - at <= MISSED)
        }
    }

    private fun ring(context: Context, r: Remind, show: Boolean) {
        val store = store(context)
        store.setRemind(r.copy(fired = true))
        if (show) store.get(r.rec)?.let { Notices.remind(context, it, r.id) }
    }

    private fun snooze(context: Context, r: Remind, now: Long) =
        set(context, r.copy(snooze = now + SNOOZE_FOR, fired = false), now)

    fun handle(context: Context, action: String, id: Long, now: Long = System.currentTimeMillis()) {
        val store = store(context)
        fun due(r: Remind) = r.at(ZoneId.systemDefault()) <= now + 60_000
        when (action) {
            RING -> {
                val r = store.alert(id)?.takeUnless { it.fired } ?: return
                if (due(r)) ring(context, r, show = true) else schedule(context, r, now)
            }
            DONE -> store.alert(id)?.let {
                cancel(context, it)
                store.deleteAlert(id)
            }
            SNOOZE -> store.alert(id)?.let {
                Notices.cancelAlert(context, id)
                snooze(context, it, now)
            }
            OLD_RING -> store.reminds(id).filter { !it.fired && due(it) }.forEach { ring(context, it, show = true) }
            OLD_DONE -> {
                Notices.cancelRemind(context, id)
                store.reminds(id).filter { it.fired }.forEach {
                    cancel(context, it)
                    store.deleteAlert(it.id)
                }
            }
            OLD_SNOOZE -> store.reminds(id).firstOrNull { it.fired }?.let {
                Notices.cancelRemind(context, id)
                snooze(context, it, now)
            }
            DISMISS -> Finder.settle(context, id, Found.DISMISSED)
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val id = intent.data?.lastPathSegment?.toLongOrNull()
        if (id != null) {
            Alarms.handle(context, action, id)
            return
        }
        // 다시 켜짐, 업데이트, 시각·시간대 변경, 정확한 알람 허용
        if (action !in SYSTEM) return
        Alarms.restore(context)
        if (Finder.on(context)) Finder.rebind(context)
    }

    private companion object {
        val SYSTEM = setOf(
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED, "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED",
        )
    }
}
