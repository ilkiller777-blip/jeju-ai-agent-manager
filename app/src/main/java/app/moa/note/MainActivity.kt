package app.moa.note

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.moa.note.data.CalendarRepo
import app.moa.note.data.Result
import app.moa.note.ui.DetailScreen
import app.moa.note.ui.DraftScreen
import app.moa.note.ui.HomeScreen
import app.moa.note.ui.MoaTheme
import app.moa.note.ui.StorageScreen
import app.moa.note.ui.formatDate
import app.moa.note.ui.toDate
import java.time.LocalDate
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels()
    private val draft: DraftViewModel by viewModels()

    private var tts: TextToSpeech? = null
    private var speaking by mutableStateOf(false)
    private var calendarAllowed by mutableStateOf(true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 앱이 꺼졌다 다시 켜진 경우, 작성 중이던 글이 있으면 그 화면으로
        if (savedInstanceState?.getBoolean("drafting") == true && draft.started) model.screen = Screen.Draft
        setContent {
            MoaTheme {
                val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                    result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { model.search(it) }
                }
                val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
                    calendarAllowed = CalendarRepo.canRead(this)
                    if (!calendarAllowed) toast("달력 권한이 없어 달력은 빼고 찾아요")
                    model.search()
                }
                val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
                    uri?.let(model::export)
                }
                LaunchedEffect(model.message) {
                    model.message?.let { toast(it); model.message = null }
                }
                BackHandler(enabled = model.screen != Screen.Home && model.screen != Screen.Draft) { goHome() }

                when (val screen = model.screen) {
                    Screen.Home -> HomeScreen(
                        query = model.query,
                        state = model.home,
                        speaking = speaking,
                        showCalendarButton = !calendarAllowed,
                        onQuery = { model.search(it, wait = 300) },
                        onMic = {
                            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
                                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                                .putExtra(RecognizerIntent.EXTRA_PROMPT, "무엇을 찾을까요?")
                            try {
                                voice.launch(intent)
                            } catch (e: ActivityNotFoundException) {
                                toast("이 휴대폰에서는 음성 입력을 쓸 수 없어요. 글자로 입력해 주세요.")
                            }
                        },
                        onSpeak = { if (speaking) stopSpeaking() else speak(model.home.results) },
                        onAllowCalendar = { permission.launch(CalendarRepo.PERMISSIONS) },
                        onOpen = { r ->
                            stopSpeaking()
                            if (r.recId != null) model.open(r.recId) else toast("${formatDate(r.ts.toDate())} · ${r.title}")
                        },
                        onMemo = {
                            draft.startNew("", "메모")
                            model.screen = Screen.Draft
                        },
                        onStorage = { model.openStorage() },
                    )

                    is Screen.Detail -> DetailScreen(
                        state = model.detail,
                        onBack = ::goHome,
                        onDelete = { model.delete(screen.id) },
                        onEdit = { rec ->
                            draft.startEdit(rec.id, rec.title, rec.body)
                            model.screen = Screen.Draft
                        },
                        onOpen = model::open,
                    )

                    Screen.Draft -> {
                        LaunchedEffect(draft.savedId) {
                            val id = draft.savedId ?: return@LaunchedEffect
                            toast("저장했어요")
                            if (draft.editId != null) model.open(id) else goHome()
                        }
                        DraftScreen(draft, onClose = {
                            val id = draft.editId
                            if (id != null) model.open(id) else goHome()
                        })
                    }

                    Screen.Storage -> StorageScreen(
                        state = model.storage,
                        onBack = ::goHome,
                        onBench = model::startBench,
                        onCancel = model::cancelBench,
                        onExport = {
                            try {
                                export.launch("모아-기록-${LocalDate.now()}.md")
                            } catch (e: ActivityNotFoundException) {
                                toast("파일을 저장할 앱이 없어요")
                            }
                        },
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        calendarAllowed = CalendarRepo.canRead(this)
        model.search() // 공유로 저장한 것, 달력 변경을 반영
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("drafting", model.screen == Screen.Draft)
    }

    override fun onStop() {
        stopSpeaking()
        super.onStop()
    }

    override fun onDestroy() {
        tts?.shutdown()
        tts = null
        super.onDestroy()
    }

    private fun goHome() {
        model.screen = Screen.Home
        model.search()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun speak(results: List<Result>) {
        val lines = results.take(5).map { "${formatDate(it.ts.toDate())}, ${it.source}. ${it.title}. ${it.snippet}" }
        if (lines.isEmpty()) return
        fun say() {
            val engine = tts ?: return
            val ready = engine.setLanguage(Locale.KOREAN)
            if (ready == TextToSpeech.LANG_MISSING_DATA || ready == TextToSpeech.LANG_NOT_SUPPORTED) {
                toast("한국어 읽기 음성이 없어요. 휴대폰 설정의 글자 읽어주기를 확인해 주세요.")
                return
            }
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) {
                    if (utteranceId == "last") runOnUiThread { speaking = false }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    runOnUiThread { speaking = false }
                }
            })
            speaking = true
            lines.forEachIndexed { i, line ->
                engine.speak(line, TextToSpeech.QUEUE_ADD, null, if (i == lines.lastIndex) "last" else "$i")
            }
        }
        if (tts != null) say()
        else tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) runOnUiThread { say() }
            else {
                tts = null
                runOnUiThread { toast("읽어주기를 쓸 수 없어요") }
            }
        }
    }

    private fun stopSpeaking() {
        tts?.stop()
        speaking = false
    }
}
