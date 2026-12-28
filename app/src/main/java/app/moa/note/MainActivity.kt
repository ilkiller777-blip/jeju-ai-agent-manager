package app.moa.note

import android.appwidget.AppWidgetManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.moa.note.data.CalendarRepo
import app.moa.note.data.Result
import app.moa.note.core.Candidate
import app.moa.note.data.Found
import app.moa.note.notify.Alarms
import app.moa.note.notify.Finder
import app.moa.note.notify.Notices
import app.moa.note.speech.Listen
import app.moa.note.ui.CompareScreen
import app.moa.note.ui.FindScreen
import app.moa.note.ui.FoundCard
import app.moa.note.ui.AppointmentSection
import app.moa.note.ui.VoiceScreen
import app.moa.note.ui.DetailScreen
import app.moa.note.ui.DraftScreen
import app.moa.note.ui.EXPORT_TYPES
import app.moa.note.ui.HandoffScreen
import app.moa.note.ui.ImportScreen
import app.moa.note.ui.summaryText
import app.moa.note.ui.HomeScreen
import app.moa.note.ui.MoaTheme
import app.moa.note.ui.StorageScreen
import app.moa.note.ui.formatDate
import app.moa.note.ui.toDate
import app.moa.note.widget.MoaWidget
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.concurrent.thread
import java.util.Locale

class MainActivity : ComponentActivity() {
    companion object {
        const val ACTION_INBOX = "app.moa.note.INBOX"
        const val ACTION_ADD = "app.moa.note.ADD"
        const val ACTION_OPEN = "app.moa.note.OPEN"
    }

    private val model: MainViewModel by viewModels()
    private val draft: DraftViewModel by viewModels()

    private var tts: TextToSpeech? = null
    private var speaking by mutableStateOf(false)
    private var calendarAllowed by mutableStateOf(true)
    private var request by mutableStateOf<String?>(null)
    private var focusSearch by mutableStateOf(0)
    private var hideTitles by mutableStateOf(false)
    /** 찾기용 말하기 화면 */
    private var listening by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 앱이 꺼졌다 다시 켜진 경우, 작성 중이던 글이 있으면 그 화면으로
        if (savedInstanceState?.getBoolean("drafting") == true && draft.started) model.screen = Screen.Draft
        hideTitles = getSharedPreferences("settings", MODE_PRIVATE).getBoolean(MoaWidget.HIDE_TITLES, false)
        listening = savedInstanceState?.getBoolean("listening") == true
        if (savedInstanceState == null) handle(intent)
        setContent {
            MoaTheme {
                val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                    result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { model.search(it) }
                }
                val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
                    calendarAllowed = CalendarRepo.canRead(this)
                    if (!calendarAllowed) toast("달력 권한이 없어 달력은 빼고 찾아요")
                    MoaWidget.refresh(this)
                    model.search()
                    model.refreshDetail()
                }
                val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
                    uri?.let(model::export)
                }
                val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    uri?.let(model::startImport)
                }
                val openResult = { r: Result ->
                    stopSpeaking()
                    if (r.recId != null) {
                        val words = if (model.screen == Screen.Home && model.query.isNotBlank()) model.home.keywords else emptyList()
                        model.open(r.recId, words)
                    } else toast("${formatDate(r.ts.toDate())} · ${r.title}")
                }
                val inbox by Finder.changes.collectAsState()
                LaunchedEffect(inbox) { if (inbox > 0) model.search() }
                val systemSearch = {
                    try {
                        voice.launch(speechIntent("무엇을 찾을까요?"))
                    } catch (e: ActivityNotFoundException) {
                        toast("이 휴대폰에서는 음성 입력을 쓸 수 없어요. 글자로 입력해 주세요.")
                        focusSearch++
                    }
                }
                LaunchedEffect(model.message) {
                    model.message?.let { toast(it); model.message = null }
                }
                LaunchedEffect(request) {
                    when (request) {
                        MoaWidget.ACTION_CALENDAR -> permission.launch(CalendarRepo.PERMISSIONS)
                        MoaWidget.ACTION_FIND -> focusSearch++
                    }
                    request = null
                }
                BackHandler(enabled = model.screen != Screen.Home && model.screen != Screen.Draft) {
                    val from = model.handoff?.back
                    if (model.screen == Screen.Handoff && from != null) model.screen = from else goHome()
                }

                if (listening) VoiceScreen(
                    prompt = "무엇을 찾을까요?",
                    onText = { listening = false; model.search(it) },
                    onType = { listening = false; focusSearch++ },
                    onCancel = { listening = false },
                    onSystemWindow = { listening = false; systemSearch() },
                ) else when (val screen = model.screen) {
                    Screen.Home -> HomeScreen(
                        query = model.query,
                        state = model.home,
                        speaking = speaking,
                        showCalendarButton = !calendarAllowed,
                        onQuery = { model.search(it, wait = 300) },
                        onMic = {
                            stopSpeaking()
                            if (Listen.useSystemWindow(this)) systemSearch() else listening = true
                        },
                        onFind = { model.screen = Screen.Find },
                        inbox = model.found.takeIf { it.isNotEmpty() }?.let { items ->
                            {
                                FoundCard(
                                    items,
                                    model.foundExpanded,
                                    onExpand = { model.foundExpanded = true },
                                    onAdd = { addFound(it.id) },
                                    onDismiss = { model.dismissFound(it.id) },
                                    onOpen = { model.open(it.rec) },
                                )
                            }
                        },
                        onSpeak = { if (speaking) stopSpeaking() else speak(model.home, model.filter) },
                        filter = model.filter,
                        onFilter = { model.filter = it; stopSpeaking() },
                        onHandoff = { stopSpeaking(); model.openHandoff(it) },
                        onSchedule = { startActivity(Intent(this, SpeakActivity::class.java)) },
                        onPin = ::pinWidget,
                        focusSearch = focusSearch,
                        timeOrder = model.timeOrder,
                        onTimeOrder = { model.timeOrder = it; stopSpeaking() },
                        onAllowCalendar = { permission.launch(CalendarRepo.PERMISSIONS) },
                        onOpen = openResult,
                        onMemo = {
                            draft.startNew("", "메모")
                            model.screen = Screen.Draft
                        },
                        onStorage = { model.openStorage() },
                    )

                    // 다른 기록으로 옮기면 스크롤과 펼침을 처음부터
                    is Screen.Detail -> key(screen.id) {
                        DetailScreen(
                            state = model.detail,
                            onBack = ::goHome,
                            onDelete = { model.delete(screen.id) },
                            onEdit = { rec ->
                                draft.startEdit(rec.id, rec.title, rec.body)
                                model.screen = Screen.Draft
                            },
                            onOpen = openResult,
                            onHandoff = { results -> model.openHandoff(results, checked = 1) },
                            appointment = {
                                model.detail?.takeIf { it.rec.id == screen.id }?.let { d ->
                                    AppointmentSection(
                                        d.appointments,
                                        d.suggested,
                                        onSave = { target, date, time, picks, done ->
                                            model.changeAppointment(screen.id, target, date, time, picks, done)
                                        },
                                        onAllowCalendar = { permission.launch(CalendarRepo.PERMISSIONS) },
                                    )
                                }
                            },
                        )
                    }

                    Screen.Import -> ImportScreen(
                        state = model.importing,
                        onBack = ::goHome,
                        onPick = {
                            try {
                                pick.launch(EXPORT_TYPES)
                            } catch (e: ActivityNotFoundException) {
                                toast("파일을 고를 앱이 없어요")
                            }
                        },
                        onCancel = model::cancelImport,
                    )

                    Screen.Handoff -> model.handoff?.let { state ->
                        HandoffScreen(
                            state = state,
                            toGpt = chatGptIntent("").resolveActivity(packageManager) != null,
                            onChange = { model.handoff = it },
                            onBack = { model.screen = state.back },
                            onSend = ::send,
                        )
                    } ?: LaunchedEffect(Unit) { goHome() }

                    Screen.Draft -> {
                        LaunchedEffect(draft.savedId) {
                            val id = draft.savedId ?: return@LaunchedEffect
                            toast(draft.notice ?: "저장했어요")
                            if (draft.editId != null) model.open(id) else goHome()
                        }
                        DraftScreen(draft, onClose = {
                            val id = draft.editId
                            if (id != null) model.open(id) else goHome()
                        })
                    }

                    Screen.Compare -> CompareScreen(onBack = { model.openStorage() })

                    Screen.Find -> FindScreen(
                        onBack = ::goHome,
                        onDeleteAll = { model.cleanUp(chats = false, auto = true) },
                        cleaning = model.cleaning,
                    )

                    Screen.Storage -> StorageScreen(
                        state = model.storage,
                        onBack = ::goHome,
                        onBench = model::startBench,
                        onCancel = model::cancelBench,
                        cleaning = model.cleaning,
                        onImport = model::openImport,
                        hideTitles = hideTitles,
                        onHideTitles = ::hideTitles,
                        onPin = ::pinWidget,
                        showCalendarButton = !calendarAllowed,
                        onAllowCalendar = { permission.launch(CalendarRepo.PERMISSIONS) },
                        onPurge = { model.cleanUp(chats = false) },
                        onDeleteChats = { model.cleanUp(chats = true) },
                        onFind = { model.screen = Screen.Find },
                        onCompare = { model.screen = Screen.Compare },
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /** 위젯에서 누른 버튼. 쓰던 글이 있으면 지우지 않고 그 화면에 둔다. */
    private fun handle(intent: Intent) {
        val action = intent.action?.takeIf { it.startsWith("app.moa.note.") } ?: return
        if (model.screen == Screen.Draft && draft.dirty) return
        listening = false
        val id = intent.getLongExtra(Notices.EXTRA_ID, -1)
        if (action == ACTION_ADD) {
            addFound(id)
        } else if (action == ACTION_OPEN) {
            model.open(id)
        } else if (action == ACTION_INBOX) {
            model.foundExpanded = true
            model.screen = Screen.Home
            model.search("")
        } else if (action == MoaWidget.ACTION_MEMO) {
            draft.startNew("", "메모")
            model.screen = Screen.Draft
        } else {
            goHome()
            request = action
        }
    }

    /** 찾은 약속의 확인 화면을 연다. 달력에는 거기서 버튼을 눌러야 들어간다. */
    private fun addFound(id: Long) {
        val f = (application as App).store.found(id)
        if (f == null || f.state != Found.NEW) {
            toast("이미 처리했거나 지운 약속이에요")
            goHome()
            return
        }
        Notices.cancelFound(this, id)
        val spoken = LocalDateTime.ofInstant(Instant.ofEpochMilli(f.ts), ZoneId.systemDefault())
        draft.startEvent(Candidate(f.sentence, f.date, f.time), f.source, spoken, found = f.id, party = f.title)
        model.screen = Screen.Draft
    }

    private fun hideTitles(hide: Boolean) {
        hideTitles = hide
        getSharedPreferences("settings", MODE_PRIVATE).edit().putBoolean(MoaWidget.HIDE_TITLES, hide).apply()
        MoaWidget.refresh(this)
    }

    private fun pinWidget() {
        val manager = AppWidgetManager.getInstance(this)
        val asked = manager.isRequestPinAppWidgetSupported &&
            manager.requestPinAppWidget(ComponentName(this, MoaWidget::class.java), null, null)
        if (!asked) toast("홈 화면의 빈 곳을 길게 누르고 '위젯'에서 '모아'를 골라 주세요.")
    }

    override fun onResume() {
        super.onResume()
        calendarAllowed = CalendarRepo.canRead(this)
        model.search() // 공유로 저장한 것, 달력 변경을 반영
        model.refreshDetail()
        val app = applicationContext
        // 강제 종료 등으로 사라진 알람을 다시 건다
        thread { runCatching { Alarms.restore(app) } }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("drafting", model.screen == Screen.Draft)
        outState.putBoolean("listening", listening)
    }

    override fun onStop() {
        stopSpeaking()
        MoaWidget.refresh(this)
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

    private fun chatGptIntent(text: String) = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .setPackage("com.openai.chatgpt")
        .putExtra(Intent.EXTRA_TEXT, text)

    /** 미리보기 화면의 버튼을 눌렀을 때만 부른다. GPT 앱이 없으면 앱 고르기 창. */
    private fun send(text: String) {
        val direct = chatGptIntent(text)
        val intent = if (direct.resolveActivity(packageManager) != null) direct
        else Intent.createChooser(chatGptIntent(text).setPackage(null), "보낼 앱 고르기")
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(this, ShareActivity::class.java)))
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            toast("보낼 수 있는 앱이 없어요")
        }
    }

    private fun speak(home: HomeState, chosen: Filter) {
        val filter = if (home.chatOnly) Filter.ALL else chosen
        val summary = home.summary?.takeIf { filter == Filter.ALL || filter == Filter.GPT }?.let(::summaryText)
        val lines = listOfNotNull(summary) + home.results.filter(filter::accepts).take(5)
            .map { "${formatDate(it.ts.toDate())}, ${it.source}. ${it.title}. ${it.snippet}" }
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
