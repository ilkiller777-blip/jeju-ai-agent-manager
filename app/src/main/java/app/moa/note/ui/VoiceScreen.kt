package app.moa.note.ui

import android.Manifest
import android.content.Context
import android.provider.Settings
import app.moa.note.speech.Method
import app.moa.note.speech.Methods
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.moa.note.R
import app.moa.note.speech.Listen

/**
 * 앱 안의 말하기 화면. 마이크를 처음 쓰면 먼저 설명하고 허락을 받는다. 거절하면 [onSystemWindow].
 */
@Composable
fun VoiceScreen(
    prompt: String,
    onText: (String) -> Unit,
    onType: () -> Unit,
    onCancel: () -> Unit,
    onSystemWindow: () -> Unit,
) {
    val context = LocalContext.current
    var method by remember { mutableStateOf(Methods.chosen(context)) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    val choose: (Method) -> Unit = {
        choosing = false
        Methods.choose(context, it)
        if (it.id == Methods.WINDOW) onSystemWindow() else method = it.id
    }
    BackHandler { onCancel() }
    if (choosing) MethodDialog(method, { choosing = false }, choose)
    if (method == Methods.KEYBOARD) {
        KeyboardSpeak(prompt, onText, onType, onCancel) { choosing = true }
        return
    }
    var allowed by remember { mutableStateOf(Listen.granted(context)) }
    val listen = remember(method) { Listen(context, method, onText) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        allowed = granted
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putBoolean(Listen.REFUSED, !granted).apply()
        if (!granted) onSystemWindow()
    }
    DisposableEffect(listen) { onDispose { listen.stop() } }
    // 화면이 보일 때만 듣는다
    var started by remember(listen) { mutableStateOf(false) }
    LifecycleResumeEffect(allowed, listen) {
        if (allowed && !started) {
            started = true
            listen.start()
        }
        onPauseOrDispose { listen.paused() }
    }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            fun Modifier.wide() = fillMaxWidth()
            Text(prompt, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            Mic(listen.listening, listen.level)
            if (!allowed) {
                Text(
                    "말씀하신 것을 글로 바꾸려면 마이크 허용이 필요해요.\n이 화면이 보이는 동안만 듣고, 소리는 저장하지 않아요.",
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                )
                BigButton("마이크 허용하기", { ask.launch(Manifest.permission.RECORD_AUDIO) }, Modifier.wide())
                BigButton("휴대폰 음성 창 쓰기", onSystemWindow, Modifier.wide(), filled = false)
                TextButton({ choosing = true }, Modifier.heightIn(min = 48.dp)) { Text("듣는 방법 바꾸기") }
            } else {
                val error = listen.error
                Text(
                    error ?: listen.partial.ifEmpty { if (listen.listening) "말씀해 주세요" else "준비하는 중…" },
                    style = MaterialTheme.typography.headlineSmall,
                    color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                listen.onDevice?.let {
                    val name = listen.service
                    Text(
                        if (name != null) "'$name' 음성 서비스로 듣는 중(인터넷을 쓸 수 있어요)"
                        else if (it) "휴대폰 안에서 듣는 중" else "휴대폰의 음성 서비스를 쓰는 중(인터넷을 쓸 수 있어요)",
                        style = MaterialTheme.typography.bodyLarge,
                        textAlign = TextAlign.Center,
                    )
                }
                if (listen.canDownload) {
                    if (listen.downloadAsked) Text("한국어 받기를 요청했어요. 다 받은 뒤부터 휴대폰 안에서 들어요.", textAlign = TextAlign.Center)
                    else BigButton("휴대폰 안에서 듣기용 한국어 받기", listen::download, Modifier.wide(), filled = false)
                }
                if (listen.unusable) BigButton("다른 방법 고르기", { choosing = true }, Modifier.wide())
                else TextButton({ listen.paused(); choosing = true }, Modifier.heightIn(min = 48.dp)) { Text("듣는 방법 바꾸기") }
                if (error != null) BigButton("휴대폰 음성 창 쓰기", { listen.stop(); onSystemWindow() }, Modifier.wide(), filled = false)
                BigButton("다시", listen::start, Modifier.wide())
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BigButton("취소", { listen.stop(); onCancel() }, Modifier.weight(1f), filled = false)
                BigButton("글자로 쓰기", { listen.stop(); onType() }, Modifier.weight(1f), filled = false)
            }
        }
    }
}

@Composable
fun MethodDialog(current: String, onDismiss: () -> Unit, onChoose: (Method) -> Unit) {
    val context = LocalContext.current
    val methods = remember { Methods.all(context) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("듣는 방법") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (m in methods) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp)
                            .selectable(m.id == current, role = Role.RadioButton) { onChoose(m) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(m.id == current, null)
                        Text(m.label, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("닫기") } },
    )
}

const val KEYBOARD_HELP = "삼성 키보드의 음성 입력 고르기: 설정 → 일반 → 삼성 키보드 설정 → 음성 입력 → 삼성 음성 입력\n(메뉴 이름은 다를 수 있어요)"

/** 키보드의 마이크로 말하기. 마이크 권한이 필요 없고, 이 칸에 들어온 글만 쓴다. */
@Composable
private fun KeyboardSpeak(prompt: String, onText: (String) -> Unit, onType: () -> Unit, onCancel: () -> Unit, onChange: () -> Unit) {
    val context = LocalContext.current
    var text by rememberSaveable { mutableStateOf("") }
    var samsung by remember { mutableStateOf(Methods.samsungKeyboard(context)) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LifecycleResumeEffect(Unit) {
        samsung = Methods.samsungKeyboard(context)
        onPauseOrDispose {}
    }
    LaunchedEffect(Unit) {
        focus.requestFocus()
        keyboard?.show()
    }
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(prompt, style = MaterialTheme.typography.headlineSmall)
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                placeholder = { Text("키보드의 마이크를 누르고 말하세요", style = MaterialTheme.typography.titleMedium) },
                textStyle = MaterialTheme.typography.headlineSmall,
                minLines = 3,
                maxLines = 6,
            )
            BigButton("다 말했어요", { keyboard?.hide(); onText(text.trim()) }, enabled = text.isNotBlank())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BigButton("취소", onCancel, Modifier.weight(1f), filled = false)
                BigButton("글자로 쓰기", onType, Modifier.weight(1f), filled = false)
            }
            TextButton(onChange, Modifier.heightIn(min = 48.dp)) { Text("듣는 방법 바꾸기") }
            if (!samsung) Text("지금 키보드는 삼성 키보드가 아니에요. 지금 쓰는 키보드의 음성 입력을 써요.", style = MaterialTheme.typography.bodyLarge)
            Text(KEYBOARD_HELP, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** 큰 마이크. 듣는 동안 둘레가 커졌다 작아진다. 애니메이션을 끈 휴대폰에서는 움직이지 않는다. */
@Composable
private fun Mic(listening: Boolean, level: Float) {
    val context = LocalContext.current
    val still = remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
    Box(Modifier.size(160.dp), contentAlignment = Alignment.Center) {
        if (listening) {
            val scale = if (still) 1f else {
                val pulse by rememberInfiniteTransition(label = "mic").animateFloat(
                    0.8f, 0.95f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "pulse",
                )
                pulse + level * 0.05f
            }
            Box(
                Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale }
                    .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
            )
        }
        Box(Modifier.size(104.dp).background(MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
            Icon(
                painterResource(R.drawable.ic_mic),
                contentDescription = if (listening) "듣는 중" else "마이크",
                Modifier.size(56.dp),
                tint = MaterialTheme.colorScheme.onPrimary,
            )
        }
    }
}
