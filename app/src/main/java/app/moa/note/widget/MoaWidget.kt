package app.moa.note.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.CalendarContract
import android.view.View
import android.widget.RemoteViews
import app.moa.note.App
import app.moa.note.MainActivity
import app.moa.note.R
import app.moa.note.SpeakActivity
import app.moa.note.data.CalEvent
import app.moa.note.data.CalendarRepo
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.concurrent.thread

/** 홈 화면 위젯: 오늘·내일 일정과 버튼 세 개. */
class MoaWidget : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_DAY, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> update(context)
            else -> super.onReceive(context, intent)
        }
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = update(context)

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle?) =
        update(context)

    override fun onDisabled(context: Context) {
        context.getSystemService(JobScheduler::class.java).cancel(JOB)
        context.getSystemService(AlarmManager::class.java).cancel(dayIntent(context))
    }

    companion object {
        const val ACTION_DAY = "app.moa.note.widget.DAY"
        const val ACTION_MEMO = "app.moa.note.MEMO"
        const val ACTION_FIND = "app.moa.note.FIND"
        const val ACTION_CALENDAR = "app.moa.note.CALENDAR"
        const val HIDE_TITLES = "hideTitles"
        private const val JOB = 1
        private val rows = intArrayOf(R.id.widget_row1, R.id.widget_row2, R.id.widget_row3, R.id.widget_row4)
        private val timeFormat = DateTimeFormatter.ofPattern("a h:mm", Locale.KOREAN)

        private fun ids(context: Context): IntArray =
            AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, MoaWidget::class.java))

        /** 위젯이 있으면 뒤에서 다시 그린다. */
        fun refresh(context: Context) {
            val app = context.applicationContext
            thread { runCatching { update(app) } }
        }

        fun update(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = ids(context)
            if (ids.isEmpty()) return
            for (id in ids) {
                val height = manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
                // 낮은 위젯에서는 버튼이 밀려나지 않게 줄 수를 줄인다
                val fit = if (height <= 0) rows.size else ((height - 80) / 21).coerceIn(1, rows.size)
                manager.updateAppWidget(id, build(context, System.currentTimeMillis(), ZoneId.systemDefault(), fit))
            }
            watch(context)
        }

        /** 달력이 바뀌거나 날짜가 넘어가면 다시 그리게 걸어 둔다. 권한을 더 쓰지 않는 방법만 쓴다. */
        private fun watch(context: Context) {
            val next = LocalDate.now().plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            context.getSystemService(AlarmManager::class.java).set(AlarmManager.RTC, next + 1000, dayIntent(context))
            if (!CalendarRepo.canRead(context)) return
            val job = JobInfo.Builder(JOB, ComponentName(context, CalendarJob::class.java))
                .addTriggerContentUri(
                    JobInfo.TriggerContentUri(CalendarContract.CONTENT_URI, JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS),
                )
                .setTriggerContentUpdateDelay(2_000)
                .setTriggerContentMaxDelay(10_000)
                .build()
            runCatching { context.getSystemService(JobScheduler::class.java).schedule(job) }
        }

        private fun dayIntent(context: Context) = PendingIntent.getBroadcast(
            context, 0, Intent(context, MoaWidget::class.java).setAction(ACTION_DAY), PendingIntent.FLAG_IMMUTABLE,
        )

        private class Line(val at: Long, val day: LocalDate, val time: String, val title: String)

        /** 아직 끝나지 않은 오늘·내일 일정. */
        private fun lines(context: Context, now: Long, zone: ZoneId): List<Pair<String, String>> {
            val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            val from = today.atStartOfDay(zone).toInstant().toEpochMilli()
            val until = today.plusDays(2).atStartOfDay(zone).toInstant().toEpochMilli()
            // 하루 종일 일정은 UTC 기준이라 하루씩 넓혀 읽고 현지 날짜로 거른다
            return CalendarRepo.events(context, from - 86_400_000, until + 86_400_000)
                .mapNotNull { line(it, now, today, zone) }
                .sortedWith(compareBy<Line> { it.day }.thenBy { it.at })
                .map { "${if (it.day == today) "오늘" else "내일"} ${it.time}" to it.title }
        }

        private fun line(e: CalEvent, now: Long, today: LocalDate, zone: ZoneId): Line? {
            val title = e.title.ifBlank { "(제목 없음)" }
            if (e.allDay) {
                val first = Instant.ofEpochMilli(e.begin).atZone(ZoneOffset.UTC).toLocalDate()
                val end = Instant.ofEpochMilli(e.end).atZone(ZoneOffset.UTC).toLocalDate()
                val day = maxOf(first, today)
                if (day > today.plusDays(1) || (end <= day && first < day)) return null
                return Line(0, day, "하루 종일", title)
            }
            val end = if (e.end > e.begin) e.end else e.begin + 3_600_000
            if (end <= now) return null
            val start = Instant.ofEpochMilli(e.begin).atZone(zone)
            val day = maxOf(start.toLocalDate(), today)
            if (day > today.plusDays(1)) return null
            return Line(e.begin, day, timeFormat.format(start), title)
        }

        fun build(context: Context, now: Long, zone: ZoneId, fit: Int = rows.size): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.moa_widget)
            val allowed = CalendarRepo.canRead(context)
            val events = if (allowed) lines(context, now, zone) else emptyList()
            val hide = context.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean(HIDE_TITLES, false)
            val waiting = runCatching {
                (context.applicationContext as App).store
                    .pending(LocalDateTime.ofInstant(Instant.ofEpochMilli(now), zone)).size
            }.getOrDefault(0)
            // "찾은 약속" 줄이 있으면 일정 한 줄을 양보한다
            // 가장 낮은 위젯에서는 일정 대신 그 줄만 보인다
            val shown = if (waiting > 0) fit - 1 else fit
            views.setViewVisibility(R.id.widget_found, if (waiting > 0) View.VISIBLE else View.GONE)
            views.setTextViewText(R.id.widget_found, "찾은 약속 ${waiting}건")
            rows.forEachIndexed { i, row ->
                val event = events.getOrNull(i).takeIf { i < shown }
                views.setViewVisibility(row, if (event == null) View.GONE else View.VISIBLE)
                if (event != null) views.setTextViewText(row, "${event.first}  ${if (hide) "일정" else event.second}")
            }
            val note = when {
                shown == 0 -> null
                !allowed -> "달력 권한이 없어요.\n여기를 눌러 허용해 주세요."
                events.isEmpty() -> "오늘·내일 일정이 없어요"
                else -> null
            }
            views.setViewVisibility(R.id.widget_empty, if (note == null) View.GONE else View.VISIBLE)
            views.setTextViewText(R.id.widget_empty, note.orEmpty())

            fun open(action: String) = PendingIntent.getActivity(
                context, 0,
                Intent(context, MainActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE,
            )
            val app = open(if (allowed) Intent.ACTION_VIEW else ACTION_CALENDAR)
            views.setOnClickPendingIntent(R.id.widget_root, app)
            views.setOnClickPendingIntent(R.id.widget_events, app)
            views.setOnClickPendingIntent(
                R.id.widget_speak,
                PendingIntent.getActivity(
                    context, 0,
                    Intent(context, SpeakActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                    PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            views.setOnClickPendingIntent(R.id.widget_memo, open(ACTION_MEMO))
            views.setOnClickPendingIntent(R.id.widget_find, open(ACTION_FIND))
            views.setOnClickPendingIntent(R.id.widget_found, open(MainActivity.ACTION_INBOX))
            return views
        }
    }
}

/** 달력이 바뀌면 시스템이 부른다. 다시 그리면서 다음 것도 건다. */
class CalendarJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        MoaWidget.refresh(this)
        return false
    }

    override fun onStopJob(params: JobParameters) = false
}
