package app.moa.note.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import app.moa.note.core.Talk

/** 공유로 받은 글 파일 읽기. 메인 스레드에서 부르지 않는다. */
object SharedText {
    const val LIMIT = 2 * 1024 * 1024

    class Read(val text: String?, val name: String?, val error: String?)

    /** 다른 앱이 준 content:// 만 읽는다. 우리 앱의 것을 가리키게 해 속이는 것은 거절한다. */
    fun allowed(context: Context, uri: Uri): Boolean {
        if (uri.scheme != "content") return false
        val authority = uri.authority?.substringAfterLast('@') ?: return false
        val own = context.packageName
        if (authority == own || authority.startsWith("$own.")) return false
        return context.packageManager.resolveContentProvider(authority, 0)?.packageName != own
    }

    fun read(context: Context, uri: Uri): Read {
        fun fail(message: String) = Read(null, null, message)
        if (!allowed(context, uri)) return fail("이 파일은 받을 수 없어요.")
        return try {
            val name = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull()
            val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readNBytesCompat(LIMIT + 1) }
            if (bytes.size > LIMIT) return fail("파일이 너무 커요. 2MB까지만 받을 수 있어요.")
            val text = Talk.decode(bytes)
            if (text.isBlank() || '\u0000' in text) fail("글자 파일이 아니거나 비어 있어요.") else Read(text, name, null)
        } catch (e: Exception) {
            fail("파일을 읽지 못했어요. 다시 공유해 주세요.")
        }
    }

    /** InputStream.readNBytes는 Android 13부터라 직접 읽는다. */
    private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (out.size() < max) {
            val n = read(buffer, 0, minOf(buffer.size, max - out.size()))
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }
}
