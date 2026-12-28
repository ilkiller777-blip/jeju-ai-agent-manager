package app.moa.note

import android.app.Application
import android.database.sqlite.SQLiteFullException
import android.net.Uri
import android.os.StatFs
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.moa.note.core.Query
import app.moa.note.core.QueryParser
import app.moa.note.data.Appointment
import app.moa.note.data.Appointments
import app.moa.note.data.Bench
import app.moa.note.data.CalendarRepo
import app.moa.note.data.ChatSummary
import app.moa.note.data.GptImport
import app.moa.note.data.Handoff
import app.moa.note.data.Kind
import app.moa.note.data.Export
import app.moa.note.data.Rec
import app.moa.note.data.Picks
import app.moa.note.data.Result
import app.moa.note.data.Search
import app.moa.note.data.Target
import app.moa.note.core.DateParser
import app.moa.note.data.Found
import app.moa.note.notify.Alarms
import app.moa.note.notify.Finder
import app.moa.note.notify.Notices
import app.moa.note.ui.formatDate
import app.moa.note.ui.formatTime
import app.moa.note.ui.toDate
import app.moa.note.ui.toTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

sealed interface Screen {
    data object Home : Screen
    data class Detail(val id: Long) : Screen
    data object Draft : Screen
    data object Storage : Screen
    data object Import : Screen
    data object Handoff : Screen
    data object Find : Screen
    data object Compare : Screen
}

data class HomeState(
    val results: List<Result> = emptyList(),
    val keywords: List<String> = emptyList(),
    val searching: Boolean = false,
    val summary: ChatSummary? = null,
    /** 가져온 GPT 대화에서만 찾은 결과 */
    val chatOnly: Boolean = false,
)

/** 검색 결과의 출처 고르기 */
enum class Filter(val label: String) {
    ALL("전체"), NOTES("메모·공유"), MESSAGES("문자·카톡"), VOICE("통화·대화"), GPT("GPT"), CALENDAR("달력");

    fun accepts(r: Result) = when (this) {
        ALL -> true
        NOTES -> r.recId != null && r.kind != Kind.CHAT && r.kind != Kind.VOICE && r.kind != Kind.MSG
        MESSAGES -> r.kind == Kind.MSG
        VOICE -> r.kind == Kind.VOICE
        GPT -> r.kind == Kind.CHAT
        CALENDAR -> r.recId == null
    }
}

data class DetailState(
    val rec: Rec,
    val related: List<Rec>,
    val previous: Rec? = null,
    val next: Rec? = null,
    val nearby: List<Result> = emptyList(),
    /** 검색에서 열었을 때 칠해 보여 줄 낱말 */
    val keywords: List<String> = emptyList(),
    val appointments: Appointments = Appointments(),
    /** 알림을 새로 넣을 때 미리 채울 날짜·시각 */
    val suggested: Pair<LocalDate, LocalTime?>? = null,
)

data class ImportState(val running: Boolean = false, val report: GptImport.Report? = null, val message: String? = null)

/** 넘길 수 있는 항목 하나. [text]가 실제로 보내는 글. */
data class HandoffItem(val label: String, val text: String)

data class HandoffState(
    val items: List<HandoffItem>,
    val checked: Set<Int>,
    val instruction: String = Handoff.INSTRUCTION,
    val back: Screen = Screen.Home,
)

data class StorageState(
    val records: Long = 0,
    val textBytes: Long = 0,
    val dbBytes: Long = 0,
    val freeBytes: Long = 0,
    val totalBytes: Long = 0,
    val progress: Float? = null,
    val report: Bench.Report? = null,
    val chats: Long = 0,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val store get() = getApplication<App>().store

    var screen by mutableStateOf<Screen>(Screen.Home)
    var query by mutableStateOf("")
        private set
    var home by mutableStateOf(HomeState())
        private set
    var detail by mutableStateOf<DetailState?>(null)
        private set
    var storage by mutableStateOf(StorageState())
        private set
    var message by mutableStateOf<String?>(null)
    var filter by mutableStateOf(Filter.ALL)
    /** "시간순"을 직접 고른 값. 안 골랐으면 통화·대화만 보일 때 시간순. */
    var timeOrder by mutableStateOf<Boolean?>(null)
    var importing by mutableStateOf(ImportState())
        private set
    var cleaning by mutableStateOf(false)
        private set
    var handoff by mutableStateOf<HandoffState?>(null)
    /** 아직 고르지 않은 "찾은 약속" */
    var found by mutableStateOf(emptyList<Found>())
        private set
    var foundExpanded by mutableStateOf(false)

    private var importJob: Job? = null
    private var searchJob: Job? = null
    private var benchJob: Job? = null

    fun search(text: String = query, wait: Long = 0) {
        if (text != query) timeOrder = null
        query = text
        if (text.isBlank()) filter = Filter.ALL
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            delay(wait)
            val blank = text.isBlank()
            home = home.copy(searching = true)
            found = withContext(Dispatchers.IO) { store.pending() }
            val state = withContext(Dispatchers.IO) {
                val zone = ZoneId.systemDefault()
                if (blank) {
                    // 가져온 대화가 많아도 메모가 밀려나지 않게 따로 가져와 합친다
                    val recent = store.recent(chat = false, quiet = true) + store.recent(chat = true)
                    HomeState(recent.sortedByDescending { it.ts }.map { Search.result(it) })
                } else {
                    val today = LocalDate.now()
                    val parsed: Query = QueryParser.parse(text, today)
                    val (from, until) = Search.calendarRange(parsed, today, zone)
                    val events = CalendarRepo.events(getApplication(), from, until)
                    // 물음말만 있으면(키워드도 기간도 없음) 결과를 내지 않는다
                    val results = if (parsed.keywords.isEmpty() && parsed.period == null && !parsed.chat && !parsed.voice) emptyList()
                    else Search.run(store, events, parsed, zone)
                    HomeState(
                        results,
                        parsed.keywords,
                        summary = Search.summary(store, results, parsed, zone),
                        chatOnly = parsed.chat && results.all { it.kind == Kind.CHAT },
                    )
                }
            }
            home = state
        }
    }

    fun open(id: Long, keywords: List<String> = emptyList()) {
        screen = Screen.Detail(id)
        if (detail?.rec?.id != id) detail = null
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) { store.get(id)?.let { detailOf(it).copy(keywords = keywords) } }
            if (loaded == null) screen = Screen.Home else detail = loaded
        }
    }

    private fun detailOf(rec: Rec): DetailState {
        val zone = ZoneId.systemDefault()
        val (from, until) = Search.dayOf(rec.ts, zone)
        // 하루 종일 일정은 UTC 기준이라 하루씩 넓혀 읽고 현지 날짜로 거른다
        val events = CalendarRepo.events(getApplication(), from - 86_400_000, until + 86_400_000)
        val (previous, next) = store.neighbors(rec)
        val parsed = DateParser.parse(rec.body, LocalDateTime.ofInstant(Instant.ofEpochMilli(rec.ts), zone))
        return DetailState(
            rec, store.related(rec), previous, next, Search.nearby(store, events, rec, zone),
            appointments = Appointment.load(getApplication(), store, rec), suggested = parsed?.let { it.date to it.time },
        )
    }

    /** 앱으로 돌아왔거나 달력 권한이 바뀐 뒤. */
    fun refreshDetail() {
        val shown = detail ?: return
        if ((screen as? Screen.Detail)?.id == shown.rec.id) open(shown.rec.id, shown.keywords)
    }

    /** "시간·알림" 저장. 안 되면 [onDone]에 까닭. */
    fun changeAppointment(id: Long, target: Target, date: LocalDate, time: LocalTime?, picks: Picks, onDone: (String?) -> Unit) {
        val keywords = detail?.keywords.orEmpty()
        viewModelScope.launch {
            val app = getApplication<App>()
            val changed = withContext(Dispatchers.IO) {
                runCatching { store.get(id)?.let { Appointment.change(app, store, it, target, date, time, picks) } }.getOrNull()
            }
            val error = if (changed == null) "저장하지 못했어요. 저장 공간을 확인해 주세요." else changed.error
            if (changed != null && error == null) {
                Finder.changed(app) // 위젯과 첫 화면
                message = changed.warning ?: if (target == Target.Memo && !Notices.allowed(app)) {
                    "저장했어요. 알림이 꺼져 있어 울리지 않아요."
                } else "저장했어요."
                if ((screen as? Screen.Detail)?.id == id) open(changed.rec, keywords)
            }
            onDone(error)
        }
    }

    /** 고른 결과를 GPT에 넘기기 전 미리보기 화면으로. 앞의 [checked]개가 선택된 상태. 아직 아무것도 나가지 않는다. */
    fun openHandoff(results: List<Result>, checked: Int = 10) {
        val back = screen
        viewModelScope.launch {
            val items = withContext(Dispatchers.IO) {
                results.mapNotNull { r ->
                    val body = if (r.recId == null) r.detail else store.get(r.recId)?.body ?: return@mapNotNull null
                    val time = if (r.allDay) "하루 종일" else formatTime(r.ts.toTime())
                    val head = "${formatDate(r.ts.toDate())} $time · ${r.source}"
                    HandoffItem("$head\n${r.title}", "[$head] ${r.title}\n${body.take(Handoff.LIMIT + 1)}".trim())
                }
            }
            handoff = HandoffState(items, items.indices.take(checked).toSet(), back = back)
            screen = Screen.Handoff
        }
    }

    fun openImport() {
        if (!importing.running) importing = ImportState()
        screen = Screen.Import
    }

    fun startImport(uri: Uri) {
        if (importing.running || cleaning) return
        importing = ImportState(running = true)
        importJob = viewModelScope.launch {
            var last = GptImport.Report()
            val message = try {
                withContext(Dispatchers.IO) {
                    getApplication<App>().contentResolver.openInputStream(uri)!!.use { input ->
                        GptImport.run(input, store) {
                            last = it
                            importing = importing.copy(report = it)
                        }
                    }
                }
                if (last.cut) "파일이 끝까지 읽히지 않아 일부만 가져왔어요. 파일을 다시 내려받아 한 번 더 가져와 주세요."
                else if (last.found) "다 가져왔어요."
                else "이 파일에서 GPT 대화를 찾지 못했어요. '데이터 내보내기'로 받은 zip인지 확인해 주세요."
            } catch (e: CancellationException) {
                importing = ImportState(report = last, message = "그만뒀어요. 지금까지 가져온 것은 남아 있어요.")
                search()
                throw e
            } catch (e: SQLiteFullException) {
                "저장 공간이 모자라서 멈췄어요."
            } catch (e: Exception) {
                "가져오지 못했어요. 파일을 다시 확인해 주세요."
            } catch (e: OutOfMemoryError) {
                "대화 하나가 너무 커서 멈췄어요."
            }
            importing = ImportState(report = last, message = message)
            search()
        }
    }

    fun cancelImport() {
        importJob?.cancel()
    }

    /** 지운 글의 흔적 정리. [chats]면 가져온 GPT 대화를 먼저 모두 지운다. */
    fun cleanUp(chats: Boolean, auto: Boolean = false) {
        if (cleaning || importing.running) {
            message = "가져오기가 끝난 뒤에 해 주세요."
            return
        }
        cleaning = true
        viewModelScope.launch {
            val done = withContext(Dispatchers.IO) {
                runCatching {
                    val app = getApplication<App>()
                    val alerts = store.reminds()
                    val items = if (auto) store.pending() else emptyList()
                    if (chats) store.deleteChats()
                    if (auto) {
                        store.deleteKind(Kind.MSG)
                        items.forEach { Notices.cancelFound(app, it.id) }
                        Finder.forget()
                        Finder.changed(app)
                    }
                    alerts.filter { store.get(it.rec) == null }.forEach { Alarms.cancel(app, it) }
                    store.purge()
                }.isSuccess
            }
            cleaning = false
            message = if (done) "정리했어요." else "정리를 마치지 못했어요. 남은 공간을 확인하고 다시 눌러 주세요."
            refreshStorage()
        }
    }

    fun delete(id: Long) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val app = getApplication<App>()
                store.pending().filter { it.rec == id }.forEach { Notices.cancelFound(app, it.id) }
                Alarms.remove(app, id)
                store.delete(id)
                Finder.changed(app)
            }
            screen = Screen.Home
            search()
        }
    }

    fun dismissFound(id: Long) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { Finder.settle(getApplication(), id, Found.DISMISSED) }
            search()
        }
    }

    fun openStorage() {
        screen = Screen.Storage
        refreshStorage()
    }

    private fun refreshStorage() {
        viewModelScope.launch {
            val fresh = withContext(Dispatchers.IO) {
                val (records, textBytes) = store.totals()
                val fs = StatFs(getApplication<App>().filesDir.path)
                StorageState(records, textBytes, store.fileSize(), fs.availableBytes, fs.totalBytes, chats = store.chatCount())
            }
            storage = fresh.copy(progress = storage.progress, report = storage.report)
        }
    }

    fun startBench() {
        if (benchJob?.isCompleted == false) return // 그만두는 중인 시험이 끝날 때까지 기다린다
        if (storage.freeBytes in 1 until 500L * 1024 * 1024) {
            message = "시험하려면 남은 공간이 500MB 이상 필요해요."
            return
        }
        storage = storage.copy(progress = 0f, report = null)
        benchJob = viewModelScope.launch(Dispatchers.Default) {
            try {
                val report = Bench.run(getApplication()) { p -> storage = storage.copy(progress = p) }
                storage = storage.copy(progress = null, report = report)
            } catch (e: CancellationException) {
                storage = storage.copy(progress = null)
                throw e
            } catch (e: Exception) {
                storage = storage.copy(progress = null)
                message = "시험에 실패했어요. 저장 공간을 확인해 주세요."
            }
        }
    }

    fun cancelBench() {
        benchJob?.cancel()
    }

    fun export(uri: Uri) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    getApplication<App>().contentResolver.openOutputStream(uri, "wt")!!.bufferedWriter().use {
                        Export.write(store, it, ZoneId.systemDefault())
                    }
                }.isSuccess
            }
            message = if (ok) "내보냈어요." else "내보내지 못했어요."
        }
    }
}
