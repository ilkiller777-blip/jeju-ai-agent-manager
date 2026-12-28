package app.moa.note.notify

import android.app.Notification
import android.app.Person
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.service.notification.NotificationListenerService
import app.moa.note.App
import app.moa.note.core.Talk
import app.moa.note.data.Found
import app.moa.note.data.Kind
import app.moa.note.widget.MoaWidget
import kotlinx.coroutines.flow.MutableStateFlow
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** 받은 메시지에서 약속을 찾는 흐름. 글은 로그에 남기지 않는다. */
object Finder {
    const val ON = "autoFind"
    const val STORE_ALL = "autoStoreAll"
    const val SINCE = "autoSince"
    const val LAST = "autoLast"
    const val TEST = "시험"

    /** 날짜와 시각이 메시지 두 개로 나뉜 경우에 함께 보는 시간 */
    private const val NEAR = 10 * 60_000L

    /** 찾은 약속이 바뀔 때마다 늘어난다. 화면이 지켜본다. */
    val changes = MutableStateFlow(0)

    private class Entry(val msg: Msg, val line: String, var found: List<Long> = emptyList())

    /** 방마다 방금 받은 말. 메모리에만 둔다. */
    private val recent = HashMap<String, MutableList<Entry>>()

    fun prefs(context: Context): SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun on(context: Context) = prefs(context).getBoolean(ON, false)

    fun appOn(context: Context, pkg: String) = prefs(context).getBoolean("auto.$pkg", true)

    fun setAppOn(context: Context, pkg: String, on: Boolean) = prefs(context).edit().putBoolean("auto.$pkg", on).apply()

    fun setOn(context: Context, on: Boolean, now: Long = System.currentTimeMillis()) {
        val edit = prefs(context).edit().putBoolean(ON, on)
        if (on) edit.putLong(SINCE, now)
        edit.apply()
        if (on) rebind(context) else forget()
    }

    fun rebind(context: Context) {
        runCatching { NotificationListenerService.requestRebind(ComponentName(context, MessageListener::class.java)) }
    }

    fun forget() = synchronized(this) { recent.clear() }

    /** 알림 하나. 꺼져 있으면 읽지도 않는다. */
    fun posted(context: Context, pkg: String, n: Notification, postTime: Long, now: Long = System.currentTimeMillis()) {
        if (!on(context) || pkg !in Messages.APPS || !appOn(context, pkg)) return
        // 켜기 전에 받은 말(알림에 함께 실려 오는 지난 대화)은 읽지 않는다
        val from = maxOf(prefs(context).getLong(SINCE, 0) - 60_000, now - 86_400_000)
        val messages = Messages.read(pkg, n, postTime).filter { it.time >= from }
        if (messages.isEmpty()) return
        prefs(context).edit().putLong(LAST, now).apply()
        messages.forEach { take(context, it, Messages.source(pkg), prefs(context).getBoolean(STORE_ALL, false)) }
    }

    /** 지어낸 메시지를 진짜와 같은 길로 보낸다. 찾은 것이 새로 생기면 true. */
    fun example(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        val style = Notification.MessagingStyle(Person.Builder().setName("나").build())
            .addMessage("모레 오후 3시에 사무실에서 만나요", now, Person.Builder().setName("예시 상대 (시험)").build())
        val n = Notification.Builder(context, Notices.FOUND).setStyle(style).build()
        synchronized(this) { recent.keys.removeAll { it.startsWith("$TEST\n") } } // 누를 때마다 새로
        return Messages.read(Messages.KAKAO, n, now).map { take(context, it, TEST, false) }.any { it }
    }

    private fun take(context: Context, msg: Msg, source: String, storeAll: Boolean): Boolean = synchronized(this) {
        val store = (context.applicationContext as App).store
        val entries = recent.getOrPut("$source\n${msg.room}") { mutableListOf() }
        entries.removeAll { msg.time - it.msg.time > NEAR }
        if (entries.any { it.msg == msg }) return false // 같은 알림이 다시 온 것
        val line = if (msg.sender == msg.room) msg.text else "${msg.sender}: ${msg.text}"
        val entry = Entry(msg, line)
        val before = entries.takeLast(3)
        entries.add(entry)
        while (entries.size > 8) entries.removeAt(0)
        val hash = hash(source, msg)
        if (store.seen(hash)) return false // 앱이 꺼졌다 켜진 뒤 다시 온 것

        fun keep() {
            if (!storeAll) return
            store.insert(msg.time, Kind.MSG, msg.room, source, line)
            store.markSeen(hash)
        }

        val spoken = LocalDateTime.ofInstant(Instant.ofEpochMilli(msg.time), ZoneId.systemDefault())
        fun uses(sentence: String, text: String) = Talk.utterances(text).any {
            sentence == it || sentence.startsWith("$it ") || sentence.endsWith(" $it")
        }
        val found = Talk.find((before.map { it.msg.text } + msg.text).joinToString("\n"), spoken)
            .filter { uses(it.sentence, msg.text) }
        if (found.isEmpty()) {
            keep()
            return false
        }
        val used = before.filter { e -> found.any { uses(it.sentence, e.msg.text) } }
        // 앞 말만으로 만든 반쪽짜리 약속은 합친 것으로 바꾼다
        val replaced = used.flatMap { it.found }.mapNotNull(store::found).filter { it.state == Found.NEW }
        val fresh = found.filterNot { store.hasFound(msg.room, it.date, it.time, replaced.map(Found::id)) }
        if (fresh.isEmpty()) {
            keep()
            return false
        }
        val ids = store.transaction {
            val old = replaced.firstOrNull()?.rec?.let(store::get)
            replaced.forEach { store.deleteFound(it.id) }
            val rec = if (old != null) {
                store.edit(old.id, old.title, "${old.body}\n$line")!!
            } else {
                store.insert(msg.time, Kind.MSG, msg.room, source, (used.map { it.line } + line).joinToString("\n"))
            }
            (used + entry).forEach { store.markSeen(hash(source, it.msg)) }
            fresh.map { store.addFound(rec, it.date, it.time, it.sentence) }
        }
        entry.found = ids
        replaced.forEach { Notices.cancelFound(context, it.id) }
        // 이어 붙인 기록은 id가 바뀌므로 걸어 둔 알림도 다시 건다
        replaced.firstOrNull()?.let { old ->
            Alarms.cancel(context, old.rec)
            ids.firstNotNullOfOrNull(store::found)?.let { store.remind(it.rec) }?.takeUnless { it.fired }
                ?.let { Alarms.set(context, it) }
        }
        ids.mapNotNull(store::found).forEach { Notices.found(context, it) }
        changed(context)
        return true
    }

    /** "아니에요" 또는 달력에 넣은 뒤. */
    fun settle(context: Context, id: Long, state: String) {
        (context.applicationContext as App).store.setFound(id, state)
        Notices.cancelFound(context, id)
        changed(context)
    }

    fun changed(context: Context) {
        changes.value++
        MoaWidget.refresh(context)
    }

    private fun hash(source: String, m: Msg): String = MessageDigest.getInstance("SHA-256")
        .digest(listOf(source, m.room, m.sender, m.text, m.time.toString()).joinToString("\u0000").toByteArray())
        .joinToString("") { "%02x".format(it) }
}
