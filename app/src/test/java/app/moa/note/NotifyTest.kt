package app.moa.note

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.Person
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.lifecycle.ViewModelProvider
import app.moa.note.core.QueryParser
import app.moa.note.data.CalendarRepo
import app.moa.note.data.Found
import app.moa.note.data.Kind
import app.moa.note.data.Picks
import app.moa.note.data.Remind
import app.moa.note.data.Search
import app.moa.note.data.Store
import app.moa.note.notify.Alarms
import app.moa.note.notify.Finder
import app.moa.note.notify.Messages
import app.moa.note.widget.MoaWidget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
class NotifyTest {
    private val app = RuntimeEnvironment.getApplication() as App
    private val store get() = app.store
    private val notices get() = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications

    /** 오늘 낮 12시(시험이 자정에 걸리지 않게) */
    private val now = LocalDate.now().atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val tomorrow = LocalDate.now().plusDays(1)

    @Before fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Finder.forget()
        Finder.setOn(app, true, now - 3_600_000)
    }

    private class M(val sender: String?, val text: String, val at: Long)

    private fun chat(vararg messages: M, room: String? = null): Notification {
        val style = Notification.MessagingStyle(Person.Builder().setName("나").setKey("me").build())
        room?.let { style.setConversationTitle(it) }
        for (m in messages) style.addMessage(m.text, m.at, m.sender?.let { Person.Builder().setName(it).build() })
        return Notification.Builder(app, "c").setStyle(style).setCategory(Notification.CATEGORY_MESSAGE).build()
    }

    private fun plain(title: String, text: String, sub: String? = null, big: String? = null, at: Long = now) =
        Notification.Builder(app, "c").setContentTitle(title).setContentText(text).setSubText(sub).setWhen(at).build()
            .also { n -> big?.let { n.extras.putCharSequence(Notification.EXTRA_BIG_TEXT, it) } }

    private fun post(n: Notification, pkg: String = Messages.KAKAO, at: Long = now) = Finder.posted(app, pkg, n, at, at + 1000)

    @Test fun joiningNextMessageKeepsReminderScheduled() {
        post(chat(M("홍길동", "내일 만나요", now)))
        val old = store.pending().single()
        app.store.link(old.rec, 77)
        Alarms.set(app, Remind(old.rec, tomorrow.plusDays(1), LocalTime.of(9, 0), 0))
        post(chat(M("홍길동", "오후 3시에 봐요", now + 60_000)), at = now + 60_000)
        val joined = store.pending().single()
        assertTrue(joined.rec != old.rec)
        assertEquals(1, store.reminds(joined.rec).size)
        assertEquals(listOf(77L), store.links(joined.rec))
        val alarm = shadowOf(app.getSystemService(android.app.AlarmManager::class.java)).scheduledAlarms.single()
        assertEquals(store.reminds(joined.rec).single().id.toString(), shadowOf(alarm.operation).savedIntent.data!!.lastPathSegment)
    }

    @Test fun messagingStyleSavesRecordFindsAppointmentAndNotifiesPrivately() {
        post(chat(M("홍길동", "내일 오후 3시에 만나요", now)))
        val f = store.pending().single()
        assertEquals(tomorrow to LocalTime.of(15, 0), f.date to f.time)
        assertEquals("홍길동" to "카카오톡", f.title to f.source)
        val rec = store.get(f.rec)!!
        assertEquals(Kind.MSG, rec.kind)
        assertEquals(now, rec.ts)
        assertEquals("내일 오후 3시에 만나요", rec.body)
        val n = notices.single()
        assertEquals("약속 같아요 · 내일 오후 3:00", n.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(listOf("달력에 넣기", "아니에요"), n.actions.map { it.title.toString() })
        assertEquals(Notification.VISIBILITY_PRIVATE, n.visibility)
        assertFalse("홍길동" in n.publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
    }

    @Test fun plainAndBigTextAndSmsSource() {
        post(plain("김영희", "내일 2시…", big = "내일 2시에 병원 예약했어요"), Messages.SAMSUNG)
        val f = store.pending().single()
        assertEquals("문자" to "김영희", f.source to f.title)
        assertEquals("내일 2시에 병원 예약했어요", store.get(f.rec)!!.body)
    }

    @Test fun groupChatKeepsRoomName() {
        post(chat(M("철수", "내일 7시에 저녁 먹자", now), room = "동네 모임"))
        post(plain("영수", "모레 1시에 회의해요", sub = "귤 작목반"))
        assertEquals(listOf("동네 모임", "귤 작목반"), store.pending().map { it.title })
        assertEquals("철수: 내일 7시에 저녁 먹자", store.get(store.pending()[0].rec)!!.body)
    }

    @Test fun otherAppsSummariesHiddenCodesAdsAndOwnMessagesAreNeverStored() {
        Finder.prefs(app).edit().putBoolean(Finder.STORE_ALL, true).commit()
        val text = "내일 3시에 만나요"
        post(plain("홍길동", text), "com.example.other")
        post(plain("홍길동", text).apply { flags = flags or Notification.FLAG_GROUP_SUMMARY })
        post(plain("홍길동", text).apply { flags = flags or Notification.FLAG_ONGOING_EVENT })
        post(plain("홍길동", text).apply { category = Notification.CATEGORY_CALL })
        post(plain("홍길동", text).apply { category = "missed_call" })
        post(chat(M(null, "내일 3시에 갈게", now))) // 내가 보낸 말
        for (hidden in listOf(
            "새 메시지", "새 메시지 3개", "새 메시지가 도착했습니다.", "3개의 새 메시지", "내용 숨김", "메시지 내용 숨김", "부재중 전화", "보이스톡 해요", "사진",
            "[Web발신] (광고) 내일 3시까지 방문하면 할인", "내일 마감! 무료수신거부 0801234567",
            "[Web발신] 인증번호 [123456] 를 3분 안에 입력", "Your OTP is 1234, 내일 3시까지",
        )) post(plain("알림", hidden))
        post(plain("카카오톡", text))
        assertEquals(0L, store.totals().first)
        assertTrue(store.pending().isEmpty())
        assertTrue(notices.isEmpty())
    }

    @Test fun turnedOffStoresNothing() {
        val n = chat(M("홍길동", "내일 3시에 만나요", now))
        Finder.setOn(app, false)
        post(n)
        Finder.setOn(app, true, now - 3_600_000)
        Finder.setAppOn(app, Messages.KAKAO, false)
        post(n)
        assertEquals(0L, store.totals().first)
        assertEquals(0L, Finder.prefs(app).getLong(Finder.LAST, 0))
        post(n, Messages.GOOGLE)
        assertEquals(1L, store.totals().first)
    }

    @Test fun defaultIsOffAndOldHistoryIsIgnored() {
        Finder.prefs(app).edit().clear().commit()
        assertFalse(Finder.on(app))
        post(chat(M("홍길동", "내일 3시에 만나요", now)))
        Finder.setOn(app, true, now)
        post(chat(M("홍길동", "내일 4시에 만나요", now - 600_000))) // 켜기 전의 말
        assertEquals(0L, store.totals().first)
    }

    @Test fun nonCandidatesAreNotStoredUnlessAsked() {
        post(chat(M("홍길동", "잘 지내지?", now)))
        assertEquals(0L, store.totals().first)
        assertEquals(now + 1000, Finder.prefs(app).getLong(Finder.LAST, 0))
        Finder.prefs(app).edit().putBoolean(Finder.STORE_ALL, true).commit()
        val n = chat(M("홍길동", "귤 잘 받았어", now + 1))
        post(n)
        post(n)
        Finder.forget()
        post(n)
        assertEquals(1L, store.totals().first)
        assertTrue(store.pending().isEmpty())
        // 첫 화면 최근 목록에는 안 보이고, 찾으면 나온다
        assertTrue(store.recent(chat = false, quiet = true).isEmpty())
        val result = Search.run(store, emptyList(), QueryParser.parse("귤", LocalDate.now()), ZoneId.systemDefault()).single()
        assertTrue(Filter.MESSAGES.accepts(result))
        assertFalse(Filter.NOTES.accepts(result))
    }

    @Test fun repostIsOnceEvenAfterProcessDeathAndMultipleNewMessagesAreAllRead() {
        val first = M("홍길동", "내일 3시에 만나요", now)
        post(chat(first))
        post(chat(first))
        Finder.forget()
        post(chat(first))
        assertEquals(1L, store.totals().first)
        assertEquals(1, notices.size)
        val second = M("홍길동", "모레 5시에 회의", now + 1000)
        val third = M("홍길동", "글피 11시에 방문할게요", now + 2000)
        Finder.forget()
        post(chat(first, second, third))
        assertEquals(3, store.pending().size)
        assertEquals(3L, store.totals().first)
    }

    @Test fun dateAndTimeSplitAcrossMessagesAreJoined() {
        post(chat(M("홍길동", "내일 시간 돼?", now)))
        assertTrue(store.pending().isEmpty())
        post(chat(M("홍길동", "3시에 보자", now + 60_000)))
        val f = store.pending().single()
        assertEquals(tomorrow to LocalTime.of(15, 0), f.date to f.time)
        assertEquals("내일 시간 돼?\n3시에 보자", store.get(f.rec)!!.body)
    }

    @Test fun halfAppointmentIsReplacedByTheFullOne() {
        post(chat(M("홍길동", "내일 만나요", now)))
        assertNull(store.pending().single().time)
        post(chat(M("홍길동", "3시 괜찮아?", now + 60_000)))
        val f = store.pending().single()
        assertEquals(tomorrow to LocalTime.of(15, 0), f.date to f.time)
        assertEquals(1L, store.totals().first)
        assertEquals("내일 만나요\n3시 괜찮아?", store.get(f.rec)!!.body)
        assertEquals(1, notices.size)
    }

    @Test fun otherRoomsAndOldMessagesAreNotJoined() {
        post(chat(M("홍길동", "내일 시간 돼?", now)))
        post(chat(M("김영희", "3시 어때", now + 1000)))
        post(chat(M("홍길동", "3시에 보자", now + 11 * 60_000)), at = now + 11 * 60_000)
        assertTrue(store.pending().none { it.title == "홍길동" && it.date == tomorrow })
    }

    @Test fun inboxStatesAndPastOnesDropOff() {
        post(chat(M("홍길동", "내일 3시에 만나요", now)))
        post(chat(M("김영희", "내일 4시에 만나요", now)))
        val (a, b) = store.pending()
        Alarms.handle(app, Alarms.DISMISS, a.id)
        assertEquals(Found.DISMISSED, store.found(a.id)!!.state)
        assertEquals(listOf(b.id), store.pending().map { it.id })
        assertEquals(1, notices.size)
        assertTrue(store.pending(tomorrow.atTime(17, 0)).isEmpty())
        assertEquals(1, store.pending(tomorrow.atTime(15, 0)).size)
        // 아니에요 한 것은 첫 화면 최근 목록에서도 빠진다
        assertEquals(listOf(b.rec), store.recent(chat = false, quiet = true).map { it.id })
        store.delete(b.rec)
        assertNull(store.found(b.id))
    }

    @Test fun addingOpensConfirmScreenAndMarksAddedOnlyAfterPressing() {
        val calendar = Robolectric.setupContentProvider(FakeEvents::class.java, "com.android.calendar")
        shadowOf(app).grantPermissions(*CalendarRepo.PERMISSIONS)
        post(chat(M("홍길동", "내일 3시에 만나요", now)))
        val f = store.pending().single()
        val intent = Intent(app, MainActivity::class.java).setAction(MainActivity.ACTION_ADD).putExtra("id", f.id)
        val activity = Robolectric.buildActivity(MainActivity::class.java, intent).setup().get()
        val draft = ViewModelProvider(activity)[DraftViewModel::class.java]
        assertTrue(draft.calendarOnly)
        // 시간이 있는 약속은 알림을 눌러 들어와도 같은 선택이 다 있다: 1시간 전이 기본
        assertEquals(Picks(false, true), draft.picks())
        assertEquals(1, draft.alertCount())
        assertEquals("홍길동 · 만나요", draft.title)
        assertEquals(tomorrow to LocalTime.of(15, 0), draft.date to draft.time)
        assertEquals(0, calendar.events.size)
        draft.save(toCalendar = true)
        val deadline = System.currentTimeMillis() + 10_000
        while (draft.savedId == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(1, calendar.events.size)
        assertEquals(Found.ADDED, store.found(f.id)!!.state)
        assertTrue(store.pending().isEmpty())
        assertEquals(1L, store.totals().first) // 기록은 새로 만들지 않는다
        assertEquals(1, store.links(f.rec).size) // 메시지 기록과 일정을 잇는다
    }

    @Test fun exampleGoesThroughTheSamePipelineEvenWhenOff() {
        Finder.setOn(app, false)
        assertTrue(Finder.example(app, now))
        assertFalse(Finder.example(app, now + 1000))
        val f = store.pending().single()
        assertEquals(Finder.TEST, f.source)
        assertEquals(LocalDate.now().plusDays(2), f.date)
        store.delete(f.rec)
        assertTrue(Finder.example(app, now + 2000))
        assertEquals("모레 오후 3시에 사무실에서 만나요", store.get(store.pending().single().rec)!!.body)
    }

    @Test fun widgetShowsPendingCount() {
        fun line(): String? {
            val view = MoaWidget.build(app, now, ZoneId.systemDefault()).apply(app, FrameLayout(app))
            return view.findViewById<TextView>(R.id.widget_found).takeIf { it.visibility == View.VISIBLE }?.text?.toString()
        }
        assertNull(line())
        post(chat(M("홍길동", "내일 3시에 만나요", now)))
        assertEquals("찾은 약속 1건", line())
    }

    @Test fun deletingAllAutoRecordsKeepsTheRest() {
        val model = MainViewModel(app)
        store.insert(1, Kind.MEMO, "메모", "메모", "남길 것")
        post(chat(M("홍길동", "내일 3시에 만나요", now)))
        model.cleanUp(chats = false, auto = true)
        val deadline = System.currentTimeMillis() + 10_000
        while (model.cleaning && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(1L, store.totals().first)
        assertTrue(store.pending().isEmpty())
        assertTrue(notices.isEmpty())
    }

    @Test fun upgradeFromVersion2KeepsEverythingAndAddsTables() {
        val path = app.getDatabasePath("v2.db").apply { parentFile!!.mkdirs() }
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
            db.execSQL("INSERT INTO rec VALUES(2, 6, 'chat', 'GPT', 'GPT', CAST('나: 견적' AS BLOB), 0, 11, 'gpt:c:m', 3)")
            db.execSQL("INSERT INTO idx(docid, t) VALUES(1, '견적')")
            db.execSQL("INSERT INTO idx(docid, t) VALUES(2, '견적')")
            db.version = 2
        }
        val upgraded = Store(app, "v2.db")
        assertEquals("옛 견적", upgraded.get(1)!!.body)
        assertEquals("gpt:c:m" to 3, upgraded.get(2)!!.let { it.ext to it.seq })
        assertEquals(2, upgraded.search(listOf("견적")).size)
        val id = upgraded.addFound(1, tomorrow, null, "견적")
        assertNotNull(upgraded.found(id))
        upgraded.markSeen("x")
        assertTrue(upgraded.seen("x"))
        assertTrue(upgraded.reminds().isEmpty())
        assertEquals(4, upgraded.readableDatabase.version)
        upgraded.close()
    }
}
