package app.moa.note.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import app.moa.note.core.Codec
import app.moa.note.core.Grams
import app.moa.note.core.QueryParser
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

object Kind {
    const val MEMO = "memo"
    const val SHARE = "share"
    const val EVENT = "event"
    const val CHAT = "chat"
    /** 통화·대화를 글로 옮긴 것. ts는 대화한 시각. */
    const val VOICE = "voice"
    /** 알림에서 읽은 받은 메시지. ts는 받은 시각. */
    const val MSG = "msg"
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

/** 메시지에서 찾은 약속 한 건. [title]은 상대/방 이름, [state]는 [Found.NEW] 등. */
data class Found(
    val id: Long,
    val rec: Long,
    val date: LocalDate,
    val time: LocalTime?,
    val state: String,
    val sentence: String,
    val title: String,
    val source: String,
    val ts: Long,
) {
    companion object {
        const val NEW = "new"
        const val ADDED = "added"
        const val DISMISSED = "dismissed"
    }
}

/**
 * 기록의 알림 하나(한 기록에 여러 개). [date]·[time]은 약속, 알림은 [custom](직접 정한 시각)이거나
 * 약속 [before]분 전([Alerts.DAY_BEFORE]는 전날 오전 9시)이다. 시각이 없는 날짜는 그날 오전 9시가 기준이다.
 * 시간대가 바뀌어도 그 지역의 같은 시각에 울리도록 날짜·시각을 그대로 둔다.
 * [snooze]("10분 뒤 다시")가 있으면 그 시각이 우선한다.
 */
data class Remind(
    val rec: Long,
    val date: LocalDate,
    val time: LocalTime?,
    val before: Int,
    val snooze: Long? = null,
    val fired: Boolean = false,
    val custom: LocalDateTime? = null,
    val id: Long = 0,
) {
    fun at(zone: ZoneId): Long = snooze ?: when {
        custom != null -> custom.atZone(zone).toInstant().toEpochMilli()
        before == Alerts.DAY_BEFORE -> Alerts.dayAt(date).atZone(zone).toInstant().toEpochMilli()
        else -> date.atTime(time ?: DAY_START).atZone(zone).toInstant().toEpochMilli() - before * 60_000L
    }

    val isDayBefore get() = custom == null && (before == Alerts.DAY_BEFORE || (time == null && before == 24 * 60))
    val isHourBefore get() = custom == null && time != null && before == Alerts.HOUR_BEFORE

    companion object {
        val DAY_START: LocalTime = LocalTime.of(9, 0)
    }
}

class ChatStats(val count: Int, val first: Long, val last: Long)

class Hit(val rec: Rec, val matched: Int)

/**
 * 색인(idx)은 본문을 갖지 않는 FTS4라 행을 지울 수 없다. 그래서 rec에서만 지우고, 검색은 항상
 * rec과 결합해 지운 기록이 나오지 않게 한다. id는 AUTOINCREMENT라 다시 쓰이지 않는다.
 */
class Store(private val context: Context, private val name: String = "moa.db") :
    SQLiteOpenHelper(context, name, null, 4) {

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
        onUpgrade(db, 1, 4)
    }

    /** 1 → 2 → 3 → 4: 열과 표를 더하고 알림 표를 옮길 뿐이라 기존 기록·색인·알림은 그대로다. */
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE rec ADD COLUMN ext TEXT")
            db.execSQL("ALTER TABLE rec ADD COLUMN seq INTEGER NOT NULL DEFAULT 0")
            db.execSQL("CREATE UNIQUE INDEX rec_ext ON rec(ext)")
        }
        if (oldVersion < 3) {
            db.execSQL(
                "CREATE TABLE found(id INTEGER PRIMARY KEY AUTOINCREMENT, rec INTEGER NOT NULL, date TEXT NOT NULL, " +
                    "time TEXT, state TEXT NOT NULL, sentence TEXT NOT NULL)",
            )
            db.execSQL(
                "CREATE TABLE remind(rec INTEGER PRIMARY KEY, date TEXT NOT NULL, time TEXT, before INTEGER NOT NULL, " +
                    "snooze INTEGER, fired INTEGER NOT NULL DEFAULT 0)",
            )
            // 같은 알림을 두 번 처리하지 않기 위한 표시. 글이 아니라 해시만 둔다
            db.execSQL("CREATE TABLE seen(hash TEXT PRIMARY KEY, at INTEGER NOT NULL)")
        }
        if (oldVersion < 4) {
            // 기록마다 알림 하나였던 것을 여러 개로
            db.execSQL("ALTER TABLE remind RENAME TO remind3")
            db.execSQL(
                "CREATE TABLE remind(id INTEGER PRIMARY KEY AUTOINCREMENT, rec INTEGER NOT NULL, date TEXT NOT NULL, " +
                    "time TEXT, before INTEGER NOT NULL, snooze INTEGER, fired INTEGER NOT NULL DEFAULT 0, custom TEXT)",
            )
            db.execSQL(
                "INSERT INTO remind(rec, date, time, before, snooze, fired) " +
                    "SELECT rec, date, time, before, snooze, fired FROM remind3",
            )
            db.execSQL("DROP TABLE remind3")
            db.execSQL("CREATE INDEX remind_rec ON remind(rec)")
            // 기록과 달력 일정의 연결. 일정 내용은 달력에만 있다
            db.execSQL("CREATE TABLE link(rec INTEGER NOT NULL, event INTEGER NOT NULL, PRIMARY KEY(rec, event))")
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

    fun delete(id: Long): Unit = transaction {
        val args = arrayOf(id.toString())
        writableDatabase.delete("rec", "id=?", args)
        writableDatabase.delete("found", "rec=?", args)
        writableDatabase.delete("remind", "rec=?", args)
        writableDatabase.delete("link", "rec=?", args)
    }

    /** 고치기 = 새로 넣고 옛것 지우기. 처음 저장한 시각은 유지한다. */
    fun edit(id: Long, title: String, body: String): Long? = transaction {
        get(id)?.let { old ->
            writableDatabase.delete("rec", "id=?", arrayOf(id.toString())) // ext가 겹치지 않게 먼저 지운다
            insert(old.ts, old.kind, title, old.source, body, old.ext, old.seq).also { new ->
                // 알림, 찾은 약속, 달력 연결은 새 id로 옮긴다
                for (table in listOf("found", "remind", "link")) {
                    writableDatabase.execSQL("UPDATE $table SET rec=? WHERE rec=?", arrayOf<Any>(new, id))
                }
            }
        }
    }

    fun get(id: Long): Rec? =
        readableDatabase.rawQuery("SELECT $COLS FROM rec r WHERE id=?", arrayOf(id.toString()))
            .use { if (it.moveToFirst()) it.rec() else null }

    /** [quiet]면 약속이 없는 받은 메시지(찾기용)는 뺀다. */
    fun recent(limit: Int = 100, chat: Boolean? = null, quiet: Boolean = false): List<Rec> {
        val shown = if (!quiet) "" else
            " AND (r.kind != '${Kind.MSG}' OR r.id IN (SELECT rec FROM found WHERE state != '${Found.DISMISSED}'))"
        return list("SELECT $COLS FROM rec r WHERE ${kindFilter(chat)}$shown ORDER BY ts DESC, id DESC LIMIT $limit")
    }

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
    fun search(keywords: List<String>, from: Long? = null, until: Long? = null, limit: Int = 50, chat: Boolean? = null, voice: Boolean = false, msg: Boolean? = null): List<Hit> {
        var where = "${period(from, until)} AND ${kindFilter(chat)}"
        if (msg != null) where += " AND r.kind ${if (msg) "=" else "!="} '${Kind.MSG}'"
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

    fun deleteChats(): Int = deleteKind(Kind.CHAT)

    fun deleteKind(kind: String): Int = transaction {
        val count = writableDatabase.delete("rec", "kind=?", arrayOf(kind))
        for (table in listOf("found", "remind", "link")) writableDatabase.execSQL("DELETE FROM $table WHERE rec NOT IN (SELECT id FROM rec)")
        count
    }

    // --- 찾은 약속 ---

    fun addFound(rec: Long, date: LocalDate, time: LocalTime?, sentence: String): Long = writableDatabase.insertOrThrow(
        "found",
        null,
        ContentValues().apply {
            put("rec", rec)
            put("date", date.toString())
            put("time", time?.toString())
            put("state", Found.NEW)
            put("sentence", sentence)
        },
    )

    private fun foundList(where: String, vararg args: String): List<Found> = readableDatabase.rawQuery(
        "SELECT f.id, f.rec, f.date, f.time, f.state, f.sentence, r.title, r.source, r.ts " +
            "FROM found f JOIN rec r ON r.id = f.rec WHERE $where ORDER BY f.date, f.time, f.id",
        args,
    ).use { c ->
        buildList {
            while (c.moveToNext()) add(
                Found(
                    c.getLong(0), c.getLong(1), LocalDate.parse(c.getString(2)), c.getString(3)?.let(LocalTime::parse),
                    c.getString(4), c.getString(5), c.getString(6), c.getString(7), c.getLong(8),
                ),
            )
        }
    }

    fun found(id: Long): Found? = foundList("f.id = $id").firstOrNull()

    /** 아직 고르지 않았고 지나지 않은 것. 지난 것은 저절로 빠진다. */
    fun pending(now: LocalDateTime = LocalDateTime.now()): List<Found> =
        foundList("f.state = ? AND f.date >= ?", Found.NEW, now.toLocalDate().toString())
            .filterNot { it.time != null && it.date.atTime(it.time) < now }

    /** 같은 상대의 같은 날짜·시각이 이미 있는지. */
    fun hasFound(title: String, date: LocalDate, time: LocalTime?, except: Collection<Long> = emptyList()): Boolean =
        foundList("r.title = ? AND f.date = ?", title, date.toString()).any { it.time == time && it.id !in except }

    fun setFound(id: Long, state: String) =
        writableDatabase.execSQL("UPDATE found SET state=? WHERE id=?", arrayOf<Any>(state, id))

    fun deleteFound(id: Long) {
        writableDatabase.delete("found", "id=?", arrayOf(id.toString()))
    }

    /** 그 기록에서 나온 약속. */
    fun founds(rec: Long): List<Found> = foundList("f.rec = $rec")

    fun moveFound(id: Long, date: LocalDate, time: LocalTime?) =
        writableDatabase.execSQL("UPDATE found SET date=?, time=? WHERE id=?", arrayOf<Any?>(date.toString(), time?.toString(), id))

    // --- 달력 연결 ---

    fun link(rec: Long, event: Long) =
        writableDatabase.execSQL("INSERT OR IGNORE INTO link(rec, event) VALUES(?, ?)", arrayOf<Any>(rec, event))

    fun unlink(rec: Long, event: Long) {
        writableDatabase.delete("link", "rec=? AND event=?", arrayOf(rec.toString(), event.toString()))
    }

    fun links(rec: Long): List<Long> = readableDatabase.rawQuery("SELECT event FROM link WHERE rec = $rec ORDER BY event", null)
        .use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }

    fun seen(hash: String): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM seen WHERE hash=?", arrayOf(hash)).use { it.moveToFirst() }

    fun markSeen(hash: String, now: Long = System.currentTimeMillis()) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO seen(hash, at) VALUES(?, ?)", arrayOf<Any>(hash, now))
        writableDatabase.execSQL("DELETE FROM seen WHERE at < ?", arrayOf<Any>(now - SEEN_KEEP))
    }

    // --- 알림 ---

    /** [Remind.id]가 0이면 새로 넣고, 아니면 그 알림을 바꾼다. 저장한 것(id 포함)을 돌려준다. */
    fun setRemind(r: Remind): Remind {
        val id = writableDatabase.insertWithOnConflict(
            "remind",
            null,
            ContentValues().apply {
                if (r.id != 0L) put("id", r.id)
                put("rec", r.rec)
                put("date", r.date.toString())
                put("time", r.time?.toString())
                put("before", r.before)
                put("snooze", r.snooze)
                put("fired", if (r.fired) 1 else 0)
                put("custom", r.custom?.toString())
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
        return r.copy(id = id)
    }

    fun reminds(rec: Long? = null): List<Remind> = remindList(rec?.let { "rec = $it" })

    /** 알림 하나. */
    fun alert(id: Long): Remind? = remindList("id = $id").firstOrNull()

    private fun remindList(where: String?): List<Remind> = readableDatabase.rawQuery(
        "SELECT rec, date, time, before, snooze, fired, custom, id FROM remind" + (where?.let { " WHERE $it" } ?: "") + " ORDER BY id",
        null,
    ).use { c ->
        buildList {
            while (c.moveToNext()) add(
                Remind(
                    c.getLong(0), LocalDate.parse(c.getString(1)), c.getString(2)?.let(LocalTime::parse), c.getInt(3),
                    if (c.isNull(4)) null else c.getLong(4), c.getInt(5) == 1,
                    c.getString(6)?.let(LocalDateTime::parse), c.getLong(7),
                ),
            )
        }
    }

    fun deleteAlert(id: Long) {
        writableDatabase.delete("remind", "id=?", arrayOf(id.toString()))
    }

    fun deleteRemind(rec: Long) {
        writableDatabase.delete("remind", "rec=?", arrayOf(rec.toString()))
    }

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
        const val SEEN_KEEP = 30 * 86_400_000L
        const val CREATE_IDX = "CREATE VIRTUAL TABLE idx USING fts4(content=\"\", t)"
        const val COLS = "r.id, r.ts, r.kind, r.title, r.source, " +
            "CASE WHEN length(r.body) > $CHUNK THEN NULL ELSE r.body END, r.codec, r.ext, r.seq"
        const val COL_COUNT = 9
    }
}
