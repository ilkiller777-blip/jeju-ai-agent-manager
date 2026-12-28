package app.moa.note.data

import app.moa.note.core.Grams
import app.moa.note.core.Query
import app.moa.note.core.Talk
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** 화면에 보이는 검색 결과 한 줄. [recId]가 없으면 달력 일정. */
data class Result(
    val recId: Long?,
    val ts: Long,
    val source: String,
    val title: String,
    val snippet: String,
    val matched: Int,
    val allDay: Boolean = false,
    /** 기록의 종류. 달력 일정은 null. */
    val kind: String? = null,
    /** 달력 일정의 설명(기록은 비워 둔다). */
    val detail: String = "",
)

/** 검색 결과의 대화 요약. [anyWord]면 낱말이 모두 든 것이 없어 하나라도 든 것을 셌다. */
data class ChatSummary(val count: Int, val first: Long, val last: Long, val anyWord: Boolean)

object Search {
    /** 달력 검색 범위: 기간이 있으면 그 기간, 없으면 2년 전부터 1년 뒤까지. */
    fun calendarRange(query: Query, today: LocalDate, zone: ZoneId): Pair<Long, Long> {
        val from = query.period?.from ?: today.minusYears(2)
        val until = query.period?.until ?: today.plusYears(1)
        return from.millis(zone) to until.millis(zone)
    }

    /** 대화와 그 밖의 기록을 따로 50건씩 가져와, 대화가 많아도 메모가 밀려나지 않게 한다. */
    fun run(store: Store, events: List<CalEvent>, query: Query, zone: ZoneId): List<Result> {
        val from = query.period?.from?.millis(zone)
        val until = query.period?.until?.millis(zone)
        fun records(chat: Boolean?, voice: Boolean = false, msg: Boolean? = null) =
            store.search(query.keywords, from, until, chat = chat, voice = voice, msg = msg).map {
                val rec = it.rec
                val text = if (rec.kind == Kind.VOICE) Talk.around(rec.body, query.keywords) else snippet(rec.body, query.keywords)
                result(rec, text, it.matched)
            }
        // "통화 때" 같은 말이 있으면 통화·대화 기록만. 거기 없으면 전체에서 찾는다
        if (query.voice) records(null, voice = true).let { if (it.isNotEmpty()) return it.sortedWith(order) }
        if (query.chat) {
            val chats = records(true)
            // "물어봤"만으로 거른 경우, 대화에 없으면 전체에서 찾는다
            if (chats.isNotEmpty() || query.gptNamed) return chats.sortedWith(order)
        }
        val calendar = events.mapNotNull { e ->
            val text = Grams.normalize("${e.title}\n${e.detail}")
            val matched = query.keywords.count { it in text }
            val ts = eventTime(e, zone)
            val inPeriod = from == null || until == null || (ts >= from && ts < until)
            if (!inPeriod || (query.keywords.isNotEmpty() && matched == 0)) null
            else result(e, ts, snippet(e.detail, query.keywords), matched)
        }.sortedWith(order).take(50)
        // 받은 메시지가 많아도 메모가 밀려나지 않게 따로 가져온다
        return (records(false, msg = false) + records(false, msg = true) + records(true) + calendar).sortedWith(order)
    }

    /** [results]에 대화가 있을 때, 표시 개수와 상관없이 전부 센 요약. */
    fun summary(store: Store, results: List<Result>, query: Query, zone: ZoneId): ChatSummary? {
        if (results.none { it.kind == Kind.CHAT }) return null
        val from = query.period?.from?.millis(zone)
        val until = query.period?.until?.millis(zone)
        val all = store.chatStats(query.keywords, from, until, all = true)
        val stats = all ?: store.chatStats(query.keywords, from, until, all = false) ?: return null
        return ChatSummary(stats.count, stats.first, stats.last, all == null)
    }

    fun result(rec: Rec, snippet: String = snippet(rec.body, emptyList()), matched: Int = 0) =
        Result(rec.id, rec.ts, rec.source, rec.title, snippet, matched, kind = rec.kind)

    fun result(e: CalEvent, ts: Long, snippet: String = snippet(e.detail, emptyList()), matched: Int = 0) =
        Result(null, ts, "달력", e.title.ifBlank { "(제목 없음)" }, snippet, matched, e.allDay, detail = e.detail)

    /** 하루 종일 일정은 UTC 자정으로 저장되어 있으므로 현지 날짜로 다시 옮긴다. */
    fun eventTime(e: CalEvent, zone: ZoneId): Long =
        if (e.allDay) Instant.ofEpochMilli(e.begin).atZone(ZoneOffset.UTC).toLocalDate().millis(zone) else e.begin

    /** 같은 날(현지 시간)의 다른 기록과 일정을 시각이 가까운 순으로. */
    fun nearby(store: Store, events: List<CalEvent>, rec: Rec, zone: ZoneId, limit: Int = 5): List<Result> {
        val (from, until) = dayOf(rec.ts, zone)
        val records = store.around(rec, from, until, limit).map { result(it) }
        val calendar = events
            // 이 기록을 저장할 때 만든 일정은 뺀다
            .filterNot { rec.kind == Kind.EVENT && it.title == rec.title }
            .map { it to eventTime(it, zone) }
            .filter { it.second >= from && it.second < until }
            .map { result(it.first, it.second) }
        return (records + calendar).sortedBy { kotlin.math.abs(it.ts - rec.ts) }.take(limit)
    }

    fun dayOf(ts: Long, zone: ZoneId): Pair<Long, Long> {
        val day = Instant.ofEpochMilli(ts).atZone(zone).toLocalDate()
        return day.millis(zone) to day.plusDays(1).millis(zone)
    }

    private val order = compareByDescending<Result> { it.matched }.thenByDescending { it.ts }

    private fun LocalDate.millis(zone: ZoneId) = atStartOfDay(zone).toInstant().toEpochMilli()

    /** 첫 일치 지점 주변을 한 줄로. */
    fun snippet(body: String, keywords: List<String>, width: Int = 80): String {
        val flat = java.text.Normalizer.normalize(body, java.text.Normalizer.Form.NFC).replace(Regex("\\s+"), " ").trim()
        val at = keywords.map { flat.indexOf(it, ignoreCase = true) }.filter { it >= 0 }.minOrNull() ?: 0
        val start = (at - width / 3).coerceAtLeast(0)
        val end = (start + width).coerceAtMost(flat.length)
        return (if (start > 0) "…" else "") + flat.substring(start, end) + (if (end < flat.length) "…" else "")
    }
}
