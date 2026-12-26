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
}

data class Rec(val id: Long, val ts: Long, val kind: String, val title: String, val source: String, val body: String)

class Hit(val rec: Rec, val matched: Int)

/**
 * 색인(idx)은 본문을 갖지 않는 FTS4라 행을 지울 수 없다. 그래서 rec에서만 지우고, 검색은 항상
 * rec과 결합해 지운 기록이 나오지 않게 한다. id는 AUTOINCREMENT라 다시 쓰이지 않는다.
 */
class Store(private val context: Context, private val name: String = "moa.db") :
    SQLiteOpenHelper(context, name, null, 1) {

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE rec(id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL, kind TEXT NOT NULL, " +
                "title TEXT NOT NULL, source TEXT NOT NULL, body BLOB NOT NULL, codec INTEGER NOT NULL, len INTEGER NOT NULL)",
        )
        db.execSQL("CREATE INDEX rec_ts ON rec(ts)")
        db.execSQL("CREATE VIRTUAL TABLE idx USING fts4(content=\"\", t)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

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

    fun insert(ts: Long, kind: String, title: String, source: String, body: String): Long = transaction {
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
            },
        )
        writableDatabase.execSQL("INSERT INTO idx(docid, t) VALUES(?, ?)", arrayOf<Any>(id, Grams.index("$title\n$body")))
        id
    }

    fun delete(id: Long) {
        writableDatabase.delete("rec", "id=?", arrayOf(id.toString()))
    }

    /** 고치기 = 새로 넣고 옛것 지우기. 처음 저장한 시각은 유지한다. */
    fun edit(id: Long, title: String, body: String): Long? = transaction {
        get(id)?.let { old ->
            val newId = insert(old.ts, old.kind, title, old.source, body)
            delete(id)
            newId
        }
    }

    fun get(id: Long): Rec? =
        readableDatabase.rawQuery("SELECT $COLS FROM rec r WHERE id=?", arrayOf(id.toString()))
            .use { if (it.moveToFirst()) it.rec() else null }

    fun recent(limit: Int = 100): List<Rec> =
        readableDatabase.rawQuery("SELECT $COLS FROM rec r ORDER BY ts DESC, id DESC LIMIT $limit", null)
            .use { c -> buildList { while (c.moveToNext()) add(c.rec()) } }

    /** 오래된 것부터 하나씩(내보내기용). */
    fun forEach(action: (Rec) -> Unit) {
        readableDatabase.rawQuery("SELECT $COLS FROM rec r ORDER BY ts, id", null)
            .use { c -> while (c.moveToNext()) action(c.rec()) }
    }

    /** 일치한 낱말 수가 많은 순, 같으면 최신순. 낱말이 없으면 기간 안의 기록 전부. [from] 이상 [until] 미만. */
    fun search(keywords: List<String>, from: Long? = null, until: Long? = null, limit: Int = 50): List<Hit> {
        val where = "r.ts >= ${from ?: Long.MIN_VALUE} AND r.ts < ${until ?: Long.MAX_VALUE}"
        val sql = if (keywords.isEmpty()) {
            "SELECT $COLS, 0 FROM rec r WHERE $where ORDER BY r.ts DESC, r.id DESC LIMIT $limit"
        } else {
            val union = keywords.joinToString(" UNION ALL ") { "SELECT docid FROM idx WHERE idx MATCH ?" }
            "SELECT $COLS, h.n FROM (SELECT docid, COUNT(*) AS n FROM ($union) GROUP BY docid) h " +
                "JOIN rec r ON r.id = h.docid WHERE $where ORDER BY h.n DESC, r.ts DESC, r.id DESC LIMIT $limit"
        }
        val args = keywords.map { Grams.match(it) }.toTypedArray()
        return readableDatabase.rawQuery(sql, args).use { c ->
            buildList { while (c.moveToNext()) add(Hit(c.rec(), c.getInt(8))) }
        }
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

        val score = HashMap<Long, Int>()
        val found = HashMap<Long, Rec>()
        fun add(word: String, points: Int, check: (String) -> Boolean) {
            for (hit in search(listOf(word), limit = 40)) {
                val other = hit.rec
                if (other.id == rec.id || !check("${other.title}\n${other.body}")) continue
                found[other.id] = other
                score.merge(other.id, points, Int::plus)
            }
        }
        for (tag in tags) add(Grams.words(tag).firstOrNull() ?: continue, 3) { tag in Grams.hashtags(it) }
        for (phone in phones) add(phone, 3) { phone in Grams.phones(it) }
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

    /** 휴대폰에서 실제로 차지하는 크기(임시 기록 파일 포함). */
    fun fileSize(): Long {
        val path = context.getDatabasePath(name).path
        return listOf("", "-wal", "-journal", "-shm").sumOf { java.io.File(path + it).length() }
    }

    /** 임시 기록 파일을 본 파일에 합친다(크기 측정 전). */
    fun checkpoint() {
        writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
    }

    private fun Cursor.rec() = Rec(
        getLong(0), getLong(1), getString(2), getString(3), getString(4), Codec.decode(getBlob(5), getInt(6)),
    )

    private companion object {
        const val COLS = "r.id, r.ts, r.kind, r.title, r.source, r.body, r.codec, r.len"
    }
}
