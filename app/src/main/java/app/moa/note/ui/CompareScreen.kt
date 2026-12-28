package app.moa.note.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.moa.note.speech.Listen
import app.moa.note.speech.Method
import app.moa.note.speech.Methods
import app.moa.note.speechIntent

/** 같은 문장을 방법마다 말해 보고 결과를 나란히 본다. 결과는 화면에만 있고 저장하지 않는다. */
@Composable
fun CompareScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val methods = remember { Methods.all(context) }
    val results = remember { mutableStateMapOf<String, String>() }
    var active by remember { mutableStateOf<String?>(null) }
    var listen by remember { mutableStateOf<Listen?>(null) }
    var pending by remember { mutableStateOf<String?>(null) }

    fun start(id: String) {
        listen?.stop()
        active = id
        results.remove(id)
        listen = Listen(context, id) { results[id] = it }.also { it.start() }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) pending?.let(::start)
    }
    val window = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { results[Methods.WINDOW] = it }
    }
    DisposableEffect(Unit) { onDispose { listen?.stop() } }
    LifecycleResumeEffect(Unit) { onPauseOrDispose { listen?.paused() } }

    fun press(method: Method) {
        if (method.id == Methods.WINDOW) {
            listen?.stop()
            try {
                window.launch(speechIntent("같은 문장을 말해 주세요"))
            } catch (e: ActivityNotFoundException) {
                results[Methods.WINDOW] = "이 휴대폰에는 음성 창이 없어요."
            }
        } else if (!Listen.granted(context)) {
            pending = method.id
            permission.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            start(method.id)
        }
    }

    Page("인식 비교하기", onBack) {
        Text(
            "방법마다 같은 문장을 말해 보세요.\n예: \"내일 오후 세 시에 선과장에서 만나요\"\n" +
                "결과는 저장하지 않아요. 말하기를 누르면 마이크 허용을 물어볼 수 있어요.",
            style = MaterialTheme.typography.bodyLarge,
        )
        for (m in methods) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(m.label, style = MaterialTheme.typography.titleLarge)
                    if (m.id == Methods.KEYBOARD) {
                        OutlinedTextField(
                            value = results[m.id].orEmpty(),
                            onValueChange = { results[m.id] = it },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text("눌러서 키보드의 마이크로 말하세요") },
                            textStyle = MaterialTheme.typography.titleMedium,
                        )
                        Text(KEYBOARD_HELP, style = MaterialTheme.typography.bodyMedium)
                    } else {
                        val now = listen.takeIf { active == m.id }
                        val text = results[m.id] ?: now?.error ?: now?.partial?.ifEmpty { if (now.listening) "말씀해 주세요" else "준비하는 중…" }
                        text?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
                        BigButton("말하기", { press(m) }, filled = false)
                    }
                }
            }
        }
    }
}
