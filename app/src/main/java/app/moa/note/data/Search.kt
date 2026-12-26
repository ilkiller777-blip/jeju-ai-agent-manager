package app.moa.note.data

import app.moa.note.core.Grams
import app.moa.note.core.Query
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
)

object Search {
    /** 달력 검색 범위: 기간이 있으면 그 기간, 없으면 2년 전부터 1년 뒤까지. */
    fun calendarRange(query: Query, today: LocalDate, zone: ZoneId): Pair<Long, Long> {
        val from = query.period?.from ?: today.minusYears(2)
        val until = query.period?.until ?: today.plusYears(1)
        return from.millis(zone) to until.millis(zone)
    }

    fun run(store: Store, events: List<CalEvent>, query: Query, zone: ZoneId): List<Result> {
        val period = query.period
        val records = store.search(query.keywords, period?.from?.millis(zone), period?.until?.millis(zone)).map {
            val r = it.rec
            Result(r.id, r.ts, r.source, r.title, snippet(r.body, query.keywords), it.matched)
        }
        val calendar = events.mapNotNull { e ->
            val text = Grams.normalize("${e.title}\n${e.detail}")
            val matched = query.keywords.count { it in text }
            // 하루 종일 일정은 UTC 자정으로 저장되어 있으므로 현지 날짜로 다시 옮긴다
            val ts = if (e.allDay) Instant.ofEpochMilli(e.begin).atZone(ZoneOffset.UTC).toLocalDate().millis(zone) else e.begin
            val inPeriod = period == null || (ts >= period.from.millis(zone) && ts < period.until.millis(zone))
            if (!inPeriod || (query.keywords.isNotEmpty() && matched == 0)) null
            else Result(null, ts, "달력", e.title.ifBlank { "(제목 없음)" }, snippet(e.detail, query.keywords), matched, e.allDay)
        }.sortedWith(order).take(50)
        return (records + calendar).sortedWith(order)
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
