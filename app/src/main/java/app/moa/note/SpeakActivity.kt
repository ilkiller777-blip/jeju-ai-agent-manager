package app.moa.note

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.moa.note.speech.Listen
import app.moa.note.ui.DraftScreen
import app.moa.note.ui.MoaTheme
import app.moa.note.ui.VoiceScreen
import app.moa.note.widget.MoaWidget

fun speechIntent(prompt: String): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
    .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
    .putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)

/** "약속 말하기": 바로 듣고, 들은 글로 확인 화면을 연다. 취소하거나 못 들으면 글자로 쓴다. */
class SpeakActivity : ComponentActivity() {
    private val draft: DraftViewModel by viewModels()
    /** 확인 화면을 띄울 때가 됐는지. draft.started는 화면이 지켜보는 값이 아니라 따로 둔다. */
    private var ready by mutableStateOf(false)
    /** 앱 안 말하기 화면을 보이는 중 */
    private var inApp by mutableStateOf(false)

    private val voice = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        confirm(result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull().orEmpty())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        ready = draft.started
        inApp = savedInstanceState?.getBoolean("inApp") == true && !ready
        setContent {
            MoaTheme {
                LaunchedEffect(draft.savedId) {
                    if (draft.savedId != null) {
                        Toast.makeText(applicationContext, draft.notice ?: "저장했어요", Toast.LENGTH_LONG).show()
                        finish()
                    }
                }
                if (ready) DraftScreen(draft, onClose = { finish() })
                else if (inApp) VoiceScreen(
                    prompt = "약속을 말해 주세요",
                    onText = ::confirm,
                    onType = { confirm("") },
                    onCancel = { finish() },
                    onSystemWindow = { inApp = false; systemWindow() },
                )
            }
        }
        // 회전해서 다시 만들 때는 음성 창을 또 띄우지 않는다
        if (savedInstanceState == null) {
            if (Listen.useSystemWindow(this)) systemWindow() else inApp = true
        }
    }

    private fun systemWindow() {
        try {
            voice.launch(speechIntent("약속을 말해 주세요"))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "이 휴대폰에서는 음성 입력을 쓸 수 없어요. 글자로 입력해 주세요.", Toast.LENGTH_LONG).show()
            confirm("")
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("inApp", inApp)
    }

    override fun onStop() {
        MoaWidget.refresh(this)
        super.onStop()
    }

    private fun confirm(heard: String) {
        draft.startNew(heard, "말로")
        inApp = false
        ready = true
    }
}
