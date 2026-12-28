package app.moa.note.notify

import android.app.Notification
import android.app.Person
import android.os.Bundle
import android.os.Parcelable

/** 알림에서 읽은 받은 메시지 하나. [room]은 상대 또는 방 이름, [time]은 받은 시각. */
data class Msg(val room: String, val sender: String, val text: String, val time: Long)

/** 알림 → 받은 메시지. 확실히 메시지인 것만 읽는다. 여기서 걸러진 글은 어디에도 남지 않는다. */
object Messages {
    const val KAKAO = "com.kakao.talk"
    const val SAMSUNG = "com.samsung.android.messaging"
    const val GOOGLE = "com.google.android.apps.messaging"

    /** 읽는 앱은 이 셋뿐이다. */
    val APPS = linkedMapOf(KAKAO to "카카오톡", SAMSUNG to "삼성 메시지", GOOGLE to "Google 메시지")

    fun source(pkg: String) = if (pkg == KAKAO) "카카오톡" else "문자"

    private val notMessage = setOf(
        Notification.CATEGORY_CALL, "missed_call", Notification.CATEGORY_ALARM, Notification.CATEGORY_PROGRESS,
        Notification.CATEGORY_SERVICE, Notification.CATEGORY_SYSTEM, Notification.CATEGORY_ERROR,
        Notification.CATEGORY_TRANSPORT, Notification.CATEGORY_PROMO, Notification.CATEGORY_REMINDER,
        Notification.CATEGORY_STATUS, Notification.CATEGORY_RECOMMENDATION, Notification.CATEGORY_NAVIGATION,
    )

    /** 글 전체가 이런 말이면 메시지 내용이 아니다(내용 숨김, 개수 안내, 통화). */
    private val placeholder = Regex(
        """(새(로운)?\s*)?(메시지|메세지|알림|문자)(\s*\d+\s*(개|건))?(가\s*(도착|왔)\S*)?[.!]?""" +
            """|\d+\s*(개|건)의\s*(새(로운)?\s*)?(메시지|메세지|알림|문자).*""" +
            """|(읽지\s*않은|안\s*읽은)\s*(메시지|메세지).*|(\S+\s)?(메시지\s)?내용\s*(이\s*)?숨(김|겨)\S*""" +
            """|부재중\s*(전화|통화).*|(보이스톡|페이스톡)\s*해요[.!]?|(사진|동영상|이모티콘|파일)(을 보냈(습니다|어요))?[.!]?""",
    )
    private val ad = Regex("""[(\[（]\s*광\s*고\s*[)\]）]|무료\s*수신\s*거부|수신\s*거부\s*:?\s*080""")
    private val code = Regex(
        """인증\s*(번호|코드)|확인\s*코드|일회용\s*(비밀)?번호|(?<![A-Za-z])OTP(?![A-Za-z])|verification code""",
        RegexOption.IGNORE_CASE,
    )

    /** 저장하면 안 되는 글(광고, 인증번호)이나 내용이 없는 안내. */
    fun skip(text: String): Boolean =
        text.isBlank() || placeholder.matches(text.trim()) || ad.containsMatchIn(text) || code.containsMatchIn(text)

    fun read(pkg: String, n: Notification, postTime: Long): List<Msg> {
        if (pkg !in APPS) return emptyList()
        val flags = Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE
        if (n.flags and flags != 0 || n.category in notMessage) return emptyList()
        val extras = n.extras ?: return emptyList()
        fun string(key: String) = extras.getCharSequence(key)?.toString()?.trim()?.ifEmpty { null }
        val title = string(Notification.EXTRA_TITLE)
        // 카카오톡 단체방은 방 이름을 subText에 둔다
        val room = string(Notification.EXTRA_CONVERSATION_TITLE)
            ?: if (pkg == KAKAO) string(Notification.EXTRA_SUB_TEXT) else null

        @Suppress("DEPRECATION")
        val bundles: Array<Parcelable>? = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        val messages = bundles?.filterIsInstance<Bundle>().orEmpty()
        val found = if (messages.isNotEmpty()) {
            @Suppress("DEPRECATION")
            val me = extras.getParcelable<Person>(Notification.EXTRA_MESSAGING_PERSON)
            messages.mapNotNull { m ->
                @Suppress("DEPRECATION")
                val person = m.getParcelable<Person>("sender_person")
                // 보낸 사람이 없는 것은 내가 보낸 것
                val sender = (person?.name ?: m.getCharSequence("sender"))?.toString()?.trim()
                if (sender.isNullOrEmpty() || (person?.key != null && person.key == me?.key)) return@mapNotNull null
                val text = m.getCharSequence("text")?.toString()?.trim() ?: return@mapNotNull null
                val time = m.getLong("time").takeIf { it > 0 } ?: postTime
                Msg(room ?: sender, sender, text, time)
            }
        } else {
            val text = string(Notification.EXTRA_BIG_TEXT) ?: string(Notification.EXTRA_TEXT)
            val sender = title ?: room
            // "카카오톡" 같은 앱 이름뿐인 제목은 누가 보냈는지 가린 알림이다
            if (text == null || sender == null || sender in setOf("카카오톡", "메시지", "Messages")) emptyList()
            else listOf(Msg(room ?: sender, sender, text, n.`when`.takeIf { it > 0 } ?: postTime))
        }
        return found.filterNot { skip(it.text) }.sortedBy { it.time }
    }
}
