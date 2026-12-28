package app.moa.note

import android.content.pm.PackageManager
import app.moa.note.core.QueryParser
import app.moa.note.data.Bench
import app.moa.note.data.CalEvent
import app.moa.note.data.CalendarRepo
import app.moa.note.data.Export
import app.moa.note.data.Kind
import app.moa.note.data.Search
import app.moa.note.data.Store
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.StringWriter
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
class StoreTest {
    private val context = RuntimeEnvironment.getApplication()
    private val store = Store(context, "test.db")
    private val zone = ZoneId.of("Asia/Seoul")

    @After fun close() = store.close()

    private fun add(body: String, ts: Long = 1000, title: String = body.take(20)) =
        store.insert(ts, Kind.MEMO, title, "메모", body)

    private fun ids(vararg words: String) = store.search(words.toList()).map { it.rec.id }

    @Test fun insertAndSearchKorean() {
        val a = add("견적서를 보냈습니다", ts = 1)
        val b = add("귤 수확 견적 회의", ts = 2)
        add("점심 약속", ts = 3)
        assertEquals(listOf(b, a), ids("견적"))
        assertEquals(listOf(a), ids("견적서"))
        assertEquals(listOf(b, a), ids("견적", "귤")) // 낱말 수가 많은 것 먼저
        assertEquals(listOf(b), ids("귤"))
        assertEquals(emptyList<Long>(), ids("적회"))
        assertEquals("견적서를 보냈습니다", store.get(a)!!.body)
    }

    @Test fun periodFilter() {
        add("견적 옛날", ts = 10)
        val b = add("견적 최근", ts = 100)
        assertEquals(listOf(b), store.search(listOf("견적"), from = 50, until = 200).map { it.rec.id })
        assertEquals(listOf(b), store.search(emptyList(), from = 50, until = 200).map { it.rec.id })
    }

    @Test fun deleteHidesStaleIndexAndIdsAreNotReused() {
        val a = add("비밀 견적")
        store.delete(a)
        assertEquals(emptyList<Long>(), ids("견적"))
        assertNull(store.get(a))
        val b = add("다른 내용")
        assertTrue(b > a)
        assertEquals(emptyList<Long>(), ids("견적"))
        assertEquals(1L, store.totals().first)
    }

    @Test fun edit() {
        val a = add("견적 전달", ts = 777)
        val b = store.edit(a, "새 제목", "계약 완료")!!
        assertEquals(emptyList<Long>(), ids("견적"))
        assertEquals(listOf(b), ids("계약"))
        assertEquals(listOf(b), ids("제목"))
        assertEquals(777L, store.get(b)!!.ts)
        assertNull(store.edit(a, "x", "y"))
        assertEquals(1L, store.totals().first)
    }

    @Test fun longAndEmojiBodies() {
        val body = "현장 점검 결과 🍊 ".repeat(1000)
        val a = add(body)
        assertEquals(body, store.get(a)!!.body)
        assertEquals(body.toByteArray().size.toLong(), store.totals().second)
    }

    @Test fun related() {
        val a = add("#감귤 출하 준비 010-1234-5678", title = "선과장 방문")
        val tag = add("#감귤 가격 확인", title = "가격")
        val phone = add("연락 01012345678", title = "연락")
        val word = add("선과장 위치", title = "위치")
        add("#감귤나무 전정", title = "전정")
        add("상관없는 글", title = "기타")
        val found = store.related(store.get(a)!!).map { it.id }
        assertEquals(setOf(tag, phone, word), found.toSet())
    }

    @Test fun naturalSearchMergesCalendar() {
        val today = LocalDate.of(2026, 12, 26)
        fun at(d: String) = LocalDate.parse(d).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val a = add("견적 통화", ts = at("2026-12-16"))
        add("견적 통화", ts = at("2026-12-22"))
        val allDay = CalendarRepo.times(LocalDate.parse("2026-12-14"), null, zone)
        val events = listOf(CalEvent("견적 마감", "", allDay.start, true), CalEvent("점심", "", at("2026-12-15"), false))
        val r = Search.run(store, events, QueryParser.parse("지난주에 견적 얘기 언제 했지?", today), zone)
        assertEquals(listOf(a, null), r.map { it.recId })
        assertEquals("달력", r[1].source)
    }

    @Test fun calendarEventWithSameTitleAsRecordIsStillShown() {
        val today = LocalDate.of(2026, 12, 26)
        add("견적 회의", title = "견적 회의")
        val begin = today.minusDays(3).atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
        val r = Search.run(store, listOf(CalEvent("견적 회의", "", begin, false)), QueryParser.parse("견적", today), zone)
        assertEquals(2, r.size)
    }

    @Test fun eventTimes() {
        val day = LocalDate.of(2026, 12, 28)
        val allDay = CalendarRepo.times(day, null, zone)
        assertEquals("UTC", allDay.zone)
        assertEquals(day.toEpochDay() * 86_400_000L, allDay.start)
        assertEquals(allDay.start + 86_400_000L, allDay.end)
        val timed = CalendarRepo.times(day, LocalTime.of(15, 0), zone)
        assertEquals("Asia/Seoul", timed.zone)
        assertEquals(timed.start + 3_600_000L, timed.end)
        assertEquals(day.atTime(15, 0).atZone(zone).toInstant().toEpochMilli(), timed.start)
    }

    @Test fun export() {
        add("내보낼 내용 😀", ts = 0, title = "제목")
        val out = StringWriter()
        Export.write(store, out, zone)
        assertTrue(out.toString().contains("## 1970-01-01 09:00 · 제목"))
        assertTrue(out.toString().contains("내보낼 내용 😀"))
    }

    @Test fun benchmarkLeavesNothingAndRealStoreUntouched() = runBlocking {
        add("진짜 기록")
        val report = Bench.run(context, days = 3) {}
        assertEquals(3L * 223, report.records)
        assertTrue(report.dbBytes > 0 && report.textBytes > 0)
        assertFalse(context.getDatabasePath(Bench.DB).exists())
        assertEquals(1L, store.totals().first)
    }

    @Test fun manifestPermissions() {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        val requested = info.requestedPermissions!!.toList()
        assertFalse("android.permission.INTERNET" in requested)
        assertEquals(
            setOf(
                "android.permission.READ_CALENDAR", "android.permission.WRITE_CALENDAR",
                "android.permission.POST_NOTIFICATIONS", "android.permission.RECORD_AUDIO",
                "android.permission.RECEIVE_BOOT_COMPLETED", "android.permission.SCHEDULE_EXACT_ALARM",
            ),
            requested.filter { it.startsWith("android.permission.") }.toSet(),
        )
        assertEquals(0, info.applicationInfo!!.flags and android.content.pm.ApplicationInfo.FLAG_ALLOW_BACKUP)
        @Suppress("DEPRECATION")
        val services = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SERVICES).services!!
        assertEquals(
            "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE",
            services.single { it.name.endsWith("MessageListener") }.permission,
        )
    }
}
