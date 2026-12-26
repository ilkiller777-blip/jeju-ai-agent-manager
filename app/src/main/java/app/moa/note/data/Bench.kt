package app.moa.note.data

import android.content.Context
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.Random

/** "1년치 쌓기 시험": 진짜 기록과 분리된 임시 DB에 인공 글을 넣어 크기와 속도를 잰다. */
object Bench {
    const val DB = "bench.db"

    /** 하루치 글 길이(글자 수): 10×1200, 200×14, 10×60, 3×100 */
    val DAY: List<Int> = List(10) { 1200 } + List(200) { 14 } + List(10) { 60 } + List(3) { 100 }

    class Report(val records: Long, val textBytes: Long, val dbBytes: Long, val seconds: Double, val searchMillis: Double)

    private val words = ("회의 견적 계약 납품 일정 예약 고객 담당자 현장 공사 자재 발주 입금 송금 영수증 세금 계산서 사무실 창고 " +
        "배송 택배 주문 취소 변경 확인 검토 승인 보고 결재 서류 신청 접수 마감 연장 방문 상담 문의 답변 전화 문자 사진 도면 " +
        "설계 시공 감리 점검 수리 교체 설치 철거 청소 주차 식당 점심 저녁 약속 모임 병원 약국 학교 학원 은행 보험 대출 이자 " +
        "월세 관리비 전기 수도 가스 인터넷 통신 요금 할인 행사 광고 홍보 매출 지출 예산 정산 급여 휴가 출장 교육 면접 채용 " +
        "여행 항공권 숙소 렌터카 날씨 바람 태풍 귤 밭 수확 선별 포장 출하 시장 가격 단가 수량 규격 색상 크기 무게 " +
        "오전 오후 이번 다음 지난 먼저 다시 함께 직접 빨리 천천히 모두 일부 추가 별도 무료 유료 가능 불가 필요 완료 예정 " +
        "부탁 감사 죄송 안녕 수고 연락 전달 공유 참고 정리 저장 기억 준비 시작 진행 중단 종료 결정 협의 조율 요청 제안").split(" ")
    private val particles = listOf("", "", "", "은", "는", "이", "가", "을", "를", "에", "도", "로", "와", "에서", "까지")
    private val endings = listOf("했습니다.", "해 주세요.", "부탁드립니다.", "예정입니다.", "할게요.", "됐어요.", "확인 바랍니다.", "어떨까요?", "")

    /** 정해진 씨앗에서 항상 같은 글을 만든다. */
    fun text(random: Random, length: Int): String {
        val sb = StringBuilder()
        var inSentence = 0
        while (sb.length < length) {
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(words[random.nextInt(words.size)]).append(particles[random.nextInt(particles.size)])
            if (random.nextInt(12) == 0) sb.append(' ').append(random.nextInt(100_000))
            if (++inSentence >= 4 + random.nextInt(8)) {
                sb.append(' ').append(endings[random.nextInt(endings.size)])
                inSentence = 0
            }
        }
        sb.setLength(length)
        return sb.toString()
    }

    fun cleanUp(context: Context) {
        context.deleteDatabase(DB)
    }

    suspend fun run(context: Context, days: Int = 365, progress: (Float) -> Unit): Report {
        cleanUp(context)
        val store = Store(context, DB)
        try {
            val job = currentCoroutineContext()
            val random = Random(42)
            val total = days * DAY.size
            val started = System.nanoTime()
            val first = System.currentTimeMillis() - days * 86_400_000L
            var done = 0
            while (done < total) {
                job.ensureActive()
                val end = minOf(done + 2000, total)
                store.transaction {
                    for (i in done until end) {
                        val body = text(random, DAY[i % DAY.size])
                        store.insert(first + i * (86_400_000L / DAY.size), Kind.MEMO, body.take(30), "시험", body)
                    }
                }
                done = end
                progress(done.toFloat() / total)
            }
            store.checkpoint()
            val seconds = (System.nanoTime() - started) / 1e9
            val (records, textBytes) = store.totals()
            val dbBytes = store.fileSize()

            val queries = 20
            val searchStart = System.nanoTime()
            repeat(queries) {
                job.ensureActive()
                store.search(listOf(words[random.nextInt(words.size)], words[random.nextInt(words.size)]))
            }
            val searchMillis = (System.nanoTime() - searchStart) / 1e6 / queries
            return Report(records, textBytes, dbBytes, seconds, searchMillis)
        } finally {
            store.close()
            cleanUp(context)
        }
    }
}
