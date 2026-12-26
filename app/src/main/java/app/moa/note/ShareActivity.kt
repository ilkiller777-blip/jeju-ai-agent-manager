package app.moa.note

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import app.moa.note.ui.DraftScreen
import app.moa.note.ui.MoaTheme

/** 다른 앱의 "공유"로 들어오는 확인 화면. */
class ShareActivity : ComponentActivity() {
    private val draft: DraftViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 화면을 다시 만들 때(회전 등)는 작성 중인 내용을 그대로 둔다
        if (!draft.started && !load(intent)) return
        setContent {
            MoaTheme {
                LaunchedEffect(draft.savedId) {
                    if (draft.savedId != null) {
                        Toast.makeText(applicationContext, draft.notice ?: "저장했어요", if (draft.notice == null) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show()
                        finishAndRemoveTask()
                    }
                }
                DraftScreen(draft, onClose = { finishAndRemoveTask() })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        load(intent)
    }

    private fun load(intent: Intent): Boolean {
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        if (intent.action != Intent.ACTION_SEND || text.isNullOrBlank()) {
            Toast.makeText(this, "글자만 저장할 수 있어요", Toast.LENGTH_LONG).show()
            finishAndRemoveTask()
            return false
        }
        val from = when (referrer?.host) {
            "com.kakao.talk" -> "카카오톡"
            "com.openai.chatgpt" -> "GPT"
            "com.samsung.android.messaging", "com.google.android.apps.messaging" -> "문자"
            else -> "공유"
        }
        draft.startNew(text, from)
        return true
    }
}
