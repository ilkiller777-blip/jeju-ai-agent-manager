package app.moa.note.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import app.moa.note.core.Codec
import app.moa.note.core.Grams
import app.moa.note.core.QueryParser

object Kind {
    const val MEMO = "memo"
    const val SHARE = "share"
    const val EVENT = "event"
    const val CHAT = "chat"
    /** 통화·대화를 글로 옮긴 것. ts는 대화한 시각. */
    const val VOICE = "voice"
}

/** [ext]는 가져온 대화의 고유 값("gpt:대화:질문"), [seq]는 그 대화 안의 순서. */
data class Rec(
    val id: Long,
    val ts: Long,
    val kind: String,
    val title: String,
    val source: String,
    val body: String,
    val ext: String? = null,
    val seq: Int = 0,
)

class ChatStats(val count: Int, val first: Long, val last: Long)

class Hit(val rec: Rec, val matched: Int)

/**
 * 색인(idx)은 본문을 갖지 않는 FTS4라 행을 지울 수 없다. 그래서 rec에서만 지우고, 검색은 항상
 * rec과 결합해 지운 기록이 나오지 않게 한다. id는 AUTOINCREMENT라 다시 쓰이지 않는다.
 */
class Store(private val context: Context, private val name: String = "moa.db") :
    SQLiteOpenHelper(context, name, null, 2) {

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE rec(id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL, kind TEXT NOT NULL, " +
                "title TEXT NOT NULL, source TEXT NOT NULL, body BLOB NOT NULL, codec INTEGER NOT NULL, len INTEGER NOT NULL)",
        )
        db.execSQL("CREATE INDEX rec_ts ON rec(ts)")
        db.execSQL(CREATE_IDX)
        onUpgrade(db, 1, 2)
    }

    /** 1 → 2: 열을 더하기만 하므로 기존 기록과 색인은 그대로다. */
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE rec ADD COLUMN ext TEXT")
            db.execSQL("ALTER TABLE rec ADD COLUMN seq INTEGER NOT NULL DEFAULT 0")
            db.execSQL("CREATE UNIQUE INDEX rec_ext ON rec(ext)")
        }
    }

    fun <T> transaction(block: () -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val result = block()
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    fun insert(
        ts: Long,
        kind: String,
        title: String,
        source: String,
        body: String,
        ext: String? = null,
        seq: Int = 0,
    ): Long = transaction {
        val encoded = Codec.encode(body)
        val id = writableDatabase.insertOrThrow(
            "rec",
            null,
            ContentValues().apply {
                put("ts", ts)
                put("kind", kind)
                put("title", title)
                put("source", source)
                put("body", encoded.bytes)
                put("codec", encoded.codec)
                put("len", encoded.originalSize)
                put("ext", ext)
                put("seq", seq)
            },
        )
        index(id, title, body)
        id
    }

    /** 같은 시각·종류·글의 기록이 있으면 그 id. */
    fun same(ts: Long, kind: String, body: String): Long? =
        list("SELECT $COLS FROM rec r WHERE r.ts = $ts AND r.kind = ?", kind).firstOrNull { it.body == body }?.id

    private fun index(id: Long, title: String, body: String) =
        writableDatabase.execSQL("INSERT INTO idx(docid, t) VALUES(?, ?)", arrayOf<Any>(id, Grams.index("$title\n$body")))

    fun delete(id: Long) {
        writableDatabase.delete("rec", "id=?", arrayOf(id.toString()))
    }

    /** 고치기 = 새로 넣고 옛것 지우기. 처음 저장한 시각은 유지한다. */
    fun edit(id: Long, title: String, body: String): Long? = transaction {
        get(id)?.let { old ->
            delete(id) // ext가 겹치지 않게 먼저 지운다
            insert(old.ts, old.kind, title, old.source, body, old.ext, old.seq)
        }
    }

    fun get(id: Long): Rec? =
        readableDatabase.rawQuery("SELECT $COLS FROM rec r WHERE id=?", arrayOf(id.toString()))
            .use { if (it.moveToFirst()) it.rec() else null }

    fun recent(limit: Int = 100, chat: Boolean? = null): List<Rec> =
        list("SELECT $COLS FROM rec r WHERE ${kindFilter(chat)} ORDER BY ts DESC, id DESC LIMIT $limit")

    fun byExt(ext: String): Rec? =
        list("SELECT $COLS FROM rec r WHERE ext=?", ext).firstOrNull()

    fun setSeq(id: Long, seq: Int) = writableDatabase.execSQL("UPDATE rec SET seq=? WHERE id=?", arrayOf<Any>(seq, id))

    /** 같은 대화의 바로 앞과 뒤 질문. */
    fun neighbors(rec: Rec): Pair<Rec?, Rec?> {
        val range = conversationRange(rec) ?: return null to null
        val ids = readableDatabase.rawQuery("SELECT id FROM rec WHERE ext >= ? AND ext < ? ORDER BY seq, ts, id", range)
            .use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }
        val at = ids.indexOf(rec.id)
        if (at < 0) return null to null
        return ids.getOrNull(at - 1)?.let(::get) to ids.getOrNull(at + 1)?.let(::get)
    }

    /** [from] 이상 [until] 미만에서 [rec]의 시각에 가까운 다른 기록. 같은 대화는 뺀다. */
    fun around(rec: Rec, from: Long, until: Long, limit: Int = 5): List<Rec> {
        val range = conversationRange(rec)
        val other = if (range == null) "" else " AND (r.ext IS NULL OR r.ext < ? OR r.ext >= ?)"
        return list(
            "SELECT $COLS FROM rec r WHERE r.id != ${rec.id} AND r.ts >= $from AND r.ts < $until$other " +
                "ORDER BY ABS(r.ts - ${rec.ts}), r.id LIMIT $limit",
            *range.orEmpty(),
        )
    }

    private fun conversationRange(rec: Rec): Array<String>? {
        val ext = rec.ext ?: return null
        val head = ext.substringBeforeLast(':')
        return arrayOf("$head:", "$head;") // ';'는 ':' 바로 다음 글자
    }

    private fun list(sql: String, vararg args: String): List<Rec> =
        readableDatabase.rawQuery(sql, args).use { c -> buildList { while (c.moveToNext()) add(c.rec()) } }

    private fun kindFilter(chat: Boolean?) = when (chat) {
        null -> "1"
        true -> "r.kind = '${Kind.CHAT}'"
        false -> "r.kind != '${Kind.CHAT}'"
    }

    /** 오래된 것부터 하나씩(내보내기용). */
    fun forEach(action: (Rec) -> Unit) {
        readableDatabase.rawQuery("SELECT $COLS FROM rec r ORDER BY ts, id", null)
            .use { c -> while (c.moveToNext()) action(c.rec()) }
    }

    /**
     * 일치한 낱말 수가 많은 순, 같으면 최신순. 낱말이 없으면 기간 안의 기록 전부. [from] 이상 [until] 미만.
     * [chat]: true면 가져온 대화만, false면 그 밖의 기록만.
     */
    fun search(keywords: List<String>, from: Long? = null, until: Long? = null, limit: Int = 50, chat: Boolean? = null, voice: Boolean = false): List<Hit> {
        var where = "${period(from, until)} AND ${kindFilter(chat)}"
        if (voice) where += " AND r.kind = '${Kind.VOICE}'"
        val sql = if (keywords.isEmpty()) {
            "SELECT $COLS, 0 FROM rec r WHERE $where ORDER BY r.ts DESC, r.id DESC LIMIT $limit"
        } else {
            "SELECT $COLS, h.n FROM (${matches(keywords)}) h " +
                "JOIN rec r ON r.id = h.docid WHERE $where ORDER BY h.n DESC, r.ts DESC, r.id DESC LIMIT $limit"
        }
        val args = keywords.map { Grams.match(it) }.toTypedArray()
        return readableDatabase.rawQuery(sql, args).use { c ->
            buildList { while (c.moveToNext()) add(Hit(c.rec(), c.getInt(COL_COUNT))) }
        }
    }

    /** 표시 개수 제한 없이 센 가져온 대화의 수와 처음·마지막 시각. [all]이면 낱말이 모두 든 것만. */
    fun chatStats(keywords: List<String>, from: Long?, until: Long?, all: Boolean): ChatStats? {
        val source = if (keywords.isEmpty()) {
            "rec r"
        } else {
            val having = if (all) " WHERE n >= ${keywords.size}" else ""
            "(SELECT docid FROM (${matches(keywords)})$having) h JOIN rec r ON r.id = h.docid"
        }
        val args = keywords.map { Grams.match(it) }.toTypedArray()
        return readableDatabase.rawQuery(
            "SELECT COUNT(*), MIN(r.ts), MAX(r.ts) FROM $source WHERE ${period(from, until)} AND ${kindFilter(true)}",
            args,
        ).use { it.moveToFirst(); if (it.getInt(0) == 0) null else ChatStats(it.getInt(0), it.getLong(1), it.getLong(2)) }
    }

    private fun period(from: Long?, until: Long?) =
        "r.ts >= ${from ?: Long.MIN_VALUE} AND r.ts < ${until ?: Long.MAX_VALUE}"

    private fun matches(keywords: List<String>): String {
        val union = keywords.joinToString(" UNION ALL ") { "SELECT docid FROM idx WHERE idx MATCH ?" }
        return "SELECT docid, COUNT(*) AS n FROM ($union) GROUP BY docid"
    }

    /** 같은 #태그, 같은 전화번호, 제목의 드문 낱말을 공유하는 기록. */
    fun related(rec: Rec, limit: Int = 5): List<Rec> {
        val text = "${rec.title}\n${rec.body}"
        val tags = Grams.hashtags(text)
        val phones = Grams.phones(text)
        val words = Grams.words(rec.title)
            .filterNot(QueryParser::isFiller)
            .map(QueryParser::stripParticle)
            .filter { w -> w.length >= 2 && !w.all { it.isDigit() } }
            .distinct()
            .map { it to count(it) }
            .filter { it.second in 2..40 }
            .sortedBy { it.second }
            .take(3)
            .map { it.first }

        val conversation = conversationRange(rec)?.first()
        val score = HashMap<Long, Int>()
        val found = HashMap<Long, Rec>()
        fun add(word: String, points: Int, check: (String) -> Boolean) {
            for (hit in search(listOf(word), limit = 40)) {
                val other = hit.rec
                if (other.id == rec.id || (conversation != null && other.ext?.startsWith(conversation) == true)) continue
                if (!check("${other.title}\n${other.body}")) continue
                found[other.id] = other
                score.merge(other.id, points, Int::plus)
            }
        }
        for (tag in tags.take(5)) add(Grams.words(tag).firstOrNull() ?: continue, 3) { tag in Grams.hashtags(it) }
        for (phone in phones.take(5)) add(phone, 3) { phone in Grams.phones(it) }
        for (word in words) add(word, 1) { word in Grams.normalize(it) }

        return found.values
            .sortedWith(compareByDescending<Rec> { score.getValue(it.id) }.thenByDescending { it.ts })
            .take(limit)
    }

    private fun count(word: String): Int = readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM idx JOIN rec r ON r.id = idx.docid WHERE idx MATCH ?",
        arrayOf(Grams.match(word)),
    ).use { it.moveToFirst(); it.getInt(0) }

    /** 기록 수와 원문(UTF-8) 크기 */
    fun totals(): Pair<Long, Long> =
        readableDatabase.rawQuery("SELECT COUNT(*), COALESCE(SUM(len), 0) FROM rec", null)
            .use { it.moveToFirst(); it.getLong(0) to it.getLong(1) }

    fun chatCount(): Long = readableDatabase.rawQuery("SELECT COUNT(*) FROM rec r WHERE ${kindFilter(true)}", null)
        .use { it.moveToFirst(); it.getLong(0) }

    fun deleteChats(): Int = writableDatabase.delete("rec", "kind=?", arrayOf(Kind.CHAT))

    /**
     * 지운 글의 흔적을 없앤다. 색인을 남은 기록으로 새로 만들고(한 트랜잭션이라 중간에 꺼져도 옛 색인이 남는다),
     * VACUUM으로 파일을 다시 쓴 뒤 WAL을 비운다. 메인 스레드에서 부르지 않는다.
     */
    fun purge() {
        transaction {
            val db = writableDatabase
            db.execSQL("DROP TABLE idx")
            db.execSQL(CREATE_IDX)
            var last = 0L
            while (true) {
                val batch = list("SELECT $COLS FROM rec r WHERE r.id > $last ORDER BY r.id LIMIT 200")
                if (batch.isEmpty()) break
                batch.forEach { index(it.id, it.title, it.body) }
                last = batch.last().id
            }
        }
        writableDatabase.execSQL("VACUUM")
        check(checkpoint()) { "checkpoint busy" }
    }

    /** 휴대폰에서 실제로 차지하는 크기(임시 기록 파일 포함). */
    fun fileSize(): Long {
        val path = context.getDatabasePath(name).path
        return listOf("", "-wal", "-journal", "-shm").sumOf { java.io.File(path + it).length() }
    }

    /** 임시 기록 파일을 본 파일에 합친다(크기 측정 전). */
    fun checkpoint(): Boolean =
        writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() && it.getInt(0) == 0 }

    private fun Cursor.rec(): Rec {
        val id = getLong(0)
        val bytes = if (isNull(5)) largeBody(id) else getBlob(5)
        return Rec(id, getLong(1), getString(2), getString(3), getString(4), Codec.decode(bytes, getInt(6)), getString(7), getInt(8))
    }

    /** 한 줄은 2MB를 넘으면 읽히지 않으므로, 큰 본문은 나눠 읽는다. */
    private fun largeBody(id: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var at = 1
        do {
            val part = readableDatabase.rawQuery("SELECT substr(body, $at, $CHUNK) FROM rec WHERE id=$id", null)
                .use { it.moveToFirst(); it.getBlob(0) }
            out.write(part)
            at += CHUNK
        } while (part.size == CHUNK)
        return out.toByteArray()
    }

    private companion object {
        const val CHUNK = 500_000
        const val CREATE_IDX = "CREATE VIRTUAL TABLE idx USING fts4(content=\"\", t)"
        const val COLS = "r.id, r.ts, r.kind, r.title, r.source, " +
            "CASE WHEN length(r.body) > $CHUNK THEN NULL ELSE r.body END, r.codec, r.ext, r.seq"
        const val COL_COUNT = 9
    }
}
