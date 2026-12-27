package app.moa.note

import app.moa.note.core.Candidate
import app.moa.note.core.QueryParser
import app.moa.note.core.Talk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

class TalkTest {
    /** 2024년 12월 3일 화요일 15:30에 한 대화 */
    private val said = LocalDateTime.of(2024, 12, 3, 15, 30)

    private fun d(day: Int, month: Int = 12) = LocalDate.of(2024, month, day)
    private fun t(h: Int, m: Int = 0) = LocalTime.of(h, m)

    private fun one(line: String): Candidate? = Talk.find(line, said).also { assertTrue(line, it.size <= 1) }.firstOrNull()

    @Test fun appointments() {
        val cases = listOf(
            Triple("내일 3시에 만나요", d(4), t(15)),
            Triple("모레 오전 10시에 방문하겠습니다", d(5), t(10)),
            Triple("이번 주 금요일 저녁에 밥 먹자", d(6), null),
            Triple("다음 주 월요일 2시 회의 잡을게요", d(9), t(14)),
            Triple("그럼 12월 10일에 상담 예약해 드릴게요", d(10), null),
            Triple("오늘 6시까지 견적서 보내 주세요", d(3), t(18)),
            Triple("내일까지 계약금 입금 부탁드려요", d(4), null),
            Triple("토요일 점심 어때요", d(7), null),
            Triple("15일에 물건 가지러 갈게", d(15), null),
            Triple("5시 반에 올게", d(3), t(17, 30)),
            Triple("2시에 보자", d(4), t(14)), // 말한 시각보다 이르면 다음 날
            Triple("12/20 오전 11시", d(20), t(11)),
            Triple("내일 봐", d(4), null),
            Triple("서류 마감이 1월 5일입니다", LocalDate.of(2025, 1, 5), null),
            Triple("어제 말씀드린 자료는 내일까지 보낼게요", d(4), null),
            Triple("내일 세 시에 봐요", d(4), t(15)),
            Triple("모레 오전 열한 시 반에 회의해요", d(5), t(11, 30)),
            Triple("금요일 오후 두시 십오분까지 갈게요", d(6), t(14, 15)),
            Triple("내일 열두 시쯤 점심 먹자", d(4), t(12)),
            Triple("네 네 시에 만나요", d(3), t(16)),
            Triple("십이월 이십일일에 방문할게요", d(21), null),
            Triple("사흘 뒤에 보자", d(6), null),
            Triple("참석자 2 00:41 내일 저녁 7시에 뵙겠습니다", d(4), t(19)),
        )
        for ((line, date, time) in cases) {
            val c = one(line)
            assertEquals(line, date, c?.date)
            assertEquals(line, time, c?.time)
        }
    }

    @Test fun negatives() {
        for (line in listOf(
            "네 시작할게요 회의",
            "네 시간 회의했어요",
            "한시라도 빨리 보내 주세요",
            "이거 세 개 보내 주세요",
            "내일 3시 약속 취소할게요",
            "귤 한 상자에 2만 5천원이에요",
            "거기까지 3시간 걸려요",
            "어제 3시에 만났잖아요",
            "지난주 화요일에 회의했었는데",
            "작년 12월 20일에 점심 먹었어요",
            "지난번에 2시에 갔다 왔어",
            "아까 2시에 전화 왔던데",
            "오늘 날씨 참 좋네요",
            "내일은 비가 온대요",
            "3일 동안 밥도 못 먹었어",
            "참석자 1 00:12",
            "00:45 네 알겠습니다",
            "[12:05] 여보세요",
            "지금까지 고마웠어요",
            "11월 20일에 예약했던 거 취소됐대",
            "다음에 밥 한번 먹자",
        )) assertNull(line, one(line))
    }

    @Test fun speakerStampsAreNotTimes() {
        val text = """
            참석자 1 00:12
            여보세요. 내일 시간 괜찮으세요?
            참석자 2 00:18
            네 내일 만나요.
            화자 1 (01:02) 그럼 4시에 사무실로 오세요
        """.trimIndent()
        assertEquals(listOf(d(4) to t(16)), Talk.find(text, said).filter { it.time != null }.map { it.date to it.time })
        assertTrue(Talk.utterances(text).none { "00:1" in it || "참석자" in it || "01:02" in it })
    }

    @Test fun splitDateAndTimeAreCombined() {
        val c = Talk.find("그럼 금요일에 만날까요?\n네 3시가 좋아요.", said).single()
        assertEquals(d(6), c.date)
        assertEquals(t(15), c.time)
        assertEquals("그럼 금요일에 만날까요? 네 3시가 좋아요.", c.sentence)
        val reverse = Talk.find("2시에 방문할게요. 모레요.", said).single()
        assertEquals(d(5) to t(14), reverse.date to reverse.time)
    }

    @Test fun dedupedAndAtMostTen() {
        assertEquals(1, Talk.find("내일 3시에 만나요.\n네 내일 3시에 봬요.\n내일 만나요.", said).size)
        val many = (10..28).joinToString("\n") { "12월 ${it}일에 방문할게요" }
        assertEquals(10, Talk.find(many, said).size)
    }

    @Test fun relativeToConversationNotNow() {
        val old = LocalDateTime.of(2023, 3, 31, 9, 0)
        assertEquals(LocalDate.of(2023, 4, 1), Talk.find("내일 만나자", old).single().date)
    }

    @Test fun fileNames() {
        Talk.parseName("통화 녹음 홍길동_241203_153012.txt").let {
            assertEquals(Triple(true, "홍길동", said), Triple(it.call, it.party, it.time))
        }
        Talk.parseName("통화 녹음 01012345678_241203_153012.m4a.txt").let {
            assertEquals(Triple(true, "01012345678", said), Triple(it.call, it.party, it.time))
        }
        Talk.parseName("음성 241203_153012.txt").let {
            assertEquals(Triple(false, null, said), Triple(it.call, it.party, it.time))
        }
        Talk.parseName("음성녹음_20241203_1530(1).txt").let {
            assertEquals(Triple(false, null, said), Triple(it.call, it.party, it.time))
        }
        Talk.parseName("음성 001_241203_153012.txt").let { assertEquals(null, it.party) }
        Talk.parseName("거래처 회의_241203.txt").let {
            assertEquals("거래처 회의", it.party)
            assertEquals(said.toLocalDate(), it.time?.toLocalDate())
        }
        Talk.parseName("메모.txt").let { assertEquals("메모" to null, it.party to it.time) }
        assertNull(Talk.parseName("통화 녹음 홍길동_249999_153012").time)
        assertNull(Talk.parseName(null).party)
    }

    @Test fun decoding() {
        val s = "내일 3시에 만나요 똠방각하"
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        assertEquals(s, Talk.decode(s.toByteArray()))
        assertEquals(s, Talk.decode(bom + s.toByteArray()))
        assertEquals(s, Talk.decode(byteArrayOf(-1, -2) + s.toByteArray(Charsets.UTF_16LE)))
        assertEquals(s, Talk.decode(byteArrayOf(-2, -1) + s.toByteArray(Charsets.UTF_16BE)))
        assertEquals(s, Talk.decode(s.toByteArray(charset("x-windows-949"))))
    }

    @Test fun queryMarksVoice() {
        val today = LocalDate.of(2026, 12, 27)
        fun q(s: String) = QueryParser.parse(s, today)
        for (s in listOf("통화 때 견적 얼마랬지", "전화로 견적 뭐라고 했지", "견적 대화에서 뭐라 했어", "통화했던 견적", "견적 말했던 거")) {
            assertTrue(s, q(s).voice)
            assertEquals(s, listOf("견적"), q(s).keywords.filter { it != "얼마랬지" && it != "뭐라" })
        }
        assertEquals(false, q("전화번호 알려줘").voice)
        assertEquals(false, q("GPT 대화에서 귤 물어본 거").voice)
    }

    @Test fun snippetHasNeighbours() {
        val body = "참석자 1 00:01\n안녕하세요.\n견적은 삼백입니다.\n네 알겠습니다.\n끊어요."
        assertEquals("안녕하세요.\n견적은 삼백입니다.\n네 알겠습니다.", Talk.around(body, listOf("견적")))
    }
}
