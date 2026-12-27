package app.moa.note.core

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.text.Normalizer
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** 대화에서 찾은 약속 후보 한 건. [sentence]는 원래 말. */
data class Candidate(val sentence: String, val date: LocalDate, val time: LocalTime?)

/** 파일 이름에서 읽은 것. 모르면 null. */
data class TalkName(val call: Boolean, val party: String?, val time: LocalDateTime?)

/** 통화·대화를 글로 옮긴 것을 다루는 순수 함수. AI 없이 낱말 규칙만 쓴다. */
object Talk {
    private const val CLOCK = """\d{1,2}:\d{2}(?::\d{2})?"""
    private const val SPEAKER = """(?:(?:참석자|화자|발화자|스피커|[Ss]peaker)\s*\d{0,2}|(?:나|상대방?)(?=\s*[:：]))"""

    /** 줄 앞의 말한 사람 표시와 녹음 위치(00:12). 약속 시각으로 읽으면 안 된다. */
    private val labels = listOf(
        Regex("""^\s*$SPEAKER\s*(?:[\[(]?$CLOCK[\])]?)?\s*[:：]?\s*"""),
        Regex("""^\s*(?:[\[(]$CLOCK[\])]|0\d:\d{2}(?::\d{2})?|\d{1,2}:\d{2}:\d{2})\s*[:：-]?\s*"""),
        Regex("""^\s*[^\s:]{1,12}(?:\s\d{1,2})?\s+(?:0\d:\d{2}(?::\d{2})?|[\[(]$CLOCK[\])])\s*$"""),
        Regex("""^\s*$CLOCK\s*$"""),
        Regex("""(?<![\d:])00:\d{2}(?::\d{2})?(?![\d:])"""),
    )
    private val sentenceEnd = Regex("""(?<=[.!?…。])\s+""")

    /** 줄바꿈과 문장 부호로 나눈 말 한 마디씩. */
    fun utterances(text: String): List<String> =
        Normalizer.normalize(text, Normalizer.Form.NFC).lineSequence()
            .map { line -> labels.fold(line) { s, r -> r.replace(s, "") } }
            .flatMap { it.split(sentenceEnd) }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()

    private val cue = Regex(
        "만나|만날|만남|뵙|뵐|뵈[요러]|봬|보자|볼까|봅시다|(?<=\\s)봐요?(?=[\\s.!?~]*$)|가겠|갈게|갈께|갈래|가자|가기로|올게|올께|오세요|오기로|" +
            "들를|들르|들러|방문|회의|미팅|상담|면접|모임|예약|약속|(?<!지금)(?<!여태)까지|보내|입금|송금|결제|마감|제출|" +
            "점심|저녁|식사|밥|먹자|하자|하기로|줄게|줄께|드릴게|드릴께|드리겠|도착|출발|픽업|배송|진료",
    )
    /** 이미 지난 일이나 취소를 말하는 표현 */
    private val pastTalk = Regex("만났|뵀|봤(?!으면)|갔었|갔다\\s*[왔온]|다녀왔|다녀온|했었|먹었|갔는데|왔었|(?:지난|저번)\\s*(?:주|달)|작년|취소")
    private val pastWords = Regex("어제|그저께|그제(?!서)|아까|지난\\s*번에?|저번에?")

    private class Read(val text: String, val date: LocalDate, val time: LocalTime?, val dated: Boolean, val cue: String?)

    private fun read(u: String, now: LocalDateTime): Read? {
        if (pastTalk.containsMatchIn(u)) return null
        val cleaned = pastWords.replace(u, " ")
        val p = DateParser.parse(cleaned, now) ?: return null
        // "어제 3시 …"처럼 지난 때만 말한 것은 뺀다
        if (cleaned != u && !p.dated) return null
        if (p.date.isBefore(now.toLocalDate())) return null
        return Read(u, p.date, p.time, p.dated, cue.find(u)?.value)
    }

    /**
     * 약속 후보. 날짜는 [now] = 대화한 시각 기준이라 "내일"은 말한 날의 다음 날이다.
     * 날짜와 시각이 이어진 두 마디에 나뉘어 있으면 합친다.
     */
    fun find(text: String, now: LocalDateTime, max: Int = 10): List<Candidate> {
        val all = utterances(text)
        val reads = all.map { read(it, now) }
        val found = LinkedHashMap<Triple<LocalDate, LocalTime?, String?>, Candidate>()
        fun add(sentence: String, date: LocalDate, time: LocalTime?, word: String?) {
            found.putIfAbsent(Triple(date, time, word.takeIf { time == null }), Candidate(sentence, date, time))
        }
        var i = 0
        while (i < all.size) {
            val a = reads[i]
            val b = reads.getOrNull(i + 1)
            if (a != null && b != null && (a.cue != null || b.cue != null)) {
                val day = if (a.dated && a.time == null && !b.dated && b.time != null) a
                else if (b.dated && b.time == null && !a.dated && a.time != null) b
                else null
                if (day != null) {
                    add("${a.text} ${b.text}", day.date, a.time ?: b.time, a.cue ?: b.cue)
                    i += 2
                    continue
                }
            }
            if (a != null && (a.cue != null || (a.dated && a.time != null))) add(a.text, a.date, a.time, a.cue)
            i++
        }
        val timed = found.values.filter { it.time != null }.map { it.date }.toSet()
        return found.values.filterNot { it.time == null && it.date in timed }.take(max)
    }

    /** 가장 많은 낱말이 든 마디와 그 앞뒤 마디. */
    fun around(body: String, keywords: List<String>): String {
        val all = utterances(body)
        if (all.isEmpty()) return ""
        val counts = all.map { u -> keywords.count { u.contains(it, ignoreCase = true) } }
        val at = counts.indices.maxByOrNull { counts[it] }!!
        return (at - 1..at + 1).filter { it in all.indices }.joinToString("\n") { i ->
            val u = all[i]
            val hit = keywords.map { u.indexOf(it, ignoreCase = true) }.filter { it >= 0 }.minOrNull() ?: 0
            val start = (hit - 20).coerceAtLeast(0)
            val end = (start + 60).coerceAtMost(u.length)
            (if (start > 0) "…" else "") + u.substring(start, end) + (if (end < u.length) "…" else "")
        }
    }

    private val stamp = Regex(
        """^(.*?)[\s_-]*(?<!\d)(20\d{6}|\d{6})(?!\d)(?:[\s_-]+(\d{2})(\d{2})(\d{2})?(?!\d))?.*$""",
    )
    private val callHead = Regex("""^통화[\s_]*녹음[\s_-]*""")
    private val voiceHead = Regex("""^음성(?:[\s_]*녹음)?(?:[\s_-]*\d{1,3}$|(?![가-힣]))""")

    /** "통화 녹음 홍길동_241203_153012.txt" 같은 삼성 녹음 파일 이름. */
    fun parseName(name: String?): TalkName {
        val plain = Normalizer.normalize(name.orEmpty(), Normalizer.Form.NFC)
            .replace(Regex("""\.(txt|m4a|mp3|amr|wav)(?=$|\.)""", RegexOption.IGNORE_CASE), "")
            .trim()
        val m = stamp.find(plain)
        var head = (m?.groupValues?.get(1) ?: plain).trim(' ', '_', '-')
        val call = callHead.containsMatchIn(head)
        head = callHead.replace(head, "")
        head = voiceHead.replace(head, "").trim(' ', '_', '-')
        val time = m?.let {
            val d = it.groupValues[2].let { s -> if (s.length == 6) "20$s" else s }
            runCatching {
                LocalDate.of(d.take(4).toInt(), d.substring(4, 6).toInt(), d.substring(6).toInt()).atTime(
                    it.groupValues[3].toIntOrNull() ?: 12,
                    it.groupValues[4].toIntOrNull() ?: 0,
                )
            }.getOrNull()
        }
        return TalkName(call, head.ifEmpty { null }, time)
    }

    /** UTF-8/UTF-16 표시(BOM)를 먼저 보고, UTF-8이 아니면 MS949(옛 한글 방식)로 읽는다. */
    fun decode(bytes: ByteArray): String {
        fun starts(vararg b: Int) = bytes.size >= b.size && b.indices.all { bytes[it] == b[it].toByte() }
        return when {
            starts(0xEF, 0xBB, 0xBF) -> String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
            starts(0xFF, 0xFE) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            starts(0xFE, 0xFF) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            else -> try {
                Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
            } catch (e: CharacterCodingException) {
                String(bytes, korean)
            }
        }
    }

    private val korean: Charset by lazy {
        listOf("x-windows-949", "windows-949", "MS949").firstOrNull { Charset.isSupported(it) }
            ?.let(Charset::forName) ?: Charset.forName("EUC-KR")
    }
}
