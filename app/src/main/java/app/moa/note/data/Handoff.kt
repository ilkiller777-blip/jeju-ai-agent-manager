package app.moa.note.data

/** GPT 앱에 넘길 글. 미리보기와 실제로 보내는 글이 같다. */
object Handoff {
    const val LIMIT = 60_000
    const val INSTRUCTION = "아래 기록을 바탕으로 보고서 형식으로 정리해 줘. 없는 내용은 지어내지 마."
    private const val CUT = "\n\n(너무 길어서 여기서 잘렸어요)"

    class Composed(val text: String, val cut: Boolean)

    fun compose(instruction: String, items: List<String>): Composed {
        val out = StringBuilder(instruction.trim())
        for (item in items) {
            if (out.length > LIMIT) break
            out.append("\n\n---\n").append(item.take(LIMIT + 1))
        }
        if (out.length <= LIMIT) return Composed(out.toString(), false)
        var end = LIMIT - CUT.length
        if (Character.isHighSurrogate(out[end - 1])) end--
        return Composed(out.substring(0, end) + CUT, true)
    }
}
