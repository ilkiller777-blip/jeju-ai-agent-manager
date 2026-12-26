package app.moa.note

import android.app.Application
import android.net.Uri
import android.os.StatFs
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.moa.note.core.Query
import app.moa.note.core.QueryParser
import app.moa.note.data.Bench
import app.moa.note.data.CalendarRepo
import app.moa.note.data.Export
import app.moa.note.data.Rec
import app.moa.note.data.Result
import app.moa.note.data.Search
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

sealed interface Screen {
    data object Home : Screen
    data class Detail(val id: Long) : Screen
    data object Draft : Screen
    data object Storage : Screen
}

data class HomeState(val results: List<Result> = emptyList(), val keywords: List<String> = emptyList(), val searching: Boolean = false)

data class DetailState(val rec: Rec, val related: List<Rec>)

data class StorageState(
    val records: Long = 0,
    val textBytes: Long = 0,
    val dbBytes: Long = 0,
    val freeBytes: Long = 0,
    val totalBytes: Long = 0,
    val progress: Float? = null,
    val report: Bench.Report? = null,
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

    private var searchJob: Job? = null
    private var benchJob: Job? = null

    fun search(text: String = query, wait: Long = 0) {
        query = text
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            delay(wait)
            val blank = text.isBlank()
            home = home.copy(searching = true)
            val state = withContext(Dispatchers.IO) {
                val zone = ZoneId.systemDefault()
                if (blank) {
                    HomeState(store.recent().map { Result(it.id, it.ts, it.source, it.title, Search.snippet(it.body, emptyList()), 0) })
                } else {
                    val today = LocalDate.now()
                    val parsed: Query = QueryParser.parse(text, today)
                    val (from, until) = Search.calendarRange(parsed, today, zone)
                    val events = CalendarRepo.events(getApplication(), from, until)
                    // 물음말만 있으면(키워드도 기간도 없음) 결과를 내지 않는다
                    val results = if (parsed.keywords.isEmpty() && parsed.period == null) emptyList()
                    else Search.run(store, events, parsed, zone)
                    HomeState(results, parsed.keywords)
                }
            }
            home = state
        }
    }

    fun open(id: Long) {
        screen = Screen.Detail(id)
        if (detail?.rec?.id != id) detail = null
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) { store.get(id)?.let { DetailState(it, store.related(it)) } }
            if (loaded == null) screen = Screen.Home else detail = loaded
        }
    }

    fun delete(id: Long) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { store.delete(id) }
            screen = Screen.Home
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
                StorageState(records, textBytes, store.fileSize(), fs.availableBytes, fs.totalBytes)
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
