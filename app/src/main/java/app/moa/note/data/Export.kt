package app.moa.note.data

import java.io.Writer
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object Export {
    private val time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    /** 앱 없이도 읽을 수 있는 Markdown. */
    fun write(store: Store, out: Writer, zone: ZoneId) {
        out.write("# 모아 기록\n")
        store.forEach { r ->
            val kind = when (r.kind) {
                Kind.EVENT -> "일정"
                Kind.SHARE -> "공유"
                Kind.CHAT -> "GPT 대화"
                Kind.VOICE -> "통화·대화"
                Kind.MSG -> "받은 메시지"
                else -> "메모"
            }
            out.write("\n## ${time.format(Instant.ofEpochMilli(r.ts).atZone(zone))} · ${r.title}\n\n")
            out.write("_${kind} · ${r.source}_\n\n${r.body}\n")
        }
    }
}
