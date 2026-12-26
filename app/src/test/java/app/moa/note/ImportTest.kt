package app.moa.note

import android.database.sqlite.SQLiteDatabase
import app.moa.note.core.Grams
import app.moa.note.core.QueryParser
import app.moa.note.data.CalEvent
import app.moa.note.data.GptImport
import app.moa.note.data.Handoff
import app.moa.note.data.Kind
import app.moa.note.data.Search
import app.moa.note.data.Store
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 모든 글은 지어낸 것. */
@RunWith(RobolectricTestRunner::class)
class ImportTest {
    private val context = RuntimeEnvironment.getApplication()
    private val store = Store(context, "import.db")
    private val zone = ZoneId.of("Asia/Seoul")
    private val today = LocalDate.of(2026, 12, 26)

    @After fun close() = store.close()

    private fun message(id: String, role: String, text: Any?, time: Double? = null, type: String = "text", hidden: Boolean = false) =
        JSONObject()
            .put("id", id)
            .put("author", JSONObject().put("role", role))
            .put("create_time", time ?: JSONObject.NULL)
            .put("content", JSONObject().put("content_type", type).put("parts", if (text is JSONArray) text else JSONArray().put(text)))
            .put("metadata", if (hidden) JSONObject().put("is_visually_hidden_from_conversation", true) else JSONObject.NULL)

    private fun node(id: String, parent: String?, message: JSONObject?) =
        id to JSONObject().put("id", id).put("parent", parent ?: JSONObject.NULL).put("children", JSONArray())
            .put("message", message ?: JSONObject.NULL)

    private fun conversation(id: String, title: String?, current: String?, vararg nodes: Pair<String, JSONObject>) =
        JSONObject().put("conversation_id", id).put("title", title ?: JSONObject.NULL).put("create_time", 1_700_000_000.5)
            .put("current_node", current ?: JSONObject.NULL).put("unknown_field", JSONObject().put("x", JSONArray()))
            .put("mapping", JSONObject().apply { nodes.forEach { put(it.first, it.second) } })

    private fun simple(id: String, question: String, answer: String?, time: Double = 1_700_000_100.0): JSONObject {
        val nodes = mutableListOf(node("r$id", null, null), node("u$id", "r$id", message("u$id", "user", question, time)))
        if (answer != null) nodes.add(node("a$id", "u$id", message("a$id", "assistant", answer, time + 1)))
        return conversation(id, "대화 $id", null, *nodes.toTypedArray())
    }

    private fun array(vararg items: Any) = JSONArray().apply { items.forEach { put(it) } }.toString()

    private fun zip(vararg files: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, text) in files) {
                z.putNextEntry(ZipEntry(name))
                z.write(text.toByteArray())
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun import(bytes: ByteArray) = runBlocking { GptImport.run(bytes.inputStream(), store) {} }

    private fun bodies() = store.recent(1000).map { it.body }.toSet()

    @Test fun upgradeFromVersion1KeepsRecordsAndSearch() {
        val name = "old.db"
        val file = context.getDatabasePath(name)
        file.parentFile!!.mkdirs()
        // v0.1의 onCreate와 똑같이
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL(
                "CREATE TABLE rec(id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL, kind TEXT NOT NULL, " +
                    "title TEXT NOT NULL, source TEXT NOT NULL, body BLOB NOT NULL, codec INTEGER NOT NULL, len INTEGER NOT NULL)",
            )
            db.execSQL("CREATE INDEX rec_ts ON rec(ts)")
            db.execSQL("CREATE VIRTUAL TABLE idx USING fts4(content=\"\", t)")
            val long = "귤 수확 견적 회의 ".repeat(200)
            val packed = app.moa.note.core.Codec.encode(long)
            db.execSQL(
                "INSERT INTO rec(ts, kind, title, source, body, codec, len) VALUES(5, 'memo', '옛 메모', '메모', ?, ?, ?)",
                arrayOf<Any>(packed.bytes, packed.codec, packed.originalSize),
            )
            db.execSQL("INSERT INTO idx(docid, t) VALUES(1, ?)", arrayOf(Grams.index("옛 메모\n$long")))
            db.execSQL(
                "INSERT INTO rec(ts, kind, title, source, body, codec, len) VALUES(6, 'share', '둘', '카카오톡', ?, 0, 6)",
                arrayOf<Any>("안녕".toByteArray()),
            )
            db.execSQL("INSERT INTO idx(docid, t) VALUES(2, ?)", arrayOf(Grams.index("둘\n안녕")))
            db.version = 1
        }
        val upgraded = Store(context, name)
        assertEquals(2L, upgraded.totals().first)
        assertEquals("귤 수확 견적 회의 ".repeat(200), upgraded.get(1)!!.body)
        assertEquals("카카오톡", upgraded.get(2)!!.source)
        assertEquals(listOf(1L), upgraded.search(listOf("견적")).map { it.rec.id })
        val id = upgraded.insert(7, Kind.CHAT, "새", "GPT", "견적 질문", "gpt:c:m", 0)
        assertEquals(3L, id)
        assertEquals(listOf(3L, 1L), upgraded.search(listOf("견적")).map { it.rec.id })
        upgraded.close()
    }

    @Test fun splitFilesBranchesCyclesNullsHiddenAndBroken() {
        val branch = conversation(
            "b", null, "a2",
            node("root", null, null),
            node("s", "root", message("s", "system", "시스템 지시", 1.0)),
            node("h", "s", message("h", "user", "숨긴 사용자 설정", 2.0, hidden = true)),
            node("u1", "h", message("u1", "user", "귤 병충해 방제 방법", 1_700_000_200.0)),
            node("old", "u1", message("old", "assistant", "버려진 갈래의 답", 3.0)),
            node("t", "u1", message("t", "assistant", "생각 중", 4.0, type = "thoughts")),
            node("call", "t", message("call", "assistant", "search()", 4.0).put("recipient", "web")),
            node("tool", "call", message("tool", "tool", "도구 결과", 4.0)),
            node("a1", "tool", message("a1", "assistant", "방제는 이렇게 합니다\uE200cite\uE202turn0\uE201", 5.0)),
            node("u2", "a1", message("u2", "user", array().let {
                JSONArray().put(JSONObject().put("content_type", "image_asset_pointer"))
                    .put("이 사진은?").put(JSONObject().put("content_type", "video_pointer")).put(JSONObject.NULL)
            }, null, type = "multimodal_text")),
            node("a2", "u2", message("a2", "assistant", "잎마름병으로 보입니다", 6.0)),
        )
        val cycle = conversation(
            "c", "순환", "a",
            node("u", "a", message("u", "user", "순환 질문", 7.0)),
            node("a", "u", message("a", "assistant", "순환 답", 8.0)),
        )
        val noMapping = JSONObject().put("id", "x").put("title", "깨짐").put("mapping", "문자열")
        val report = import(
            zip(
                "conversations-000.json" to array(branch, noMapping, 5, JSONObject.NULL),
                "export/conversations-001.json" to array(cycle, simple("d", "따로 질문", null)),
                "chat.html" to "<html>",
                "shared_conversations.json" to array(simple("no", "읽으면 안 됨", null)),
            ),
        )
        assertEquals(3, report.conversations)
        assertEquals(3, report.broken)
        assertEquals(4, report.added)
        val all = bodies()
        assertTrue("나: 귤 병충해 방제 방법\n\nGPT: 방제는 이렇게 합니다" in all)
        assertTrue("나: (사진)\n이 사진은?\n(파일)\n\nGPT: 잎마름병으로 보입니다" in all)
        assertTrue("나: 따로 질문" in all)
        assertEquals(4, all.size)
        val first = store.byExt("gpt:b:u1")!!
        assertEquals("귤 병충해 방제 방법", first.title) // 제목이 없으면 질문 첫머리
        assertEquals(1_700_000_200_000, first.ts)
        assertEquals("GPT", first.source)
        assertEquals(1_700_000_000_500, store.byExt("gpt:b:u2")!!.ts) // 시각이 없으면 대화 시각
        val (prev, next) = store.neighbors(first)
        assertNull(prev)
        assertEquals("gpt:b:u2", next!!.ext)
    }

    @Test fun reimportAddsOnlyNewAndReplacesChanged() {
        val one = zip("conversations.json" to array(simple("1", "감귤 가격", null), simple("2", "날씨", "맑아요")))
        assertEquals(2, import(one).added)
        val again = import(one)
        assertEquals(listOf(0, 0, 2), listOf(again.added, again.changed, again.same))
        val newer = zip(
            "conversations.json" to
                array(simple("1", "감귤 가격", "올랐어요"), simple("2", "날씨", "맑아요"), simple("3", "새 질문", "답")),
        )
        val third = import(newer)
        assertEquals(listOf(1, 1, 1), listOf(third.added, third.changed, third.same))
        assertEquals(3L, store.totals().first)
        assertEquals("나: 감귤 가격\n\nGPT: 올랐어요", store.byExt("gpt:1:u1")!!.body)
        assertEquals(1, store.search(listOf("올랐어요")).size)
    }

    @Test fun bareJsonTruncatedAndUnrelatedFiles() {
        assertEquals(1, import(("\uFEFF\n " + array(simple("1", "맨 파일", "답"))).toByteArray()).added)
        val cut = array(simple("2", "앞 대화", "답"), simple("3", "뒤 대화", "답"))
        val report = import(zip("conversations.json" to cut.substring(0, cut.length - 40)))
        assertEquals(1, report.added)
        assertEquals(1, report.broken)
        assertTrue(report.cut)
        assertFalse(import(zip("readme.txt" to "x")).found)
        assertFalse(import("그냥 글".toByteArray()).found)
        assertFalse(import(ByteArray(0)).found)
    }

    @Test fun cancelStopsAndRerunCompletes() {
        val all = array(*Array(500) { simple("$it", "질문 $it", "답") }).toByteArray()
        var finished = false
        val result = runCatching {
            runBlocking {
                val job = coroutineContext.job
                GptImport.run(all.inputStream(), store) { if (it.conversations >= 300) job.cancel() }
                finished = true
            }
        }
        assertTrue(result.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertFalse(finished)
        assertEquals(200L, store.totals().first) // 저장을 마친 묶음만
        val rerun = import(all)
        assertEquals(listOf(300, 200), listOf(rerun.added, rerun.same))
    }

    @Test fun fiftyMegabytesWithoutHoldingTheFile() {
        val file = File(context.cacheDir, "big.json")
        val filler = "x".repeat(200_000) // 가져오지 않는 도구 출력
        file.bufferedWriter().use { w ->
            w.write("[")
            repeat(250) { i ->
                val c = simple("$i", "질문 $i 감귤 선별", "답변 ".repeat(1500))
                c.getJSONObject("mapping").put("tool$i", node("tool$i", "a$i", message("tool$i", "tool", filler)).second)
                if (i > 0) w.write(",")
                w.write(c.toString())
            }
            w.write("]")
        }
        assertTrue(file.length() > 50_000_000)
        val runtime = Runtime.getRuntime()
        fun used(): Long {
            System.gc()
            return runtime.totalMemory() - runtime.freeMemory()
        }
        val before = used()
        var peak = before
        var calls = 0
        val started = System.nanoTime()
        val report = runBlocking {
            file.inputStream().use { GptImport.run(it, store) { if (calls++ % 25 == 0) peak = maxOf(peak, used()) } }
        }
        println(
            "IMPORT ${file.length() / 1_000_000}MB ${(System.nanoTime() - started) / 1e9}s, " +
                "heap growth ${(peak - before) / 1_000_000}MB",
        )
        assertEquals(250, report.added)
        assertTrue("heap ${peak - before}", peak - before < 30_000_000)
        file.delete()
    }

    @Test fun veryLargeRecordIsReadableEverywhere() {
        val random = java.util.Random(1)
        // 압축이 잘 안 되는 3MB 넘는 본문
        val body = String(CharArray(1_300_000) { (0xAC00 + random.nextInt(11_000)).toChar() })
        val id = store.insert(1, Kind.CHAT, "큰 대화", "GPT", "$body 끝표시", "gpt:big:1", 0)
        assertEquals("$body 끝표시", store.get(id)!!.body)
        assertEquals(1, store.recent().size)
        assertEquals(1, store.search(listOf("끝표시")).size)
        val out = java.io.StringWriter()
        app.moa.note.data.Export.write(store, out, zone)
        assertTrue(out.toString().endsWith("끝표시\n"))
    }

    @Test fun askedQuestionFiltersChats() {
        fun q(s: String) = QueryParser.parse(s, today)
        for (s in listOf("GPT에게 귤 병충해 언제 물어봤지?", "지피티한테 귤 병충해 물어본 적 있어?", "챗 지피티한테 귤 병충해 질문했던 거",
            "챗GPT에 귤 병충해 처음 언제 물어봤더라", "귤 병충해 언제 물어봤지")) {
            assertTrue(s, q(s).chat)
            assertEquals(s, listOf("귤", "병충해"), q(s).keywords)
        }
        assertFalse(q("GPT 요금").chat)
        assertEquals(listOf("gpt", "요금"), q("GPT 요금").keywords)
        assertFalse(q("거래처에게 물어봤던 견적").chat)
        assertTrue(q("GPT한테 뭐 물어봤지").keywords.isEmpty())
        assertFalse(q("지난주 견적").chat)

        store.insert(1, Kind.MEMO, "메모", "메모", "귤 병충해 메모")
        // 대화가 없으면 "물어봤"만으로는 거르지 않는다
        assertEquals(1, Search.run(store, emptyList(), q("귤 언제 물어봤지"), zone).size)
        assertEquals(0, Search.run(store, emptyList(), q("GPT에게 귤 물어봤지"), zone).size)
        store.insert(2, Kind.CHAT, "대화", "GPT", "나: 귤 병충해", "gpt:c:1", 0)
        val events = listOf(CalEvent("귤 병충해", "", 3, false))
        assertEquals(listOf(Kind.CHAT), Search.run(store, events, q("GPT에게 귤 물어봤지"), zone).map { it.kind })
    }

    @Test fun summaryCountsBeyondTheLimitAndMemosAreNotCrowdedOut() {
        repeat(70) { store.insert(1000L + it, Kind.CHAT, "대화", "GPT", "나: 감귤 방제 $it", "gpt:c$it:1", 0) }
        store.insert(1, Kind.MEMO, "메모", "메모", "감귤 방제 메모")
        val query = QueryParser.parse("감귤 방제", today)
        val results = Search.run(store, emptyList(), query, zone)
        assertEquals(51, results.size)
        assertEquals(1, results.count(Filter.NOTES::accepts))
        val s = Search.summary(store, results, query, zone)!!
        assertEquals(listOf(70L, 1000L, 1069L, false), listOf(s.count.toLong(), s.first, s.last, s.anyWord))
        val partial = QueryParser.parse("감귤 없는말", today)
        val any = Search.summary(store, Search.run(store, emptyList(), partial, zone), partial, zone)!!
        assertEquals(70, any.count)
        assertTrue(any.anyWord)
        assertNull(Search.summary(store, emptyList(), query, zone))
    }

    @Test fun nearbyIsSameDayNearestFirstWithoutSameConversation() {
        fun at(day: Int, hour: Int) = LocalDate.of(2026, 12, day).atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
        val me = store.insert(at(10, 12), Kind.CHAT, "대화", "GPT", "나: 기준", "gpt:c:1", 0)
        store.insert(at(10, 12), Kind.CHAT, "대화", "GPT", "나: 같은 대화", "gpt:c:2", 1)
        val other = store.insert(at(10, 13), Kind.CHAT, "딴 대화", "GPT", "나: 다른 대화", "gpt:c2:1", 0)
        val memo = store.insert(at(10, 9), Kind.MEMO, "메모", "메모", "아침 메모")
        store.insert(at(11, 0), Kind.MEMO, "다음 날", "메모", "다음 날")
        val events = listOf(
            CalEvent("점심 약속", "", at(10, 14), false),
            CalEvent("전날 일정", "", at(9, 23), false),
        )
        val near = Search.nearby(store, events, store.get(me)!!, zone)
        assertEquals(listOf(other, null, memo), near.map { it.recId })
        repeat(6) { store.insert(at(10, 1), Kind.MEMO, "m", "메모", "m") }
        assertEquals(5, Search.nearby(store, events, store.get(me)!!, zone).size)
    }

    @Test fun handoffIsCapped() {
        val small = Handoff.compose("정리해 줘", listOf("가", "나"))
        assertEquals("정리해 줘\n\n---\n가\n\n---\n나", small.text)
        assertFalse(small.cut)
        val big = Handoff.compose("정리", List(10) { "🍊".repeat(20_000) })
        assertTrue(big.cut)
        assertTrue(big.text.length <= Handoff.LIMIT)
        assertTrue(big.text.endsWith("잘렸어요)"))
        assertEquals(big.text, String(big.text.toByteArray())) // 그림 글자가 반으로 잘리지 않는다
    }

    @Test fun purgeRemovesEveryTraceOfDeletedText() {
        val db = context.getDatabasePath("import.db")
        fun inFiles(word: String): Boolean {
            val needle = String(word.toByteArray(), Charsets.ISO_8859_1)
            return listOf("", "-wal").map { File(db.path + it) }.filter { it.exists() }
                .any { needle in String(it.readBytes(), Charsets.ISO_8859_1) }
        }
        fun terms(word: String): Int {
            val w = store.writableDatabase
            w.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS aux USING fts4aux(idx)")
            val n = w.rawQuery("SELECT COUNT(*) FROM aux WHERE term=?", arrayOf(word)).use { it.moveToFirst(); it.getInt(0) }
            w.execSQL("DROP TABLE aux")
            return n
        }
        val keep = store.insert(1, Kind.MEMO, "남길 것", "메모", "남길 내용")
        val memo = store.insert(2, Kind.MEMO, "지울 것", "메모", "ξψ 비밀")
        store.insert(3, Kind.CHAT, "대화", "GPT", "나: ЖЮ 비밀", "gpt:c:1", 0)
        store.delete(memo)
        assertTrue(terms("ξψ") > 0)
        assertTrue(inFiles("ξψ"))
        assertEquals(1, store.deleteChats())
        store.purge()
        assertEquals(0, terms("ξψ"))
        assertEquals(0, terms("жю"))
        for (gone in listOf("ξψ", "ЖЮ", "жю", "비밀")) assertFalse(gone, inFiles(gone))
        assertEquals(listOf(keep), store.search(listOf("남길")).map { it.rec.id })
        val next = store.insert(4, Kind.MEMO, "새", "메모", "새 남길 글")
        assertEquals(listOf(next, keep), store.search(listOf("남길")).map { it.rec.id })
    }
}
