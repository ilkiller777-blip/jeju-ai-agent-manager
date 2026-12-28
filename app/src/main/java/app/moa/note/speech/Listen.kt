package app.moa.note.speech

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.moa.note.speechIntent

/** 앱 안에서 듣기. 화면이 보이는 동안만 쓰고 [stop]으로 반드시 닫는다. */
class Listen(
    private val context: Context,
    private val method: String = Methods.chosen(context),
    private val onText: (String) -> Unit,
) {
    var listening by mutableStateOf(false)
        private set
    /** null이면 아직 고르는 중 */
    var onDevice by mutableStateOf<Boolean?>(null)
        private set
    var partial by mutableStateOf("")
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var level by mutableFloatStateOf(0f)
        private set
    /** 휴대폰 안에서 듣기용 한국어를 받을 수 있음 */
    var canDownload by mutableStateOf(false)
        private set
    var downloadAsked by mutableStateOf(false)
        private set
    /** 고른 음성 서비스로 듣는 중이면 그 이름 */
    var service by mutableStateOf<String?>(null)
        private set
    /** 고른 음성 서비스를 쓸 수 없어 다른 방법을 골라야 함 */
    var unusable by mutableStateOf(false)
        private set

    private var recognizer: SpeechRecognizer? = null
    private val handler = Handler(Looper.getMainLooper())
    /** 다시 시작하거나 멈춘 뒤에 늦게 오는 답을 버린다 */
    private var turn = 0

    fun start() {
        stop()
        val mine = turn
        partial = ""
        error = null
        onDevice = null
        service = null
        unusable = false
        if (method != Methods.AUTO) return useChosen(mine)
        runCatching {
            if (Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
                val local = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                recognizer = local
                if (Build.VERSION.SDK_INT >= 33) check(local, mine) else listen(local, true, mine)
            } else useDefault(mine)
        }.onFailure { fail("음성 입력을 시작하지 못했어요.") }
    }

    private fun useChosen(mine: Int) {
        val chosen = Methods.services(context).firstOrNull { it.id == method }
        val name = chosen?.label ?: Methods.chosenLabel(context)
        if (chosen == null) return refuse("고른 '$name' 음성 서비스를 찾을 수 없어요.")
        runCatching {
            val created = SpeechRecognizer.createSpeechRecognizer(context, chosen.component)
            recognizer = created
            listen(created, false, mine)
            service = chosen.label
        }.onFailure { refuse("'$name' 음성 서비스에 연결하지 못했어요.") }
    }

    private fun refuse(text: String) {
        fail("$text 다른 방법을 골라 주세요.")
        unusable = true
    }

    /** 휴대폰 안 인식기가 한국어를 할 수 있는지 물어본다. */
    private fun check(local: SpeechRecognizer, mine: Int) {
        if (Build.VERSION.SDK_INT < 33) return
        var answered = false
        fun answer(block: () -> Unit) {
            if (answered || mine != turn) return
            answered = true
            block()
        }
        // 답이 없는 휴대폰이 있어 잠시만 기다린다
        handler.postDelayed({ answer { useDefault(mine) } }, 2_000)
        local.checkRecognitionSupport(
            intent(),
            context.mainExecutor,
            object : RecognitionSupportCallback {
                override fun onSupportResult(support: RecognitionSupport) = answer {
                    fun korean(list: List<String>) = list.any { it.startsWith("ko") }
                    if (korean(support.installedOnDeviceLanguages)) listen(local, true, mine)
                    else {
                        canDownload = korean(support.supportedOnDeviceLanguages) || korean(support.pendingOnDeviceLanguages)
                        useDefault(mine)
                    }
                }

                override fun onError(error: Int) = answer { useDefault(mine) }
            },
        )
    }

    private fun useDefault(mine: Int) {
        if (mine != turn) return
        recognizer?.destroy()
        recognizer = null
        if (!SpeechRecognizer.isRecognitionAvailable(context)) return fail("이 휴대폰에서는 앱 안에서 들을 수 없어요.")
        val created = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = created
        listen(created, false, mine)
    }

    private fun listen(on: SpeechRecognizer, local: Boolean, mine: Int) {
        onDevice = local
        listening = true
        var answered = false
        on.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                answered = true
            }
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) {
                level = (rmsdB / 10f).coerceIn(0f, 1f)
            }
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit

            override fun onPartialResults(partialResults: Bundle?) {
                answered = true
                if (mine == turn) first(partialResults)?.let { partial = it }
            }

            override fun onResults(results: Bundle?) {
                answered = true
                if (mine != turn) return
                val text = first(results) ?: partial
                if (text.isBlank()) return fail(message(SpeechRecognizer.ERROR_NO_MATCH))
                stop()
                onText(text)
            }

            override fun onError(code: Int) {
                answered = true
                if (mine != turn) return
                // 5 앱 쪽 오류(연결 실패), 9 권한, 12·13 언어: 고른 서비스는 이 앱에서 쓸 수 없는 것
                if (method != Methods.AUTO && code in listOf(5, 9, 12, 13)) {
                    return refuse("'${service ?: Methods.chosenLabel(context)}' 음성 서비스를 여기서 쓸 수 없어요(${reason(code)}).")
                }
                // 12, 13: 그 언어를 못 함. 휴대폰 안에서 못 들으면 기본 음성 서비스로
                if (local && (code == 12 || code == 13)) runCatching { useDefault(mine) }.onFailure { fail(message(code)) }
                else fail(message(code))
            }
        })
        on.startListening(intent())
        // 연결이 안 되면 아무 말도 없는 서비스가 있다
        if (method != Methods.AUTO) handler.postDelayed({
            if (mine == turn && !answered) refuse("'${Methods.chosenLabel(context)}' 음성 서비스가 응답하지 않아요.")
        }, 5_000)
    }

    private fun reason(code: Int) = when (code) {
        9 -> "권한 문제"
        12, 13 -> "한국어를 못 함"
        else -> "연결 실패"
    }

    private fun intent(): Intent = speechIntent("")
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)

    private fun first(results: Bundle?) =
        results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }

    /** 사용자가 누를 때만 받는다. */
    fun download() {
        if (Build.VERSION.SDK_INT < 33) return
        runCatching {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context).apply {
                triggerModelDownload(intent())
                // 요청이 전달될 시간을 주고 닫는다
                handler.postDelayed({ destroy() }, 2_000)
            }
            downloadAsked = true
        }
    }

    private fun fail(text: String) {
        stop()
        error = text
    }

    fun stop() {
        turn++
        listening = false
        level = 0f
        recognizer?.let { runCatching { it.cancel(); it.destroy() } }
        recognizer = null
    }

    fun paused() {
        if (!listening) return
        fail("듣기를 멈췄어요. '다시'를 눌러 주세요.")
    }

    companion object {
        fun message(code: Int) = when (code) {
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "잘 못 들었어요. '다시'를 누르고 말해 주세요."
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "음성 서비스가 바빠요. 잠시 뒤 '다시'를 눌러 주세요."
            // 4 서버, 11 서버 끊김
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER, 11 ->
                "인터넷 연결 문제로 듣지 못했어요."
            SpeechRecognizer.ERROR_AUDIO -> "마이크를 쓸 수 없어요. 다른 앱이 쓰고 있는지 확인해 주세요."
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "마이크 권한이 없어요."
            else -> "듣지 못했어요. '다시'를 눌러 주세요."
        }

        const val REFUSED = "micRefused"

        fun granted(context: Context) =
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        /** 앱 안 화면 대신 휴대폰의 기본 음성 창을 쓸 때. */
        fun useSystemWindow(context: Context): Boolean {
            val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
            val method = Methods.chosen(context)
            if (method == Methods.WINDOW) return true
            if (method == Methods.KEYBOARD) return false
            if (!granted(context) && prefs.getBoolean(REFUSED, false)) return true
            if (method != Methods.AUTO) return false
            val local = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
            return !local && !SpeechRecognizer.isRecognitionAvailable(context)
        }
    }
}
