package app.moa.note

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.moa.note.core.DateParser
import app.moa.note.data.CalendarInfo
import app.moa.note.data.CalendarRepo
import app.moa.note.data.Kind
import app.moa.note.ui.formatDate
import app.moa.note.ui.formatTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** 확인 화면의 작성 중인 내용. 화면을 돌려도 유지되고, 저장은 한 번만 된다. */
class DraftViewModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var text by mutableStateOf(saved.get<String>("text") ?: "")
        private set
    var title by mutableStateOf(saved.get<String>("title") ?: "")
        private set
    var date by mutableStateOf(saved.get<String>("date")?.let(LocalDate::parse))
        private set
    var time by mutableStateOf(saved.get<String>("time")?.let(LocalTime::parse))
        private set
    var editId: Long? = saved["editId"]
        private set
    var source: String = saved["source"] ?: "메모"
        private set
    private var titleTouched = saved["titleTouched"] ?: false
    private var dateTouched = saved["dateTouched"] ?: false
    private var original: String = saved["original"] ?: ""

    var calendars by mutableStateOf(emptyList<CalendarInfo>())
        private set
    var calendarId by mutableStateOf<Long?>(null)
        private set
    var saving by mutableStateOf(false)
        private set
    /** 저장이 끝난 기록의 id */
    var savedId by mutableStateOf<Long?>(null)
        private set
    var message by mutableStateOf<String?>(null)

    val started: Boolean get() = saved["started"] ?: false
    val dirty: Boolean get() = text.trim() != original.trim()

    private var saveJob: Job? = null

    init {
        if (started) refreshCalendars() // 앱이 꺼졌다 다시 켜진 경우
    }

    fun startNew(initial: String, from: String) {
        reset(null, from)
        original = if (from == "메모") "" else initial
        saved["original"] = original
        changeText(initial)
    }

    fun startEdit(id: Long, oldTitle: String, body: String) {
        reset(id, "")
        original = body
        saved["original"] = body
        titleTouched = true
        saved["titleTouched"] = true
        changeTitle(oldTitle)
        text = body
        saved["text"] = body
    }

    private fun reset(id: Long?, from: String) {
        saved["started"] = true
        editId = id
        saved["editId"] = id
        source = from
        saved["source"] = from
        titleTouched = false
        dateTouched = false
        saved["titleTouched"] = false
        saved["dateTouched"] = false
        saveJob?.cancel()
        saving = false
        savedId = null
        message = null
        title = ""
        date = null
        time = null
        refreshCalendars()
    }

    fun changeText(value: String) {
        text = value
        saved["text"] = value
        if (editId != null) return
        val now = LocalDateTime.now()
        if (!dateTouched) {
            val parsed = DateParser.parse(value, now)
            setWhen(parsed?.date, parsed?.time)
        }
        if (!titleTouched) {
            title = DateParser.suggestTitle(value, now)
            saved["title"] = title
        }
    }

    fun changeTitle(value: String) {
        title = value
        saved["title"] = value
        titleTouched = true
        saved["titleTouched"] = true
    }

    fun pickDate(value: LocalDate?) {
        markDateTouched()
        setWhen(value, if (value == null) null else time)
    }

    fun pickTime(value: LocalTime?) {
        markDateTouched()
        setWhen(date, value)
    }

    private fun markDateTouched() {
        dateTouched = true
        saved["dateTouched"] = true
    }

    private fun setWhen(d: LocalDate?, t: LocalTime?) {
        date = d
        time = t
        saved["date"] = d?.toString()
        saved["time"] = t?.toString()
    }

    fun refreshCalendars() {
        calendars = CalendarRepo.writableCalendars(getApplication())
        val last = prefs.getLong("calendar", -1)
        calendarId = (calendars.firstOrNull { it.id == last } ?: calendars.firstOrNull())?.id
    }

    fun chooseCalendar(id: Long) {
        calendarId = id
        prefs.edit().putLong("calendar", id).apply()
    }

    /** 사용자가 저장 버튼을 눌렀을 때만 부른다. */
    fun save(toCalendar: Boolean) {
        if (saving || savedId != null || text.isBlank()) return
        val day = date
        val at = time
        val calendar = calendarId
        if (toCalendar && (day == null || calendar == null)) return
        saving = true
        val body = text
        val name = title.trim().ifEmpty { body.trim().lineSequence().first().take(40) }
        val id = editId
        val app = getApplication<App>()
        saveJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    if (id != null) return@runCatching app.store.edit(id, name, body)
                    var stored = body
                    if (toCalendar) {
                        val times = CalendarRepo.times(day!!, at, ZoneId.systemDefault())
                        if (!CalendarRepo.insert(app, calendar!!, name, body, times)) return@runCatching null
                        prefs.edit().putLong("calendar", calendar).apply()
                        stored = "$body\n\n[일정] ${formatDate(day)} ${at?.let(::formatTime) ?: "하루 종일"}"
                    }
                    val kind = when {
                        toCalendar -> Kind.EVENT
                        source == "메모" -> Kind.MEMO
                        else -> Kind.SHARE
                    }
                    app.store.insert(System.currentTimeMillis(), kind, name, source, stored)
                }.getOrNull()
            }
            if (result == null) {
                saving = false
                message = if (toCalendar) "달력에 넣지 못했어요. 다른 달력을 골라 보세요." else "저장하지 못했어요. 저장 공간을 확인해 주세요."
            } else {
                savedId = result
            }
        }
    }
}
