package app.moa.note.data

import android.util.JsonReader
import android.util.JsonToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.ZipInputStream

/**
 * ChatGPT "데이터 내보내기" 파일을 읽는다. 공개된 규격이 없으므로 모르는 항목은 넘기고,
 * 대화 하나가 이상해도 나머지는 계속 읽는다. 한 번에 대화 하나만 메모리에 둔다.
 * 질문 하나와 다음 질문 전까지의 답이 기록 하나가 된다.
 */
object GptImport {
    data class Report(
        val conversations: Int = 0,
        val added: Int = 0,
        val changed: Int = 0,
        val same: Int = 0,
        val broken: Int = 0,
        /** 대화 파일을 하나라도 찾았는지 */
        val found: Boolean = false,
        /** 파일이 끊기거나 깨져 끝까지 읽지 못했는지 */
        val cut: Boolean = false,
    )

    class Turn(val ext: String, val seq: Int, val ts: Long, val title: String, val body: String)

    private val entryName = Regex("conversations(-\\d+)?\\.json")

    // 답변 속 출처 표시용 내부 기호
    private val citation = Regex("\uE200cite[^\uE201]*\uE201")

    private const val BATCH_TURNS = 200
    private const val BATCH_CHARS = 2_000_000

    /** [input]은 내보내기 zip 또는 conversations.json. 디스크에 풀지 않는다. 취소하면 저장된 묶음은 남는다. */
    suspend fun run(input: InputStream, store: Store, progress: (Report) -> Unit): Report {
        val job = currentCoroutineContext()
        var report = Report()
        val pending = ArrayList<Turn>()
        var pendingChars = 0

        fun flush() {
            if (pending.isEmpty()) return
            var added = 0
            var changed = 0
            var same = 0
            store.transaction {
                for (t in pending) {
                    val old = store.byExt(t.ext)
                    if (old != null && old.body == t.body) {
                        if (old.seq != t.seq) store.setSeq(old.id, t.seq)
                        same++
                        continue
                    }
                    if (old == null) added++ else {
                        store.delete(old.id)
                        changed++
                    }
                    store.insert(t.ts, Kind.CHAT, t.title, "GPT", t.body, t.ext, t.seq)
                }
            }
            pending.clear()
            pendingChars = 0
            report = report.copy(added = report.added + added, changed = report.changed + changed, same = report.same + same)
            progress(report)
        }

        fun readFile(stream: InputStream) {
            report = report.copy(found = true)
            val reader = JsonReader(InputStreamReader(stream, Charsets.UTF_8)) // 닫지 않는다(zip이 이어진다)
            reader.isLenient = true
            try {
                reader.beginArray()
                while (reader.hasNext()) {
                    job.ensureActive()
                    val raw = read(reader)
                    val turns = runCatching { turns(raw) }.getOrNull()
                    if (turns == null) {
                        report = report.copy(broken = report.broken + 1)
                    } else {
                        report = report.copy(conversations = report.conversations + 1)
                        pending.addAll(turns)
                        pendingChars += turns.sumOf { it.body.length }
                    }
                    if (pending.size >= BATCH_TURNS || pendingChars >= BATCH_CHARS) flush()
                    progress(report)
                }
                reader.endArray()
            } catch (e: CancellationException) { // IllegalStateException의 하위라 먼저 넘긴다
                throw e
            } catch (e: IOException) { // 끊기거나 깨진 파일: 여기까지만
                report = report.copy(broken = report.broken + 1, cut = true)
            } catch (e: IllegalStateException) { // 목록이 아닌 파일
                report = report.copy(broken = report.broken + 1)
            }
        }

        val buffered = BufferedInputStream(input)
        buffered.mark(2)
        val zip = buffered.read() == 'P'.code && buffered.read() == 'K'.code
        buffered.reset()
        if (zip) {
            val entries = ZipInputStream(buffered)
            try {
                while (true) {
                    job.ensureActive()
                    val entry = entries.nextEntry ?: break
                    if (!entry.isDirectory && entryName.matches(entry.name.substringAfterLast('/'))) readFile(entries)
                }
            } catch (e: IOException) {
                report = report.copy(broken = report.broken + 1, cut = true)
            } catch (e: IllegalArgumentException) { // 읽을 수 없는 파일 이름
                report = report.copy(broken = report.broken + 1)
            }
        } else {
            // 첫 글자가 '['가 아니면 대화 파일이 아니다
            buffered.mark(64)
            var c = buffered.read()
            while (c != -1 && (c <= ' '.code || c >= 0x80)) c = buffered.read() // 공백, BOM
            buffered.reset()
            if (c == '['.code) readFile(buffered)
        }
        flush()
        return report
    }

    private fun read(reader: JsonReader): Any? = when (reader.peek()) {
        JsonToken.BEGIN_OBJECT -> HashMap<String, Any?>().also { map ->
            reader.beginObject()
            while (reader.hasNext()) map[reader.nextName()] = read(reader)
            reader.endObject()
        }
        JsonToken.BEGIN_ARRAY -> ArrayList<Any?>().also { list ->
            reader.beginArray()
            while (reader.hasNext()) list.add(read(reader))
            reader.endArray()
        }
        JsonToken.STRING -> reader.nextString()
        JsonToken.NUMBER -> reader.nextString().toDoubleOrNull()
        JsonToken.BOOLEAN -> reader.nextBoolean()
        else -> {
            reader.skipValue()
            null
        }
    }

    private fun Any?.map(): Map<*, *>? = this as? Map<*, *>
    private fun Any?.text(): String? = (this as? String)?.takeIf { it.isNotEmpty() }
    private fun Any?.millis(): Long? = (this as? Double)?.takeIf { it > 0 }?.let { (it * 1000).toLong() }

    /** 대화 하나를 질문 단위로. 읽을 수 없는 모양이면 null. */
    fun turns(raw: Any?): List<Turn>? {
        val conversation = raw.map() ?: return null
        val mapping = conversation["mapping"].map() ?: return null
        val started = conversation["create_time"].millis()
        val conversationId = conversation["conversation_id"].text() ?: conversation["id"].text()
            ?: "t${started ?: mapping.keys.hashCode()}"

        // 지금 보이는 갈래: current_node에서 뿌리까지
        val seen = HashSet<Any?>()
        val path = ArrayList<Pair<Any?, Map<*, *>>>()
        var id: Any? = (conversation["current_node"] as? String)?.takeIf { it in mapping } ?: latestLeaf(mapping)
        while (id != null && seen.add(id)) {
            val node = mapping[id].map() ?: break
            path.add(id to node)
            id = node["parent"]
        }
        path.reverse()

        val title = conversation["title"].text()?.trim()?.take(200)
        val turns = ArrayList<Turn>()
        var question: String? = null
        var questionId = ""
        var asked = 0L
        val answers = ArrayList<String>()
        fun close() {
            val q = question ?: return
            val body = if (answers.isEmpty()) "나: $q" else "나: $q\n\nGPT: ${answers.joinToString("\n\n")}"
            turns.add(Turn("gpt:$conversationId:$questionId", turns.size, asked, title?.ifEmpty { null } ?: q.take(40), body))
            question = null
            answers.clear()
        }
        for ((nodeId, node) in path) {
            val message = node["message"].map() ?: continue
            val role = message["author"].map()?.get("role")
            if (role != "user" && role != "assistant") continue
            val text = visibleText(message) ?: continue
            if (role == "user") {
                close()
                question = text
                questionId = message["id"].text() ?: nodeId.toString()
                asked = message["create_time"].millis() ?: started ?: System.currentTimeMillis()
            } else if (question != null) {
                answers.add(text)
            }
        }
        close()
        return turns
    }

    private fun latestLeaf(mapping: Map<*, *>): Any? {
        val parents = mapping.values.mapNotNullTo(HashSet<Any?>()) { it.map()?.get("parent") }
        fun time(id: Any?) = mapping[id].map()?.get("message").map()?.get("create_time").millis() ?: 0
        val leaves = mapping.keys.filter { it !in parents }.ifEmpty { mapping.keys.toList() }
        return leaves.maxByOrNull { time(it) }
    }

    /** 화면에 보였던 글만. 도구 호출, 생각 과정, 코드 실행, 숨긴 메시지는 null. */
    private fun visibleText(message: Map<*, *>): String? {
        if (message["metadata"].map()?.get("is_visually_hidden_from_conversation") == true) return null
        val recipient = message["recipient"]
        if (recipient != null && recipient != "all") return null
        val content = message["content"].map() ?: return null
        val type = content["content_type"]
        if (type != null && type != "text" && type != "multimodal_text") return null
        val parts = content["parts"] as? List<*> ?: return null
        val spoken = parts.any { it.map()?.get("content_type") == "audio_transcription" }
        return parts.mapNotNull { part ->
            if (part is String) return@mapNotNull part
            val map = part.map() ?: return@mapNotNull null
            val kind = map["content_type"] as? String ?: ""
            map["text"].text() ?: when {
                "image" in kind -> "(사진)"
                spoken && "audio" in kind -> null // 받아 적은 글이 따로 있다
                else -> "(파일)"
            }
        }.joinToString("\n").replace(citation, "").trim().ifEmpty { null }
    }
}
