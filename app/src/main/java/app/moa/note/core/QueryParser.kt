package app.moa.note.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/** [from] 이상 [until] 미만 */
data class Period(val from: LocalDate, val until: LocalDate)

/** [chat]이면 가져온 GPT 대화에서만 찾는다. [gptNamed]는 GPT를 직접 말한 경우. [voice]면 통화·대화 기록을 먼저 본다. */
data class Query(
    val keywords: List<String>,
    val period: Period?,
    val chat: Boolean = false,
    val gptNamed: Boolean = false,
    val voice: Boolean = false,
)

object QueryParser {
    private const val TAIL = "(?:에서|에는|에|의|부터|까지|에도|은|는|도)?"

    private val relative = Regex(
        "(?<![가-힣])(그저께|그제|어제|오늘|내일|지난\\s*주|저번\\s*주|이번\\s*주|다음\\s*주|" +
            "지난\\s*달|저번\\s*달|이번\\s*달|다음\\s*달|올해|작년)$TAIL",
    )
    private val month = Regex("(?<!\\d)(?:(올해|작년)\\s*)?(1[0-2]|[1-9])\\s*월(?!요)(?:\\s*([0-3]?\\d)\\s*일)?$TAIL")

    private const val GPT = "(?:(?:챗|chat)\\s*)?(?:gpt|지피티)"
    private val gpt = Regex(GPT)
    private val gptTarget = Regex("$GPT\\s*(?:에게|한테|에)")
    private val gptWord = Regex("$GPT(?:에게서|에게|한테서|한테|에서|에|으로|로|랑|하고|은|는|이|가|을|를)?(?:는|도)?")
    private val asked = Regex("물어\\s*[봤본보]|질문\\s*(?:했|한|하였)")
    private val spoken = Regex(
        "(?<![가-힣])(?:(?:통화|전화|대화)\\s*(?:(?:할|한|했던|하던)?\\s*때|에서|로)(?:는|도)?(?![가-힣])|(?:통화|전화|대화)\\s*(?:했|한\\s)[가-힣]*|말했[가-힣]*)",
    )
    private val otherPerson = Regex("[가-힣]+(?:에게|한테)")
    private val askWords = Regex("물어.*|여쭤.*|질문.{0,4}|대화.{0,2}|처음.{0,2}|최근.{0,2}|마지막.{0,3}|가장|번|예전.{0,2}|전에|지난번.{0,2}")

    private val fillers = setOf(
        "얘기", "이야기", "말", "내용", "관련", "관련된", "대한", "대해", "대해서", "것", "거", "걸", "건", "게", "좀", "그", "저", "이",
        "때", "적", "한", "한거", "했던", "받은", "보낸", "나눈", "나온", "일정", "메모", "기록", "찾아", "보여", "알려", "들려",
        "검색", "검색해", "해", "줘", "에", "의", "은", "는", "도", "랑", "하고", "있던", "있는", "뭐", "뭘", "왜",
    )
    private val fillerPatterns = listOf(
        Regex("(언제|어디|무슨|어떤|뭐|뭘|무엇|누구|누가|어느|어떻게|몇).{0,3}"),
        Regex("(했|하였|있었|있지|있어|있나|있니|였|었|됐|되었|말했|말한).{0,4}"),
        Regex("(얘기|이야기)(했|한|하|였|였던|를|가|는).{0,4}"),
        Regex(".*(해줘|줄래|주세요|줘|줄래요)"),
    )
    private val particles = listOf(
        "에서는", "에게서", "한테서", "으로는", "이랑은", "에서", "에게", "한테", "으로", "이랑", "하고", "부터", "까지",
        "처럼", "보다", "에는", "랑", "은", "는", "이", "가", "을", "를", "에", "의", "도", "로", "와", "과", "만",
    )

    private val verbEndings = listOf("했던", "했는", "하는", "했", "한", "할")

    /** "발주한" → "발주" */
    private fun stripEnding(word: String): String {
        val e = verbEndings.firstOrNull { word.endsWith(it) && word.length - it.length >= 2 }
        return if (e == null) word else word.dropLast(e.length)
    }

    /** 조사를 떼되 두 글자는 남긴다(덜 떼도, 더 떼도 부분 일치로 찾을 수 있게). */
    fun stripParticle(word: String): String {
        val p = particles.firstOrNull { word.endsWith(it) && word.length - it.length >= 2 }
        return if (p == null) word else word.dropLast(p.length)
    }

    fun isFiller(word: String) = word in fillers || fillerPatterns.any { it.matches(word) }

    fun parse(input: String, today: LocalDate): Query {
        var text = Grams.normalize(input)
        var period: Period? = null

        val m = month.find(text)
        if (m != null) {
            val mon = m.groupValues[2].toInt()
            val year = when (m.groupValues[1]) {
                "올해" -> today.year
                "작년" -> today.year - 1
                else -> if (mon <= today.monthValue) today.year else today.year - 1
            }
            val first = LocalDate.of(year, mon, 1)
            val day = m.groupValues[3].toIntOrNull()
            val date = day?.let { runCatching { first.withDayOfMonth(it) }.getOrNull() }
            period = if (date != null) Period(date, date.plusDays(1)) else Period(first, first.plusMonths(1))
            text = text.replaceRange(m.range, " ")
        } else {
            val r = relative.find(text)
            if (r != null) {
                period = periodOf(r.groupValues[1].replace(" ", ""), today)
                text = text.replaceRange(r.range, " ")
            }
        }

        val named = gpt.containsMatchIn(text)
        val chat = gptTarget.containsMatchIn(text) ||
            (asked.containsMatchIn(text) && (named || !otherPerson.containsMatchIn(text)))
        if (chat) text = gptWord.replace(text, " ")
        // "통화 때", "말했"은 낱말로 찾지 않고 통화·대화 기록을 먼저 보는 표시로 쓴다
        val voice = !chat && spoken.containsMatchIn(text)
        if (voice) text = spoken.replace(text, " ")

        val keywords = Grams.words(text)
            .filterNot { isFiller(it) || (chat && askWords.matches(it)) }
            .map { stripEnding(stripParticle(it)) }
            .filterNot(::isFiller)
            .distinct()
            .take(8)
        return Query(keywords, period, chat, chat && named, voice)
    }

    private fun periodOf(word: String, today: LocalDate): Period {
        fun days(from: LocalDate, n: Long = 1) = Period(from, from.plusDays(n))
        fun month(first: LocalDate) = Period(first, first.plusMonths(1))
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val first = today.withDayOfMonth(1)
        val jan = today.withDayOfYear(1)
        return when (word) {
            "오늘" -> days(today)
            "내일" -> days(today.plusDays(1))
            "어제" -> days(today.minusDays(1))
            "그제", "그저께" -> days(today.minusDays(2))
            "이번주" -> days(monday, 7)
            "지난주", "저번주" -> days(monday.minusWeeks(1), 7)
            "다음주" -> days(monday.plusWeeks(1), 7)
            "이번달" -> month(first)
            "지난달", "저번달" -> month(first.minusMonths(1))
            "다음달" -> month(first.plusMonths(1))
            "올해" -> Period(jan, jan.plusYears(1))
            else -> Period(jan.minusYears(1), jan)
        }
    }
}
