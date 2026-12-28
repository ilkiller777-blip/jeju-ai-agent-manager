package app.moa.note

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.moa.note.core.Candidate
import app.moa.note.core.Talk
import app.moa.note.data.Kind
import app.moa.note.data.SharedText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * "대화 저장" 화면. 글 전체는 커서 화면 상태에 담지 않는다(앱이 다시 켜지면 공유받은 것에서 다시 읽는다).
 */
class TalkViewModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    var text by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var isFile = false
        private set
    var candidates by mutableStateOf(emptyList<Candidate>())
        private set
    var call by mutableStateOf(saved.get<Boolean>("call") ?: false)
        private set
    var title by mutableStateOf(saved.get<String>("talkTitle") ?: "")
        private set
    var time by mutableStateOf(saved.get<String>("talkTime")?.let(LocalDateTime::parse) ?: now())
        private set
    var timeKnown by mutableStateOf(saved.get<Boolean>("timeKnown") ?: false)
        private set
    var savedRec by mutableStateOf(saved.get<Long>("savedRec"))
        private set
    var saving by mutableStateOf(false)
        private set
    /** 달력에 넣는 중인 후보 */
    var picking by mutableStateOf(saved.get<Int>("picking"))
        private set
    var added by mutableStateOf(saved.get<ArrayList<String>>("added")?.toSet() ?: emptySet())
        private set
    /** "일반 글로 저장"을 고른 경우 */
    var plain by mutableStateOf(saved.get<Boolean>("plain") ?: false)
        private set

    private var loaded = false
    private var job: Job? = null

    private fun now() = LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES)

    /** [fresh]면 새로 공유받은 것. 아니면(회전 등) 이미 읽은 것을 그대로 둔다. */
    fun load(shared: String?, uri: Uri?, fresh: Boolean = false) {
        if (loaded && !fresh) return
        loaded = true
        if (fresh) reset()
        isFile = uri != null
        text = null
        error = null
        viewModelScope.launch {
            val read = withContext(Dispatchers.IO) {
                if (uri != null) SharedText.read(getApplication(), uri) else SharedText.Read(shared, null, null)
            }
            val body = read.text
            if (body == null) {
                error = read.error
                return@launch
            }
            // 처음 읽을 때만 파일 이름으로 채운다(고친 값은 지킨다)
            if (saved.get<Boolean>("filled") != true) {
                val name = Talk.parseName(read.name)
                chooseCall(name.call)
                name.time?.let { changeTime(it) }
                changeTitle(name.party ?: withContext(Dispatchers.Default) { Talk.utterances(body.take(2000)).firstOrNull()?.take(30).orEmpty() })
                saved["filled"] = true
            }
            text = body
            find()
        }
    }

    private fun reset() {
        for (key in listOf("call", "talkTitle", "talkTime", "timeKnown", "savedRec", "picking", "added", "events", "plain", "filled")) {
            saved.remove<Any>(key)
        }
        call = false
        title = ""
        time = now()
        timeKnown = false
        savedRec = null
        saving = false
        picking = null
        added = emptySet()
        plain = false
        candidates = emptyList()
    }

    private fun find() {
        val body = text ?: return
        val at = time
        job?.cancel()
        job = viewModelScope.launch { candidates = withContext(Dispatchers.Default) { Talk.find(body, at) } }
    }

    fun chooseCall(value: Boolean) {
        call = value
        saved["call"] = value
    }

    fun changeTitle(value: String) {
        title = value
        saved["talkTitle"] = value
    }

    fun changeTime(value: LocalDateTime) {
        time = value
        timeKnown = true
        saved["talkTime"] = value.toString()
        saved["timeKnown"] = true
        find()
    }

    fun pick(index: Int?) {
        picking = index
        saved["picking"] = index
    }

    fun usePlain() {
        plain = true
        saved["plain"] = true
    }

    fun key(c: Candidate) = "${c.date} ${c.time} ${c.sentence}"

    /** [event]는 방금 달력에 넣은 일정. 대화를 저장했으면 바로, 아니면 저장할 때 그 기록에 잇는다. */
    fun markAdded(c: Candidate, event: Long? = null) {
        added = added + key(c)
        saved["added"] = ArrayList(added)
        if (event == null) return
        saved["events"] = (saved.get<LongArray>("events") ?: longArrayOf()) + event
        savedRec?.let(::link)
    }

    private fun link(rec: Long) {
        val app = getApplication<App>()
        saved.get<LongArray>("events")?.forEach { runCatching { app.store.link(rec, it) } }
    }

    val source: String get() = if (call) "통화" else "대화"

    /** 대화 전체를 기록 1건으로. 같은 시각의 같은 글은 두 번 저장하지 않는다. */
    fun save() {
        val body = text ?: return
        if (saving || savedRec != null) return
        saving = true
        val name = title.trim().ifEmpty { source }
        val ts = time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val from = source
        val app = getApplication<App>()
        viewModelScope.launch {
            val id = withContext(Dispatchers.IO) {
                runCatching { app.store.same(ts, Kind.VOICE, body) ?: app.store.insert(ts, Kind.VOICE, name, from, body) }.getOrNull()
            }
            saving = false
            if (id == null) error = "저장하지 못했어요. 저장 공간을 확인해 주세요."
            else {
                savedRec = id
                saved["savedRec"] = id
                link(id)
            }
        }
    }
}
