package app.moa.note.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/**
 * [span]은 원문에서 날짜·시각으로 읽은 부분(날짜와 시각이 떨어져 있으면 둘을 모두 감싼 범위).
 * [dated]는 날짜를 직접 말했는지(시각만 말하면 false).
 */
data class ParsedDate(val date: LocalDate, val time: LocalTime?, val span: IntRange, val dated: Boolean)

object DateParser {
    private const val WEEKDAYS = "월화수목금토일"

    private class Found<T>(val value: T, val range: IntRange)

    private fun interface Rule<T> {
        fun read(m: MatchResult, now: LocalDateTime): T?
    }

    private fun date(y: Int, m: Int, d: Int): LocalDate? = runCatching { LocalDate.of(y, m, d) }.getOrNull()

    /** 연도가 없는 날짜: 60일 넘게 지났으면 내년으로 본다. */
    private fun yearless(m: Int, d: Int, today: LocalDate): LocalDate? {
        val thisYear = date(today.year, m, d)
        return if (thisYear != null && ChronoUnit.DAYS.between(thisYear, today) <= 60) thisYear
        else date(today.year + 1, m, d) ?: thisYear
    }

    private fun weekday(c: String): DayOfWeek = DayOfWeek.of(WEEKDAYS.indexOf(c) + 1)

    /** 말로 적은 수: "세 시", "십오 분", "사흘 뒤" */
    private val hours = listOf("한", "두", "세", "네", "다섯", "여섯", "일곱", "여덟", "아홉", "열", "열한", "열두")
    private val dayCounts = mapOf("하루" to 1L, "이틀" to 2L, "사흘" to 3L, "나흘" to 4L, "닷새" to 5L, "엿새" to 6L, "열흘" to 10L, "보름" to 15L)
    private const val SINO = "[일이삼사오육칠팔구십]"

    /** 1~99. "이십일" → 21. 수로 읽히지 않으면 null. */
    private fun sino(s: String): Int? {
        val m = Regex("(?:([이삼사오육칠팔구])?(십))?([일이삼사오육칠팔구])?").matchEntire(s) ?: return null
        fun digit(c: String) = "일이삼사오육칠팔구".indexOf(c) + 1
        val tens = if (m.groupValues[2].isEmpty()) 0 else if (m.groupValues[1].isEmpty()) 1 else digit(m.groupValues[1])
        val ones = if (m.groupValues[3].isEmpty()) 0 else digit(m.groupValues[3])
        return (tens * 10 + ones).takeIf { it > 0 }
    }

    private val dateRules: List<Pair<Regex, Rule<LocalDate>>> = listOf(
        Regex("""(?<![\d-])(\d{4})-(\d{1,2})-(\d{1,2})(?![\d-])""") to Rule { m, _ ->
            date(m.int(1), m.int(2), m.int(3))
        },
        Regex("""(?:(?<!\d)(\d{4})\s*년\s*|(내년|올해|작년)\s*)?(?<!\d)(\d{1,2})\s*월\s*(\d{1,2})\s*일""") to Rule { m, now ->
            val today = now.toLocalDate()
            val month = m.int(3)
            val day = m.int(4)
            when {
                m.groupValues[1].isNotEmpty() -> date(m.int(1), month, day)
                m.groupValues[2] == "내년" -> date(today.year + 1, month, day)
                m.groupValues[2] == "올해" -> date(today.year, month, day)
                m.groupValues[2] == "작년" -> date(today.year - 1, month, day)
                else -> yearless(month, day, today)
            }
        },
        Regex("""(?<![\d/.,-])(\d{1,2})/(\d{1,2})(?![\d/]|[.,-]\d)""") to Rule { m, now ->
            yearless(m.int(1), m.int(2), now.toLocalDate())
        },
        Regex("""(?<![\d/.,-])(?<!\d월)(?<!\d월 )(\d{1,2})일(?!\s*(?:간|동안|치|째|정도|만에|차|분|씩|마다|이내|걸))(?!\s*(?:뒤|후|전))""") to Rule { m, now ->
            // 날짜만 말하면 다가오는 그 날(이번 달, 지났으면 다음 달)
            val today = now.toLocalDate()
            val day = m.int(1)
            val this_ = date(today.year, today.monthValue, day)
            if (this_ != null && !this_.isBefore(today)) this_
            else today.plusMonths(1).let { date(it.year, it.monthValue, day) }
        },
        Regex("""(?<![\d.,-])(\d{1,3})\s*(일|주일|주)\s*(?:뒤|후)""") to Rule { m, now ->
            val n = m.int(1).toLong()
            now.toLocalDate().plusDays(if (m.groupValues[2] == "일") n else n * 7)
        },
        Regex("""(?<![가-힣])(유|시|$SINO{1,2})월\s*($SINO{1,3})\s*일(?!\s*(?:간|동안))""") to Rule { m, now ->
            val month = when (m.groupValues[1]) { "유" -> 6; "시" -> 10; else -> sino(m.groupValues[1]) }
            val day = sino(m.groupValues[2])
            if (month == null || day == null) null else yearless(month, day, now.toLocalDate())
        },
        Regex("""(?<![가-힣])(하루|이틀|사흘|나흘|닷새|엿새|열흘|보름)\s*(?:뒤|후|있다가)""") to Rule { m, now ->
            now.toLocalDate().plusDays(dayCounts.getValue(m.groupValues[1]))
        },
        Regex("""(?<![가-힣])일주일\s*(?:뒤|후)""") to Rule { _, now -> now.toLocalDate().plusDays(7) },
        Regex("""(?<![가-힣])(내일\s*모레|오늘|내일|모레|글피|어제)""") to Rule { m, now ->
            val plus = when (m.groupValues[1]) {
                "오늘" -> 0L
                "내일" -> 1L
                "글피" -> 3L
                "어제" -> -1L
                else -> 2L
            }
            now.toLocalDate().plusDays(plus)
        },
        Regex("""(이번\s*주|다다음\s*주|다음\s*주|담\s*주)\s*([월화수목금토일])(?:요일|욜|(?=에(?![가-힣]))|(?![가-힣]))""") to Rule { m, now ->
            val word = m.groupValues[1]
            val weeks = when {
                word.startsWith("이번") -> 0L
                word.startsWith("다다음") -> 2L
                else -> 1L
            }
            now.toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                .plusWeeks(weeks).with(weekday(m.groupValues[2]))
        },
        Regex("""(?<![가-힣])([월화수목금토일])(?:요일|욜)""") to Rule { m, now ->
            now.toLocalDate().with(TemporalAdjusters.next(weekday(m.groupValues[1])))
        },
    )

    private const val AMPM = "(오전|오후|아침|저녁|밤|낮|새벽)"

    private fun clock(ampm: String, hour: Int, minute: Int, literal24: Boolean = false): LocalTime? {
        if (hour > 24 || minute > 59) return null
        val h = when (ampm) {
            "오전", "아침", "새벽" -> if (hour == 12) 0 else hour
            "오후", "저녁" -> if (hour < 12) hour + 12 else hour
            "낮" -> if (hour in 1..6) hour + 12 else hour
            "밤" -> when (hour) {
                12 -> 0
                in 1..4 -> hour
                in 5..11 -> hour + 12
                else -> hour
            }
            else -> if (!literal24 && hour in 1..7) hour + 12 else hour
        }
        return LocalTime.of(h % 24, minute)
    }

    private val timeRules: List<Pair<Regex, Rule<LocalTime>>> = listOf(
        Regex("""(?:$AMPM\s*)?(?<![\d.,:])(\d{1,2})\s*시(?!간|장|즌|리즈|청)(?:\s*(\d{1,2})\s*분|\s*(반))?""") to Rule { m, _ ->
            val minute = if (m.groupValues[4].isNotEmpty()) 30 else m.groupValues[3].toIntOrNull() ?: 0
            clock(m.groupValues[1], m.int(2), minute)
        },
        // "네 시작할게요"의 "네 시"를 읽지 않도록 뒤에 올 수 있는 말을 정해 둔다
        Regex(
            """(?:$AMPM\s*|(?<![가-힣]))(열한|열두|열|한|두|세|네|다섯|여섯|일곱|여덟|아홉)\s*시""" +
                """(?=\s|$|[.,!?~]|에|쯤|까지|부터|반|이|가|는|로|정도|경|요|면|인|$SINO)(?:\s*($SINO{1,3})\s*분|\s*(반)(?![가-힣]*장))?""",
        ) to Rule { m, _ ->
            val minute = if (m.groupValues[4].isNotEmpty()) 30 else if (m.groupValues[3].isEmpty()) 0 else sino(m.groupValues[3])
            minute?.let { clock(m.groupValues[1], hours.indexOf(m.groupValues[2]) + 1, it) }
        },
        Regex("""(?:$AMPM\s*)?(?<![\d:.])(\d{1,2}):(\d{2})(?![\d:])""") to Rule { m, _ ->
            // "07:00"처럼 0으로 시작하면 24시간 표기로 본다
            clock(m.groupValues[1], m.int(2), m.int(3), literal24 = m.groupValues[2].startsWith("0"))
        },
        Regex("""(?<![가-힣])(정오|자정)""") to Rule { m, _ ->
            if (m.groupValues[1] == "정오") LocalTime.NOON else LocalTime.MIDNIGHT
        },
    )

    private fun MatchResult.int(i: Int) = groupValues[i].toInt()

    private fun <T : Any> first(text: String, rules: List<Pair<Regex, Rule<T>>>, now: LocalDateTime): Found<T>? =
        rules.mapNotNull { (regex, rule) ->
            regex.findAll(text).firstNotNullOfOrNull { m -> rule.read(m, now)?.let { Found(it, m.range) } }
        }.minWithOrNull(compareBy<Found<T>> { it.range.first }.thenByDescending { it.range.last })

    /** 처음 나오는 날짜와 시각을 읽는다. 시각만 있으면 오늘(이미 지났으면 내일). 없으면 null. */
    fun parse(text: String, now: LocalDateTime): ParsedDate? {
        val d = first(text, dateRules, now)
        val t = first(text, timeRules, now)
        val date = d?.value ?: t?.let {
            val today = now.toLocalDate()
            if (today.atTime(it.value).isBefore(now)) today.plusDays(1) else today
        } ?: return null
        val ranges = listOfNotNull(d?.range, t?.range)
        return ParsedDate(date, t?.value, ranges.minOf { it.first }..ranges.maxOf { it.last }, d != null)
    }

    private val rough = Regex("""^(?:은|는|도|에)?\s*(아침|오전|점심|오후|저녁|밤)(?![가-힣]*(?:마다|내내))""")
    private val roughTimes = mapOf("아침" to 8, "오전" to 10, "점심" to 12, "오후" to 15, "저녁" to 18, "밤" to 21)

    /** 몇 시인지 없이 "오늘 저녁"처럼 말했을 때의 짐작: 말한 낱말과 시각. 확인 화면에서만 쓴다. */
    fun roughTime(text: String, now: LocalDateTime): Pair<String, LocalTime>? {
        val p = parse(text, now)?.takeIf { it.dated && it.time == null } ?: return null
        val word = rough.find(text.substring(p.span.last + 1))?.groupValues?.get(1) ?: return null
        return (word to LocalTime.of(roughTimes.getValue(word), 0)).takeIf { p.date.atTime(it.second) > now }
    }

    /** 일정 제목 제안: 날짜·시각 부분을 뺀 첫 줄. */
    fun suggestTitle(text: String, now: LocalDateTime): String {
        var line = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return ""
        repeat(3) {
            val p = parse(line, now) ?: return@repeat
            var rest = line.substring(p.span.last + 1)
            rest = rest.replaceFirst(Regex("^(에서|에는|에|부터|까지|은|는)(?![가-힣])"), "")
            line = (line.substring(0, p.span.first).trim() + " " + rest.trim()).trim()
        }
        val title = line.ifEmpty { text.trim().lineSequence().first() }
        return title.take(40).trim()
    }
}
