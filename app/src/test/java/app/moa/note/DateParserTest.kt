package app.moa.note

import app.moa.note.core.DateParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

class DateParserTest {
    // 2026-12-26은 토요일
    private val now = LocalDateTime.of(2026, 12, 26, 10, 0)

    private fun check(text: String, date: String, time: String? = null) {
        val p = DateParser.parse(text, now)
        assertEquals("$text 날짜", LocalDate.parse(date), p?.date)
        assertEquals("$text 시각", time?.let(LocalTime::parse), p?.time)
    }

    private fun none(text: String) = assertNull(text, DateParser.parse(text, now))

    @Test fun relativeDays() {
        check("오늘 보자", "2026-12-26")
        check("내일은 어때", "2026-12-27")
        check("모레 만나요", "2026-12-28")
        check("내일모레 만나요", "2026-12-28")
        check("글피까지", "2026-12-29")
        check("어제 통화", "2026-12-25")
        check("3일 뒤 납품", "2026-12-29")
        check("10일 후에", "2027-01-05")
        check("2주 뒤 회의", "2027-01-09")
        check("2주후", "2027-01-09")
        check("일주일 뒤", "2027-01-02")
    }

    @Test fun weekdays() {
        check("이번주 금요일", "2026-12-25")
        check("다음주 월요일", "2026-12-28")
        check("다음 주 수에 봐", "2026-12-30")
        check("다다음주 화요일", "2027-01-05")
        check("월요일에 봅시다", "2026-12-28")
        check("토요일 점심", "2027-01-02")
        none("이번주 일정 알려줘")
    }

    @Test fun absoluteDates() {
        check("2027-03-05 방문", "2027-03-05")
        check("2027년 3월 5일", "2027-03-05")
        check("내년 3월 5일", "2027-03-05")
        check("12월 30일", "2026-12-30")
        check("12월 1일 있었던", "2026-12-01") // 60일 안쪽으로 지난 날짜는 올해
        check("3월 2일", "2027-03-02") // 60일 넘게 지났으면 내년
        check("12/31 마감", "2026-12-31")
        check("1/5 방문", "2027-01-05")
        check("30일에 입금", "2026-12-30")
        check("5일에 입금", "2027-01-05")
    }

    @Test fun times() {
        check("내일 오전 9시", "2026-12-27", "09:00")
        check("내일 오후 3시 30분", "2026-12-27", "15:30")
        check("내일 3시 반", "2026-12-27", "15:30")
        check("내일 7시", "2026-12-27", "19:00")
        check("내일 8시", "2026-12-27", "08:00")
        check("내일 12시", "2026-12-27", "12:00")
        check("내일 오전 12시", "2026-12-27", "00:00")
        check("내일 저녁 7시", "2026-12-27", "19:00")
        check("내일 아침 7시", "2026-12-27", "07:00")
        check("내일 밤 11시", "2026-12-27", "23:00")
        check("내일 낮 1시", "2026-12-27", "13:00")
        check("내일아침 7시", "2026-12-27", "07:00")
        check("내일 정오", "2026-12-27", "12:00")
        check("내일 자정", "2026-12-27", "00:00")
        check("내일 14:20", "2026-12-27", "14:20")
        check("내일 3:00", "2026-12-27", "15:00")
        check("내일 07:00", "2026-12-27", "07:00")
        check("3시에 보자", "2026-12-26", "15:00")
        check("오전 9시 회의", "2026-12-27", "09:00") // 이미 지난 시각이면 내일
    }

    @Test fun notDates() {
        none("3시간 걸려요")
        none("010-1234-5678")
        none("연락처 064-712-3456 입니다")
        none("가격은 1,200,000원")
        none("2월 30일")
        none("13/45")
        none("2026-13-01")
        none("25시")
        none("안내일정 참고")
        none("수정오류 확인")
        none("3일 걸립니다")
        none("버전 1.2/3.4")
    }

    @Test fun spanAndTitle() {
        val text = "다음주 월요일 오후 2시에 현장 방문"
        val p = DateParser.parse(text, now)!!
        assertEquals("다음주 월요일 오후 2시", text.substring(p.span.first, p.span.last + 1))
        assertEquals("현장 방문", DateParser.suggestTitle(text, now))
        assertEquals("견적 회의", DateParser.suggestTitle("12/30 15:00 견적 회의\n자료 지참", now))
    }
}
