package app.moa.note

import android.content.Intent
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class ScreenFlowTest {
    private val app = RuntimeEnvironment.getApplication() as App

    private fun send(text: String) = Intent(app, ShareActivity::class.java)
        .setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)

    @Test fun homeStartsAndSurvivesRotation() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        activity.recreate()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(activity.get().isFinishing)
    }

    @Test fun shareScreenSurvivesRotationAndNewIntentWithoutSaving() {
        val activity = Robolectric.buildActivity(ShareActivity::class.java, send("내일 3시 회의")).setup()
        activity.recreate()
        activity.newIntent(send("다른 글"))
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(activity.get().isFinishing)
        assertEquals(0L, app.store.totals().first)
    }

    @Test fun pressingSaveTwiceSavesOnce() {
        val draft = DraftViewModel(app, SavedStateHandle())
        draft.startNew("견적 메모", "공유")
        draft.save(toCalendar = false)
        draft.save(toCalendar = false)
        val deadline = System.currentTimeMillis() + 10_000
        while (draft.savedId == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertNotNull(draft.savedId)
        draft.save(toCalendar = false)
        assertEquals(1L, app.store.totals().first)
    }
}
