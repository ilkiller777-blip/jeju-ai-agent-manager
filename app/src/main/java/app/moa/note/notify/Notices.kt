package app.moa.note.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import app.moa.note.MainActivity
import app.moa.note.R
import app.moa.note.data.Found
import app.moa.note.data.Rec
import app.moa.note.ui.formatDate
import app.moa.note.ui.formatTime
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.TextStyle
import java.util.Locale

/** 모아가 띄우는 알림. 잠금 화면에는 내용을 보이지 않는다. */
object Notices {
    const val FOUND = "found"
    const val REMIND = "remind"
    /** 알림 하나마다의 표시(번호는 알림의 id). */
    private const val ALERT = "alert"

    fun allowed(context: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            manager(context).areNotificationsEnabled()

    private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)

    private fun builder(context: Context, channel: String): Notification.Builder {
        val (name, importance) = if (channel == FOUND) "찾은 약속" to NotificationManager.IMPORTANCE_DEFAULT
        else "메모 알림" to NotificationManager.IMPORTANCE_HIGH
        manager(context).createNotificationChannel(NotificationChannel(channel, name, importance))
        val hidden = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("모아")
            .setContentText("확인할 것이 있어요")
            .build()
        return Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_mic)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(hidden)
            .setAutoCancel(true)
    }

    fun open(context: Context, action: String, id: Long): PendingIntent = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java).setAction(action).setData(Uri.parse("moa://$action/$id"))
            .putExtra(EXTRA_ID, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun action(label: String, intent: PendingIntent) = Notification.Action.Builder(null, label, intent).build()

    /** "오늘", "내일", 엿새 안이면 "금요일", 그보다 멀면 날짜. */
    fun day(date: LocalDate, today: LocalDate = LocalDate.now()): String = when (date.toEpochDay() - today.toEpochDay()) {
        0L -> "오늘"
        1L -> "내일"
        in 2L..6L -> date.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.KOREAN)
        else -> formatDate(date)
    }

    fun whenText(date: LocalDate, time: LocalTime?) = "${day(date)} ${time?.let(::formatTime) ?: "(시간 없음)"}"

    fun found(context: Context, f: Found) {
        if (!allowed(context)) return
        val n = builder(context, FOUND)
            .setContentTitle("약속 같아요 · ${whenText(f.date, f.time)}")
            .setContentText("${f.title} · ${f.sentence.take(60)}")
            .setContentIntent(open(context, MainActivity.ACTION_INBOX, f.id))
            .addAction(action("달력에 넣기", open(context, MainActivity.ACTION_ADD, f.id)))
            .addAction(action("아니에요", Alarms.broadcast(context, Alarms.DISMISS, f.id)))
            .build()
        manager(context).notify(FOUND, f.id.toInt(), n)
    }

    fun remind(context: Context, rec: Rec, alert: Long) {
        if (!allowed(context)) return
        val n = builder(context, REMIND)
            .setContentTitle(rec.title)
            .setContentText(rec.body.take(100))
            .setContentIntent(open(context, MainActivity.ACTION_OPEN, rec.id))
            .addAction(action("완료", Alarms.broadcast(context, Alarms.DONE, alert)))
            .addAction(action("10분 뒤 다시", Alarms.broadcast(context, Alarms.SNOOZE, alert)))
            .build()
        manager(context).notify(ALERT, alert.toInt(), n)
    }

    fun cancelFound(context: Context, id: Long) = manager(context).cancel(FOUND, id.toInt())

    fun cancelAlert(context: Context, alert: Long) = manager(context).cancel(ALERT, alert.toInt())

    /** 0.4까지 띄운 알림(번호가 기록의 id). */
    fun cancelRemind(context: Context, rec: Long) = manager(context).cancel(REMIND, rec.toInt())

    const val EXTRA_ID = "id"
}
