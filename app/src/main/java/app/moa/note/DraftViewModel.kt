package app.moa.note

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.moa.note.core.Candidate
import app.moa.note.core.DateParser
import app.moa.note.data.CalendarInfo
import app.moa.note.data.CalendarRepo
import app.moa.note.data.Found
import app.moa.note.data.Remind
import app.moa.note.notify.Alarms
import app.moa.note.notify.Finder
import app.moa.note.notify.Notices
import app.moa.note.ui.alertChoices
import app.moa.note.data.Kind
import app.moa.note.ui.formatDate
import app.moa.note.ui.formatTime
import app.moa.note.widget.MoaWidget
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

    /** 대화에서 찾은 약속: 기록은 만들지 않고 달력에만 넣는다(대화는 따로 1건으로 저장). */
    var calendarOnly by mutableStateOf(saved.get<Boolean>("calendarOnly") ?: false)
        private set

    /** "찾은 약속"에서 온 경우 그 항목. 달력에 넣으면 '넣음'으로 표시한다. */
    private var foundId: Long? = saved["foundId"]
    /** 메모 알림으로 직접 고른 값. 안 골랐으면 [alert]가 정한다. */
    private var alertChoice by mutableStateOf(saved.get<Int>("alert"))

    /** 시각을 짐작해 넣었으면 근거가 된 낱말("저녁"). 시간을 직접 고르면 없어진다. */
    var guessed by mutableStateOf(saved.get<String>("guessed"))
        private set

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
    /** 저장은 됐지만 알려야 할 것(알림 실패) */
    var notice: String? = null
        private set
    /** 일정 몇 분 전에 알릴지. [NO_REMINDER]면 알림 없음. 마지막 선택을 기억한다. */
    var reminder by mutableIntStateOf(prefs.getInt("reminder", 30))
        private set

    fun chooseReminder(minutes: Int) {
        reminder = minutes
        prefs.edit().putInt("reminder", minutes).apply()
    }

    /**
     * "메모만 저장"할 때의 알림(몇 분 전, [NO_REMINDER]면 없음). 앞으로 올 날짜+시각이면 30분 전
     * (30분이 안 남았으면 그 시각), 그 밖에는 없음이 기본. 지난 시각의 알림은 없음.
     */
    fun alert(now: Long = System.currentTimeMillis()): Int {
        val day = date ?: return NO_REMINDER
        val at = time
        fun ahead(before: Int) = Remind(0, day, at, before).at(ZoneId.systemDefault()) > now
        val chosen = alertChoice?.takeIf { c -> alertChoices(at != null).any { it.first == c } }
            ?: if (at == null) NO_REMINDER else if (ahead(30)) 30 else 0
        return if (chosen != NO_REMINDER && ahead(chosen)) chosen else NO_REMINDER
    }

    fun chooseAlert(before: Int) {
        alertChoice = before
        saved["alert"] = before
    }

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

    /** 약속 후보 확인. 날짜는 대화 시각 기준으로 이미 정해져 있어 글을 고쳐도 바꾸지 않는다. */
    fun startEvent(candidate: Candidate, from: String, spoken: LocalDateTime, found: Long? = null, party: String? = null) {
        reset(null, from)
        foundId = found
        saved["foundId"] = found
        calendarOnly = true
        saved["calendarOnly"] = true
        original = candidate.sentence
        saved["original"] = original
        text = candidate.sentence
        saved["text"] = text
        val suggested = DateParser.suggestTitle(candidate.sentence, spoken)
        changeTitle(if (party == null) suggested else "$party · $suggested".take(40))
        markDateTouched()
        setWhen(candidate.date, candidate.time)
        if (candidate.time == null) guess(candidate.sentence, spoken)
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
        notice = null
        saved["inCalendar"] = false
        calendarOnly = false
        saved["calendarOnly"] = false
        foundId = null
        saved["foundId"] = null
        alertChoice = null
        saved["alert"] = null
        reminder = prefs.getInt("reminder", 30)
        title = ""
        date = null
        time = null
        guessed = null
        saved["guessed"] = null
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
            guess(value, now)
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
        guessed = null
        saved["guessed"] = null
    }

    private fun guess(text: String, spoken: LocalDateTime) {
        val (word, at) = DateParser.roughTime(text, spoken) ?: return
        setWhen(date, at)
        guessed = word
        saved["guessed"] = word
    }

    /** 고른 달력 알림이 울릴 때가 이미 지났는지. */
    fun reminderPassed(now: LocalDateTime = LocalDateTime.now()): Boolean {
        val day = date ?: return false
        if (reminder == NO_REMINDER) return false
        val at = time?.let { day.atTime(it).minusMinutes(reminder.toLong()) } ?: day.minusDays(1).atTime(9, 0)
        return at < now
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
        val eventOnly = calendarOnly
        if (eventOnly && !toCalendar) return
        saving = true
        val body = text
        val name = title.trim().ifEmpty { body.trim().lineSequence().first().take(40) }
        val id = editId
        val app = getApplication<App>()
        val minutes = if (at == null && reminder != NO_REMINDER) ALL_DAY_REMINDER else reminder
        notice = null
        val found = foundId
        val alert = if (!toCalendar && id == null) alert() else NO_REMINDER
        saveJob = viewModelScope.launch {
            var failure = "저장하지 못했어요. 저장 공간을 확인해 주세요."
            var warning: String? = null
            val result = withContext(Dispatchers.IO) {
                var eventId: Long? = null
                runCatching {
                    if (id != null) return@runCatching app.store.edit(id, name, body)?.also { new ->
                        // 알림은 고친 기록으로 옮겨 다시 건다
                        runCatching {
                            Alarms.cancel(app, id)
                            app.store.remind(new)?.let { Alarms.set(app, it) }
                        }.onFailure { warning = "고쳤지만 알림은 다시 걸지 못했어요." }
                    }
                    var stored = body
                    if (toCalendar) {
                        val times = CalendarRepo.times(day!!, at, ZoneId.systemDefault())
                        // 앞선 시도에서 이미 달력에 들어갔거나 같은 약속이 있으면 다시 넣지 않는다
                        val there = eventOnly && CalendarRepo.events(app, times.start, times.start + 1)
                            .any { it.title == name && it.begin == times.start }
                        if (there) warning = "달력에 이미 있는 일정이에요."
                        if (!there && saved.get<Boolean>("inCalendar") != true) {
                            eventId = CalendarRepo.insert(app, calendar!!, name, body, times)
                            if (eventId == null) {
                                failure = "달력에 넣지 못했어요. 다른 달력을 골라 보세요."
                                return@runCatching null
                            }
                            if (minutes != NO_REMINDER && !CalendarRepo.addReminder(app, eventId!!, minutes)) {
                                warning = "일정은 저장했지만 알림은 넣지 못했어요."
                            }
                            prefs.edit().putLong("calendar", calendar).apply()
                        }
                        if (eventOnly) return@runCatching 0L
                        stored = "$body\n\n[일정] ${formatDate(day)} ${at?.let(::formatTime) ?: "하루 종일"}"
                    }
                    val kind = when {
                        toCalendar -> Kind.EVENT
                        source == "메모" || source == "말로" -> Kind.MEMO
                        else -> Kind.SHARE
                    }
                    val new = app.store.insert(System.currentTimeMillis(), kind, name, source, stored)
                    if (alert != NO_REMINDER) {
                        runCatching { Alarms.set(app, Remind(new, day!!, at, alert)) }
                            .onSuccess { if (!Notices.allowed(app)) warning = "저장했어요. 알림이 꺼져 있어 울리지 않아요." }
                            .onFailure { warning = "저장했지만 알림은 걸지 못했어요." }
                    }
                    new
                }.getOrElse {
                    // 기록을 저장하지 못했으면 방금 만든 일정을 되돌려, 다시 눌러도 두 번 생기지 않게 한다
                    eventId?.let { created ->
                        if (!CalendarRepo.delete(app, created)) {
                            saved["inCalendar"] = true
                            failure = "달력에는 넣었지만 기록은 저장하지 못했어요. 저장 공간을 확인해 주세요."
                        }
                    }
                    null
                }
            }
            if (toCalendar && result != null) {
                if (found != null) withContext(Dispatchers.IO) { runCatching { Finder.settle(app, found, Found.ADDED) } }
                MoaWidget.refresh(app)
            }
            if (result == null) {
                saving = false
                message = failure
            } else {
                notice = warning
                savedId = result
            }
        }
    }

    companion object {
        const val NO_REMINDER = -1
        /** 하루 종일 일정은 그날 0시 기준이라, 한밤에 울리지 않게 전날 오전 9시로 한다. */
        const val ALL_DAY_REMINDER = 15 * 60
    }
}
