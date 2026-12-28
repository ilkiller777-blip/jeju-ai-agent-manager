package app.moa.note

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.moa.note.core.Candidate
import app.moa.note.core.DateParser
import app.moa.note.data.CalendarInfo
import app.moa.note.data.CalendarRepo
import app.moa.note.data.Alerts
import app.moa.note.data.Found
import app.moa.note.data.Picks
import app.moa.note.notify.Alarms
import app.moa.note.notify.Finder
import app.moa.note.notify.Notices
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
    /** 알림에서 직접 고른 것. 안 고른 줄은 [picks]가 정한다. */
    private var chosen by mutableStateOf(saved.get<String>("picks")?.let(Picks::decode) ?: Picks())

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
    /** 이번에 달력에 넣은(또는 이미 있던) 일정의 id. 대화 기록과 잇는 데 쓴다. */
    var eventId: Long? = null
        private set

    /** 지금 화면에 보이는 알림 선택. 메모 알림과 달력 알림이 함께 쓴다. */
    fun picks(): Picks = Alerts.resolve(prefs, chosen, time != null)

    fun choosePicks(value: Picks) {
        chosen = Alerts.choose(prefs, chosen, value, time != null)
        saved["picks"] = chosen.encode()
        message = null
    }

    fun pickHourTime(value: LocalTime) {
        val shown = picks()
        pickTime(value)
        chosen = Alerts.hourPicked(prefs, shown)
        saved["picks"] = chosen.encode()
    }

    /** 지금 저장하면 실제로 걸릴 알림 수(지난 것은 빠진다). */
    fun alertCount(now: Long = System.currentTimeMillis()): Int =
        date?.let { Alerts.reminds(0, it, time, picks(), now).size } ?: 0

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
        chosen = Picks()
        saved["picks"] = null
        eventId = null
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
        val now = System.currentTimeMillis()
        val picks = picks()
        if (toCalendar) {
            val max = calendars.firstOrNull { it.id == calendar }?.maxReminders ?: 0
            Alerts.calendarError(day!!, at, picks, now, max)?.let {
                message = it
                return
            }
        }
        saving = true
        val body = text
        val name = title.trim().ifEmpty { body.trim().lineSequence().first().take(40) }
        val id = editId
        val app = getApplication<App>()
        val minutes = if (toCalendar) Alerts.minutes(day!!, at, picks, now) else emptyList()
        val alerts = if (!toCalendar && id == null && day != null) Alerts.reminds(0, day, at, picks, now) else emptyList()
        notice = null
        val found = foundId
        saveJob = viewModelScope.launch {
            var failure = "저장하지 못했어요. 저장 공간을 확인해 주세요."
            var warning: String? = null
            val result = withContext(Dispatchers.IO) {
                var created: Long? = null
                var linked: Long? = null
                runCatching {
                    if (id != null) return@runCatching app.store.edit(id, name, body)?.also { new ->
                        // 알림은 고친 기록으로 옮겨 다시 건다
                        runCatching { Alarms.moved(app, id, new) }.onFailure { warning = "고쳤지만 알림은 다시 걸지 못했어요." }
                    }
                    var stored = body
                    if (toCalendar) {
                        val times = CalendarRepo.times(day!!, at, ZoneId.systemDefault())
                        // 앞선 시도에서 이미 달력에 들어갔거나 같은 약속이 있으면 다시 넣지 않는다
                        val there = eventOnly && CalendarRepo.events(app, times.start, times.start + 1)
                            .any { it.title == name && it.begin == times.start }
                        if (there) {
                            warning = "달력에 이미 있는 일정이에요. 알림은 바꾸지 않았어요."
                            linked = CalendarRepo.find(app, name, day, at).singleOrNull()
                        }
                        if (!there && saved.get<Boolean>("inCalendar") != true) {
                            created = CalendarRepo.insert(app, calendar!!, name, body, times)
                            linked = created
                            if (created == null) {
                                failure = "달력에 넣지 못했어요. 다른 달력을 골라 보세요."
                                return@runCatching null
                            }
                            val failed = minutes.count { !CalendarRepo.addReminder(app, created!!, it) }
                            if (failed > 0) warning = "일정은 저장했지만 알림 ${failed}개는 넣지 못했어요."
                            prefs.edit().putLong("calendar", calendar).apply()
                        }
                        if (eventOnly) {
                            // 찾은 약속의 기록에 잇는다. 못 이어도 일정은 들어갔다(나중에 제목·시각으로 찾는다)
                            val rec = found?.let { app.store.found(it)?.rec }
                            if (rec != null) linked?.let { runCatching { app.store.link(rec, it) } }
                            return@runCatching 0L
                        }
                        stored = "$body\n\n[일정] ${formatDate(day)} ${at?.let(::formatTime) ?: "하루 종일"}"
                    }
                    val kind = when {
                        toCalendar -> Kind.EVENT
                        source == "메모" || source == "말로" -> Kind.MEMO
                        else -> Kind.SHARE
                    }
                    val new = app.store.insert(System.currentTimeMillis(), kind, name, source, stored)
                    linked?.let { runCatching { app.store.link(new, it) } }
                    if (alerts.isNotEmpty()) {
                        runCatching { Alarms.replace(app, new, alerts) }
                            .onSuccess { if (!Notices.allowed(app)) warning = "저장했어요. 알림이 꺼져 있어 울리지 않아요." }
                            .onFailure { warning = "저장했지만 알림은 걸지 못했어요." }
                    }
                    new
                }.getOrElse {
                    // 기록을 저장하지 못했으면 방금 만든 일정을 되돌려, 다시 눌러도 두 번 생기지 않게 한다
                    created?.let {
                        if (!CalendarRepo.delete(app, it)) {
                            saved["inCalendar"] = true
                            failure = "달력에는 넣었지만 기록은 저장하지 못했어요. 저장 공간을 확인해 주세요."
                        }
                    }
                    null
                }.also { if (it != null) eventId = linked }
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
}
