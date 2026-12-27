package app.moa.note

import android.app.Activity
import android.speech.RecognizerIntent
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.CalendarContract.Instances
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import app.moa.note.core.Candidate
import app.moa.note.core.QueryParser
import app.moa.note.data.CalendarRepo
import app.moa.note.data.Kind
import app.moa.note.data.Search
import app.moa.note.data.SharedText
import app.moa.note.data.Store
import app.moa.note.widget.MoaWidget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

class FakeFiles : ContentProvider() {
    var name = ""
    var bytes = ByteArray(0)
    override fun onCreate() = true
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor =
        MatrixCursor(arrayOf("_display_name")).apply { addRow(arrayOf<Any>(name)) }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val file = File.createTempFile("shared", ".txt", context!!.cacheDir).apply { writeBytes(bytes) }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun getType(uri: Uri) = "text/plain"
    override fun insert(uri: Uri, v: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}

/** 일정 조회(Instances)까지 흉내 낸다. */
class FakeEvents : ContentProvider() {
    class Event(val title: String, val begin: Long, val end: Long, val allDay: Boolean = false)

    val events = mutableListOf<Event>()

    override fun onCreate() = true
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor {
        if (p?.firstOrNull() != Instances.TITLE) {
            return MatrixCursor(arrayOf("_id", "name", "account")).apply { addRow(arrayOf<Any>(1L, "내 달력", "a")) }
        }
        return MatrixCursor(p).apply {
            for (e in events) addRow(arrayOf<Any?>(e.title, "", "", e.begin, if (e.allDay) 1 else 0, e.end))
        }
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri {
        if (uri.pathSegments.first() == "events") {
            events.add(Event(values!!.getAsString("title"), values.getAsLong("dtstart"), values.getAsLong("dtend")))
        }
        return ContentUris.withAppendedId(uri, events.size.toLong())
    }
    override fun getType(uri: Uri): String? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}

@RunWith(RobolectricTestRunner::class)
class TalkFlowTest {
    private val app = RuntimeEnvironment.getApplication() as App
    private val zone = ZoneId.systemDefault()

    private fun waitFor(what: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!what() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertTrue(what())
    }

    private fun files(name: String, text: String): FakeFiles =
        Robolectric.setupContentProvider(FakeFiles::class.java, "test.files").also {
            it.name = name
            it.bytes = text.toByteArray()
        }

    private fun share(uri: String) = Intent(app, ShareActivity::class.java).setAction(Intent.ACTION_SEND)
        .setType("text/plain").putExtra(Intent.EXTRA_STREAM, Uri.parse(uri))

    private fun open(intent: Intent): Pair<TalkViewModel, DraftViewModel> {
        val activity = Robolectric.buildActivity(ShareActivity::class.java, intent).setup().get()
        val models = ViewModelProvider(activity)
        return models[TalkViewModel::class.java] to models[DraftViewModel::class.java]
    }

    @Test fun sharedFileBecomesOneVoiceRecord() {
        files("통화 녹음 홍길동_241203_153012.txt", "참석자 1 00:01\n내일 3시에 만나요.\n")
        val (talk, _) = open(share("content://test.files/1"))
        waitFor { talk.candidates.isNotEmpty() }
        assertEquals("홍길동", talk.title)
        assertEquals("통화", talk.source)
        assertEquals(LocalDateTime.of(2024, 12, 3, 15, 30), talk.time)
        assertEquals(LocalDate.of(2024, 12, 4), talk.candidates.single().date)
        assertEquals(0L, app.store.totals().first) // 누르기 전에는 저장하지 않는다
        talk.save()
        talk.save()
        waitFor { talk.savedRec != null }
        assertEquals(1L, app.store.totals().first)
        val rec = app.store.get(talk.savedRec!!)!!
        assertEquals(Kind.VOICE to "통화", rec.kind to rec.source)
        assertEquals(talk.time.atZone(zone).toInstant().toEpochMilli(), rec.ts)
        assertTrue("참석자 1 00:01" in rec.body) // 원문 그대로
    }

    @Test fun longTextUsesTalkScreenAndShortTextDoesNot() {
        val long = Intent(app, ShareActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "내일 3시에 만나요. ".repeat(30))
        val (talk, draft) = open(long)
        waitFor { talk.text != null }
        assertEquals("대화", talk.source)
        assertFalse(talk.timeKnown)
        assertFalse(draft.started)
    }

    @Test fun tooLargeAndNonContentAreRefused() {
        files("큰.txt", "가".repeat(800_000))
        assertEquals("파일이 너무 커요. 2MB까지만 받을 수 있어요.", SharedText.read(app, Uri.parse("content://test.files/1")).error)
        assertFalse(SharedText.allowed(app, Uri.parse("file:///data/data/app.moa.note/databases/moa.db")))
        assertFalse(SharedText.allowed(app, Uri.parse("content://app.moa.note/x")))
        assertFalse(SharedText.allowed(app, Uri.parse("content://app.moa.note.files/x")))
        assertFalse(SharedText.allowed(app, Uri.parse("content://10@app.moa.note.androidx-startup/x")))
        assertTrue(SharedText.allowed(app, Uri.parse("content://test.files/1")))
        val (talk, _) = open(share("content://app.moa.note/x"))
        waitFor { talk.error != null }
        assertNull(talk.text)
    }

    @Test fun candidateGoesOnlyToCalendarAndOnlyOnce() {
        val calendar = Robolectric.setupContentProvider(FakeEvents::class.java, "com.android.calendar")
        shadowOf(app).grantPermissions(*CalendarRepo.PERMISSIONS)
        val candidate = Candidate("내일 3시에 만나요", LocalDate.of(2027, 1, 5), LocalTime.of(15, 0))
        fun add(): DraftViewModel {
            val draft = DraftViewModel(app, SavedStateHandle())
            draft.startEvent(candidate, "통화", LocalDateTime.of(2027, 1, 4, 10, 0))
            assertEquals("만나요", draft.title)
            assertEquals(candidate.date to candidate.time, draft.date to draft.time)
            draft.save(toCalendar = false) // 달력 전용이라 아무 일도 없다
            draft.save(toCalendar = true)
            waitFor { draft.savedId != null }
            return draft
        }
        assertNull(add().notice)
        assertEquals("달력에 이미 있는 일정이에요.", add().notice)
        assertEquals(1, calendar.events.size)
        assertEquals(0L, app.store.totals().first)
    }

    private fun render(now: Long, fit: Int = 4): Pair<List<String>, String> {
        val view = MoaWidget.build(app, now, zone, fit).apply(app, FrameLayout(app))
        fun text(id: Int) = view.findViewById<TextView>(id).takeIf { it.visibility == View.VISIBLE }?.text?.toString()
        val rows = listOfNotNull(text(R.id.widget_row1), text(R.id.widget_row2), text(R.id.widget_row3), text(R.id.widget_row4))
        return rows to text(R.id.widget_empty).orEmpty()
    }

    @Test fun widgetWithAndWithoutPermissionAndHidden() {
        val calendar = Robolectric.setupContentProvider(FakeEvents::class.java, "com.android.calendar")
        val day = LocalDate.of(2027, 1, 5)
        fun at(d: LocalDate, h: Int) = d.atTime(h, 0).atZone(zone).toInstant().toEpochMilli()
        fun utc(d: LocalDate) = d.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        val now = at(day, 12)
        assertTrue("권한" in render(now).second)

        shadowOf(app).grantPermissions(*CalendarRepo.PERMISSIONS)
        assertEquals("오늘·내일 일정이 없어요", render(now).second)

        calendar.events += FakeEvents.Event("지난 회의", at(day, 9), at(day, 10))
        calendar.events += FakeEvents.Event("모레 일", at(day.plusDays(2), 9), at(day.plusDays(2), 10))
        calendar.events += FakeEvents.Event("치과", at(day, 15), at(day, 16))
        calendar.events += FakeEvents.Event("장날", utc(day.plusDays(1)), utc(day.plusDays(2)), allDay = true)
        calendar.events += FakeEvents.Event("어제 종일", utc(day.minusDays(1)), utc(day), allDay = true)
        assertEquals(listOf("오늘 오후 3:00  치과", "내일 하루 종일  장날"), render(now).first)
        assertEquals(1, render(now, fit = 1).first.size)

        app.getSharedPreferences("settings", 0).edit().putBoolean(MoaWidget.HIDE_TITLES, true).commit()
        assertEquals(listOf("오늘 오후 3:00  일정", "내일 하루 종일  일정"), render(now).first)
    }

    @Test fun voiceFilterFallsBack() {
        val store = Store(app, "q.db")
        store.insert(1000, Kind.MEMO, "견적", "메모", "견적 메모")
        fun search(q: String) = Search.run(store, emptyList(), QueryParser.parse(q, LocalDate.now()), zone)
        assertEquals(listOf(Kind.MEMO), search("통화 때 견적").map { it.kind })
        store.insert(2000, Kind.VOICE, "홍길동", "통화", "안녕하세요.\n견적은 삼백이에요.")
        assertEquals(listOf(Kind.VOICE), search("통화 때 견적").map { it.kind })
        assertEquals(2, search("견적").size)
        store.close()
    }

    @Test fun speakingAsksOnceAndFillsTheConfirmScreen() {
        val controller = Robolectric.buildActivity(SpeakActivity::class.java).setup()
        val first = shadowOf(controller.get()).nextStartedActivityForResult
        assertEquals(RecognizerIntent.ACTION_RECOGNIZE_SPEECH, first.intent.action)
        assertEquals("ko-KR", first.intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
        controller.recreate()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(shadowOf(controller.get()).nextStartedActivityForResult)
        shadowOf(controller.get()).receiveResult(
            first.intent,
            Activity.RESULT_OK,
            Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf("내일 3시에 치과")),
        )
        shadowOf(Looper.getMainLooper()).idle()
        val draft = ViewModelProvider(controller.get())[DraftViewModel::class.java]
        assertEquals("내일 3시에 치과" to "말로", draft.text to draft.source)
        assertEquals(LocalDate.now().plusDays(1) to LocalTime.of(15, 0), draft.date to draft.time)
        assertEquals("치과", draft.title)
        assertEquals(0L, app.store.totals().first)
    }

    @Test fun permissionsUnchanged() {
        val info = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
        assertEquals(
            setOf("android.permission.READ_CALENDAR", "android.permission.WRITE_CALENDAR"),
            info.requestedPermissions!!.filter { it.startsWith("android.") }.toSet(),
        )
    }

    @Test fun dataFromVersion02IsKept() {
        val path = app.getDatabasePath("old.db").apply { parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(path, null).use { db ->
            db.execSQL(
                "CREATE TABLE rec(id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL, kind TEXT NOT NULL, " +
                    "title TEXT NOT NULL, source TEXT NOT NULL, body BLOB NOT NULL, codec INTEGER NOT NULL, " +
                    "len INTEGER NOT NULL, ext TEXT, seq INTEGER NOT NULL DEFAULT 0)",
            )
            db.execSQL("CREATE INDEX rec_ts ON rec(ts)")
            db.execSQL("CREATE VIRTUAL TABLE idx USING fts4(content=\"\", t)")
            db.execSQL("CREATE UNIQUE INDEX rec_ext ON rec(ext)")
            db.execSQL("INSERT INTO rec VALUES(1, 5, 'memo', '옛 메모', '메모', CAST('옛 견적' AS BLOB), 0, 10, NULL, 0)")
            db.execSQL("INSERT INTO idx(docid, t) VALUES(1, '견적')")
            db.version = 2
        }
        val store = Store(app, "old.db")
        store.insert(9, Kind.VOICE, "새", "통화", "새 견적")
        assertEquals("옛 견적", store.get(1)!!.body)
        assertEquals(2, store.search(listOf("견적")).size)
        assertNotNull(store.same(9, Kind.VOICE, "새 견적"))
        store.close()
    }
}
