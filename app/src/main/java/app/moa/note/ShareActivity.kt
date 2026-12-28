package app.moa.note

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import app.moa.note.ui.DraftScreen
import app.moa.note.ui.MoaTheme
import app.moa.note.ui.TalkScreen
import app.moa.note.widget.MoaWidget

/** 다른 앱의 "공유"로 들어오는 확인 화면. 짧은 글은 바로 저장 확인, 긴 글과 글 파일은 "대화 저장". */
class ShareActivity : ComponentActivity() {
    private val draft: DraftViewModel by viewModels()
    private val talk: TalkViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 화면을 다시 만들 때(회전 등)는 작성 중인 내용을 그대로 둔다
        if (!load(intent, fresh = false)) return
        show()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (load(intent, fresh = true)) show()
    }

    override fun onStop() {
        MoaWidget.refresh(this)
        super.onStop()
    }

    private fun show() {
        val long = isTalk(intent)
        setContent {
            MoaTheme {
                val holder = rememberSaveableStateHolder()
                val picking = talk.picking
                val drafting = !long || talk.plain || picking != null
                LaunchedEffect(draft.savedId) {
                    if (draft.savedId == null || !drafting) return@LaunchedEffect
                    Toast.makeText(
                        applicationContext,
                        draft.notice ?: if (picking != null) "달력에 넣었어요" else "저장했어요",
                        if (draft.notice == null) Toast.LENGTH_SHORT else Toast.LENGTH_LONG,
                    ).show()
                    if (picking == null) finishAndRemoveTask()
                    else {
                        talk.candidates.getOrNull(picking)?.let { talk.markAdded(it, draft.eventId) }
                        talk.pick(null)
                    }
                }
                if (drafting) {
                    DraftScreen(draft, onClose = { if (picking != null) talk.pick(null) else finishAndRemoveTask() })
                } else {
                    holder.SaveableStateProvider("talk") {
                        TalkScreen(
                            talk,
                            onClose = { finishAndRemoveTask() },
                            onAdd = { index ->
                                talk.candidates.getOrNull(index)?.let {
                                    draft.startEvent(it, talk.source, talk.time)
                                    talk.pick(index)
                                }
                            },
                            onPlain = {
                                draft.startNew(talk.text.orEmpty(), from())
                                talk.usePlain()
                            },
                        )
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION") // 새 방식은 Android 13부터
    private fun stream(intent: Intent): Uri? = intent.getParcelableExtra(Intent.EXTRA_STREAM)

    private fun sharedText(intent: Intent) = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()

    private fun isTalk(intent: Intent) = stream(intent) != null || (sharedText(intent)?.length ?: 0) > LONG

    private fun load(intent: Intent, fresh: Boolean): Boolean {
        val text = sharedText(intent)
        val uri = stream(intent)
        if (intent.action != Intent.ACTION_SEND || (uri == null && text.isNullOrBlank())) {
            Toast.makeText(this, "글자만 저장할 수 있어요", Toast.LENGTH_LONG).show()
            finishAndRemoveTask()
            return false
        }
        if (isTalk(intent)) talk.load(text, uri, fresh)
        else if (fresh || !draft.started) {
            talk.pick(null)
            draft.startNew(text.orEmpty(), from())
        }
        return true
    }

    private fun from() = when (referrer?.host) {
        "com.kakao.talk" -> "카카오톡"
        "com.openai.chatgpt" -> "GPT"
        "com.samsung.android.messaging", "com.google.android.apps.messaging" -> "문자"
        else -> "공유"
    }

    private companion object {
        /** 이보다 긴 글은 대화로 보고 "대화 저장" 화면을 연다. */
        const val LONG = 300
    }
}
