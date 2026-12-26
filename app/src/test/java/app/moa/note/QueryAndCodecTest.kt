package app.moa.note

import app.moa.note.core.Codec
import app.moa.note.core.Grams
import app.moa.note.core.Period
import app.moa.note.core.QueryParser
import app.moa.note.data.Search
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.text.Normalizer
import java.time.LocalDate

class QueryAndCodecTest {
    private val today = LocalDate.of(2026, 12, 26)
    private fun q(s: String) = QueryParser.parse(s, today)
    private fun period(from: String, until: String) = Period(LocalDate.parse(from), LocalDate.parse(until))

    @Test fun naturalQuestion() {
        val r = q("지난주에 견적 얘기 언제 했지?")
        assertEquals(listOf("견적"), r.keywords)
        assertEquals(period("2026-12-14", "2026-12-21"), r.period)
    }

    @Test fun periods() {
        assertEquals(period("2026-12-26", "2026-12-27"), q("오늘 뭐 있었어").period)
        assertEquals(period("2026-12-25", "2026-12-26"), q("어제 받은 문자 내용").period)
        assertEquals(period("2026-12-24", "2026-12-25"), q("그제").period)
        assertEquals(period("2026-12-21", "2026-12-28"), q("이번 주 일정 알려줘").period)
        assertEquals(period("2026-12-01", "2027-01-01"), q("이번달").period)
        assertEquals(period("2026-11-01", "2026-12-01"), q("지난달에 입금").period)
        assertEquals(period("2026-01-01", "2027-01-01"), q("올해 계약").period)
        assertEquals(period("2025-01-01", "2026-01-01"), q("작년 계약").period)
        assertEquals(period("2026-03-01", "2026-04-01"), q("3월에 공사 얘기").period)
        assertEquals(period("2025-03-01", "2025-04-01"), q("작년 3월 공사").period)
        assertEquals(period("2026-03-05", "2026-03-06"), q("3월 5일에 뭐 했지").period)
        assertNull(q("귤 가격").period)
    }

    @Test fun keywords() {
        assertEquals(listOf("귤", "가격"), q("귤 가격 알려줘").keywords)
        assertEquals(listOf("거래처", "회의"), q("거래처랑 회의 언제였지").keywords)
        assertEquals(listOf("자재", "발주"), q("자재 발주한 거 찾아줘").keywords)
        assertEquals(emptyList<String>(), q("언제 했지?").keywords)
        assertEquals("회의", QueryParser.stripParticle("회의"))
        assertEquals("견적서", QueryParser.stripParticle("견적서를"))
    }

    @Test fun grams() {
        assertEquals("견적 적서 a 12", Grams.index("견적서 A 12"))
        assertEquals("견적", Grams.index(Normalizer.normalize("견적", Normalizer.Form.NFD)))
    }

    @Test fun codecRoundTrip() {
        val samples = listOf("", "a", "안녕", "😀🍊 귤 👨‍👩‍👧", "견적서를 보냈습니다. ".repeat(5000))
        for (s in samples) {
            val e = Codec.encode(s)
            assertEquals(s, Codec.decode(e.bytes, e.codec))
            assertEquals(s.toByteArray().size, e.originalSize)
        }
        assertEquals(0, Codec.encode("안녕").codec)
        assertArrayEquals("안녕".toByteArray(), Codec.encode("안녕").bytes)
        val long = Codec.encode("견적서를 보냈습니다. ".repeat(5000))
        assertEquals(1, long.codec)
        assert(long.bytes.size < long.originalSize / 10)
    }

    @Test fun snippet() {
        val s = Search.snippet("가".repeat(200) + "견적" + "나".repeat(200), listOf("견적"))
        assert("견적" in s && s.startsWith("…") && s.endsWith("…"))
    }
}
