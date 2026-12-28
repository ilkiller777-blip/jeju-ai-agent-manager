package app.moa.note

import android.Manifest
import android.content.ComponentName
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.ServiceInfo
import android.provider.Settings
import android.os.Bundle
import android.os.Looper
import android.speech.RecognitionSupport
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.lifecycle.ViewModelProvider
import app.moa.note.speech.Listen
import app.moa.note.speech.Method
import app.moa.note.speech.Methods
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
import org.robolectric.shadows.ShadowSpeechRecognizer
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
class VoiceTest {
    private val app = RuntimeEnvironment.getApplication() as App
    private val heard = mutableListOf<String>()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun words(text: String) =
        Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text)) }

    private fun installService() {
        val name = ComponentName("com.example.voice", "com.example.voice.Service")
        shadowOf(app.packageManager).addServiceIfNotPresent(name)
        shadowOf(app.packageManager).addIntentFilterForService(name, IntentFilter("android.speech.RecognitionService"))
    }

    private fun latest() = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())

    @Before fun setUp() {
        ShadowSpeechRecognizer.reset()
        installService()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
    }

    private fun start(): Listen = Listen(app) { heard += it }.also {
        it.start()
        idle()
    }

    @Test fun defaultRecogniserPartialAndResult() {
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(false)
        val listen = start()
        assertEquals(false, listen.onDevice)
        val intent = latest().lastRecognizerIntent
        assertTrue(intent.getBooleanExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false))
        assertEquals("ko-KR", intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE))
        latest().triggerOnPartialResults(words("내일 3시"))
        idle()
        assertEquals("내일 3시", listen.partial)
        latest().triggerOnResults(words("내일 3시에 치과"))
        idle()
        assertEquals(listOf("내일 3시에 치과"), heard)
        assertFalse(listen.listening)
        assertTrue(latest().isDestroyed)
    }

    @Test fun errorsAreExplainedAndPauseStops() {
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(false)
        val listen = start()
        latest().triggerOnError(SpeechRecognizer.ERROR_NO_MATCH)
        idle()
        assertEquals("잘 못 들었어요. '다시'를 누르고 말해 주세요.", listen.error)
        assertTrue("바빠" in Listen.message(SpeechRecognizer.ERROR_RECOGNIZER_BUSY))
        assertTrue("인터넷" in Listen.message(SpeechRecognizer.ERROR_NETWORK))
        listen.start()
        idle()
        assertNull(listen.error)
        listen.paused()
        assertFalse(listen.listening)
        assertTrue(latest().isDestroyed)
        assertTrue(heard.isEmpty())
    }

    @Test fun onDeviceWhenKoreanIsInstalled() {
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
        val listen = start()
        assertNull(listen.onDevice)
        latest().triggerSupportResult(RecognitionSupport.Builder().addInstalledOnDeviceLanguage("ko-KR").build())
        idle()
        assertEquals(true, listen.onDevice)
        // 언어를 못 한다고 하면 기본 음성 서비스로
        latest().triggerOnError(12)
        idle()
        assertEquals(false, listen.onDevice)
        assertNull(listen.error)
    }

    @Test fun downloadableKoreanUsesDefaultAndDownloadsOnlyOnPress() {
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
        val listen = start()
        val local = latest()
        local.triggerSupportResult(RecognitionSupport.Builder().addSupportedOnDeviceLanguage("ko-KR").build())
        idle()
        assertEquals(false, listen.onDevice)
        assertTrue(listen.canDownload)
        assertFalse(listen.downloadAsked)
        assertNull(local.latestModelDownloadIntent)
        listen.download()
        idle()
        assertNotNull(latest().latestModelDownloadIntent)
        assertTrue(listen.downloadAsked)
    }

    @Test fun noAnswerToSupportCheckFallsBack() {
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
        val listen = start()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        assertEquals(false, listen.onDevice)
    }

    @Test fun whenToUseTheSystemWindow() {
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(false)
        val prefs = app.getSharedPreferences("settings", 0)
        assertFalse(Listen.useSystemWindow(app))
        Methods.choose(app, Method(Methods.WINDOW, "창"))
        assertTrue(Listen.useSystemWindow(app))
        prefs.edit().clear().putBoolean(Listen.REFUSED, true).commit()
        assertFalse(Listen.useSystemWindow(app)) // 나중에 설정에서 허용한 경우
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        assertTrue(Listen.useSystemWindow(app))
        val activity = Robolectric.buildActivity(SpeakActivity::class.java).setup().get()
        assertEquals(RecognizerIntent.ACTION_RECOGNIZE_SPEECH, shadowOf(activity).nextStartedActivityForResult.intent.action)
        assertFalse(ViewModelProvider(activity)[DraftViewModel::class.java].started)
    }

    @Test fun inAppScreenDoesNotOpenTheSystemWindowOrAskBeforeExplaining() {
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(false)
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val activity = Robolectric.buildActivity(SpeakActivity::class.java).setup().get()
        idle()
        assertNull(shadowOf(activity).nextStartedActivityForResult)
        assertNull(shadowOf(activity).lastRequestedPermission)
        assertNull(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
    }

    private fun addService(pkg: String, cls: String, label: String, exported: Boolean = true, permission: String? = null) {
        val info = ServiceInfo().also {
            it.packageName = pkg
            it.name = "$pkg.$cls"
            it.exported = exported
            it.permission = permission
            it.applicationInfo = ApplicationInfo().also { a -> a.packageName = pkg; a.nonLocalizedLabel = label }
        }
        shadowOf(app.packageManager).addOrUpdateService(info)
        shadowOf(app.packageManager).addIntentFilterForService(ComponentName(pkg, info.name), IntentFilter("android.speech.RecognitionService"))
    }

    private fun only() {
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(false)
        addService("com.zeta.voice", "S", "가나 음성")
        addService("com.samsung.test.voice", "S", "하하 음성")
        addService("com.hidden", "S", "숨김", exported = false)
        addService("com.locked", "S", "잠김", permission = "com.locked.USE")
    }

    private fun pick(label: String): Listen {
        Methods.choose(app, Methods.services(app).single { it.label == label })
        return start()
    }

    @Test fun servicesAreListedSamsungFirstAndUnusableOnesSkipped() {
        only()
        val labels = Methods.services(app).map { it.label }
        assertEquals("하하 음성", labels.first())
        assertTrue("가나 음성" in labels)
        assertFalse("숨김" in labels || "잠김" in labels)
        assertEquals(listOf(Methods.KEYBOARD, Methods.WINDOW), Methods.all(app).takeLast(2).map { it.id })
    }

    @Test fun chosenServiceIsRememberedAndUsed() {
        only()
        val listen = pick("하하 음성")
        assertEquals("하하 음성", listen.service)
        assertEquals("com.samsung.test.voice/.S", ComponentName.unflattenFromString(Methods.chosen(app))!!.flattenToShortString())
        assertFalse(Listen.useSystemWindow(app))
        latest().triggerOnResults(words("치과"))
        idle()
        assertEquals(listOf("치과"), heard)
    }

    @Test fun chosenServiceErrorsOfferOtherMethods() {
        only()
        for (code in listOf(SpeechRecognizer.ERROR_CLIENT, SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS, 12, 13)) {
            val listen = pick("하하 음성")
            latest().triggerOnError(code)
            idle()
            assertTrue(listen.unusable)
            assertTrue("다른 방법" in listen.error!!)
        }
        val listen = pick("하하 음성")
        latest().triggerOnError(SpeechRecognizer.ERROR_NO_MATCH)
        idle()
        assertFalse(listen.unusable)
    }

    @Test fun silentOrVanishedServiceIsReported() {
        only()
        val silent = pick("가나 음성")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        assertTrue(silent.unusable)
        shadowOf(app.packageManager).removeService(ComponentName("com.zeta.voice", "com.zeta.voice.S"))
        val gone = start()
        assertTrue(gone.unusable)
        assertTrue("가나 음성" in gone.error!!)
    }

    @Test fun keyboardNeedsNoMicAndKnowsWhichKeyboard() {
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        app.getSharedPreferences("settings", 0).edit().putBoolean(Listen.REFUSED, true).commit()
        Methods.choose(app, Method(Methods.KEYBOARD, "키보드"))
        assertFalse(Listen.useSystemWindow(app))
        val activity = Robolectric.buildActivity(SpeakActivity::class.java).setup().get()
        idle()
        assertNull(shadowOf(activity).nextStartedActivityForResult)
        assertNull(shadowOf(activity).lastRequestedPermission)
        fun keyboard(id: String) = Settings.Secure.putString(app.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD, id)
        keyboard("com.samsung.android.honeyboard/.service.HoneyBoardService")
        assertTrue(Methods.samsungKeyboard(app))
        keyboard("com.google.android.inputmethod.latin/.LatinIME")
        assertFalse(Methods.samsungKeyboard(app))
    }
}
