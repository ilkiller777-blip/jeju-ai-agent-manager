package app.moa.note.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.text.Normalizer
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/** 본문 저장 형식: 0 = UTF-8 그대로, 1 = raw DEFLATE(더 작을 때만). */
object Codec {
    class Encoded(val bytes: ByteArray, val codec: Int, val originalSize: Int)

    fun encode(text: String): Encoded {
        val raw = text.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        val deflater = Deflater(9, true)
        DeflaterOutputStream(out, deflater).use { it.write(raw) }
        deflater.end()
        val packed = out.toByteArray()
        return if (packed.size < raw.size) Encoded(packed, 1, raw.size) else Encoded(raw, 0, raw.size)
    }

    fun decode(bytes: ByteArray, codec: Int): String = when (codec) {
        0 -> String(bytes, Charsets.UTF_8)
        1 -> {
            val inflater = Inflater(true)
            try {
                String(InflaterInputStream(ByteArrayInputStream(bytes), inflater).readBytes(), Charsets.UTF_8)
            } finally {
                inflater.end()
            }
        }
        else -> error("unknown codec $codec")
    }
}

/** 한글 검색용 색인: 낱말마다 겹치는 두 글자 조각. */
object Grams {
    private val word = Regex("""[\p{L}\p{M}\p{N}]+""")
    private val phone = Regex("""(?<!\d)0\d{1,2}[- .]?\d{3,4}[- .]?\d{4}(?!\d)""")
    private val hashtag = Regex("""#[\p{L}\p{M}\p{N}_]+""")

    fun normalize(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFC).lowercase()

    fun words(s: String): List<String> = word.findAll(normalize(s)).map { it.value }.toList()

    fun of(word: String): List<String> {
        val cp = word.codePoints().toArray()
        return if (cp.size < 2) listOf(word) else (0..cp.size - 2).map { String(cp, it, 2) }
    }

    /** 전화번호(숫자만) */
    fun phones(s: String): Set<String> = phone.findAll(s).map { m -> m.value.filter { it.isDigit() } }.toSet()

    fun hashtags(s: String): Set<String> = hashtag.findAll(normalize(s)).map { it.value }.toSet()

    /** 색인에 넣을 문자열. 전화번호는 붙여 쓴 형태도 함께 넣는다. */
    fun index(text: String): String {
        // 긴 대화도 메모리를 적게 쓰도록 낱말 목록을 만들지 않고 이어 붙인다
        val out = StringBuilder()
        fun add(w: String) = of(w).forEach { if (out.isNotEmpty()) out.append(' '); out.append(it) }
        word.findAll(normalize(text)).forEach { add(it.value) }
        phones(text).forEach(::add)
        return out.toString()
    }

    /** FTS MATCH 식. 낱말 하나 = 이어지는 조각들. 한 글자는 앞부분 일치. */
    fun match(word: String): String {
        val cp = word.codePointCount(0, word.length)
        return if (cp == 1) "$word*" else "\"${of(word).joinToString(" ")}\""
    }
}
