package app.moa.note.ui

import android.Manifest
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.moa.note.data.Found
import app.moa.note.notify.Finder
import app.moa.note.notify.MessageListener
import app.moa.note.notify.Messages
import app.moa.note.notify.Notices

@Composable
fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(checked, role = Role.Switch, onValueChange = onChange),
        Arrangement.SpaceBetween,
        Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f).padding(end = 12.dp), style = MaterialTheme.typography.titleMedium)
        Switch(checked, null)
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            content()
        }
    }
}

private fun Context.openSettings(vararg intents: Intent) {
    for (intent in intents) {
        try {
            startActivity(intent)
            return
        } catch (e: ActivityNotFoundException) {
            // 다음 화면을 시도
        } catch (e: SecurityException) {
        }
    }
    Toast.makeText(this, "휴대폰 설정에서 직접 열어 주세요.", Toast.LENGTH_LONG).show()
}

private fun accessIntents(context: Context): Array<Intent> {
    val list = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
    if (Build.VERSION.SDK_INT < 30) return arrayOf(list)
    val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
        Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
        ComponentName(context, MessageListener::class.java).flattenToString(),
    )
    return arrayOf(detail, list)
}

/** "자동으로 찾기" 설정. 켜기 전에 무엇을 읽는지 먼저 알린다. */
@Composable
fun FindScreen(onBack: () -> Unit, onDeleteAll: () -> Unit, cleaning: Boolean) {
    val context = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        version++ // 설정 화면에서 돌아오면 상태를 다시 읽는다
        onPauseOrDispose {}
    }
    var askOn by rememberSaveable { mutableStateOf(false) }
    var askDelete by rememberSaveable { mutableStateOf(false) }
    var tried by rememberSaveable { mutableStateOf<String?>(null) }

    val state = remember(version) {
        object {
            val prefs = Finder.prefs(context)
            val on = Finder.on(context)
            val storeAll = prefs.getBoolean(Finder.STORE_ALL, false)
            val granted = context.getSystemService(NotificationManager::class.java)
                .isNotificationListenerAccessGranted(ComponentName(context, MessageListener::class.java))
            val connected = MessageListener.connected
            val last = prefs.getLong(Finder.LAST, 0)
            val notices = Notices.allowed(context)
        }
    }
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        version++
        if (!state.granted) context.openSettings(*accessIntents(context))
    }

    Page("자동으로 찾기", onBack) {
        Section("무엇을 하나요") {
            Text(
                "카카오톡·문자 알림에 보이는 받은 글에서 약속처럼 보이는 말을 찾아 알려 드려요. " +
                    "확인 버튼을 누르기 전에는 달력에 넣지 않아요.\n\n" +
                    "• 읽는 것: 아래에서 켠 앱의 알림 글(보낸 사람, 내용, 받은 시각)\n" +
                    "• 모든 글은 휴대폰 안에만 있어요. 모아에는 인터넷 권한이 없어요.\n" +
                    "• 약속이 보이는 글만 저장해요. 광고와 인증번호는 저장하지 않아요.\n" +
                    "• 알림에 뜨지 않는 것은 놓쳐요: 알림을 끈 대화방, 내가 보낸 말, 내용을 숨긴 알림.\n" +
                    "• 낱말 규칙으로 찾기 때문에 틀리거나 빠질 수 있어요.",
                style = MaterialTheme.typography.bodyLarge,
            )
            SwitchRow("자동으로 찾기", state.on) { on ->
                if (on) askOn = true else {
                    Finder.setOn(context, false)
                    version++
                }
            }
            for ((pkg, name) in Messages.APPS) {
                SwitchRow(name, Finder.appOn(context, pkg).also { version }) {
                    Finder.setAppOn(context, pkg, it)
                    version++
                }
            }
            SwitchRow("받은 메시지 모두 저장(찾기용)", state.storeAll) {
                state.prefs.edit().putBoolean(Finder.STORE_ALL, it).apply()
                version++
            }
            Text("켜면 약속이 없는 글도 저장해 나중에 찾을 수 있어요(광고·인증번호 제외).", style = MaterialTheme.typography.bodyMedium)
        }
        Section("지금 상태") {
            Text("자동으로 찾기: ${if (state.on) "켜짐" else "꺼짐"}", style = MaterialTheme.typography.titleMedium)
            Text("알림 접근: ${if (state.granted) "허용됨" else "아직 허용 안 함"}", style = MaterialTheme.typography.titleMedium)
            Text("연결: ${if (state.connected) "연결됨" else "연결 안 됨"}", style = MaterialTheme.typography.titleMedium)
            Text(
                "마지막으로 받은 때: " + if (state.last == 0L) "아직 없음" else "${formatDate(state.last.toDate())} ${formatTime(state.last.toTime())}",
                style = MaterialTheme.typography.titleMedium,
            )
            Text("약속 알림 띄우기: ${if (state.notices) "가능" else "꺼져 있음(첫 화면에는 모여요)"}", style = MaterialTheme.typography.titleMedium)
            BigButton("알림 접근 설정 열기", { context.openSettings(*accessIntents(context)) })
        }
        Section("설정에서 켤 수 없을 때") {
            Text(
                "\"제한된 설정\"이라며 막히면(안드로이드 13 이상, 파일로 설치한 앱):\n" +
                    "1. 아래 '앱 정보 열기'\n2. 오른쪽 위 점 세 개\n3. \"제한된 설정 허용\"\n4. 다시 '알림 접근 설정 열기'",
                style = MaterialTheme.typography.bodyLarge,
            )
            BigButton(
                "앱 정보 열기",
                {
                    context.openSettings(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                    )
                },
                filled = false,
            )
        }
        BigButton(
            "예시로 시험하기",
            {
                tried = if (Finder.example(context)) "지어낸 글로 약속 1건을 만들었어요. 첫 화면에서 확인하고 지울 수 있어요."
                else "시험용 약속이 이미 있어요. 첫 화면을 확인해 주세요."
            },
            filled = false,
        )
        tried?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
        BigButton("자동으로 찾은 기록 모두 지우기", { askDelete = true }, filled = false, enabled = !cleaning)
    }

    if (askOn) {
        AlertDialog(
            onDismissRequest = { askOn = false },
            title = { Text("자동으로 찾기를 켤까요?") },
            text = {
                Text(
                    "켜 둔 메시지 앱의 알림 글을 휴대폰 안에서 읽어요. 휴대폰 설정에서 '알림 접근'도 허용해야 해요. " +
                        "약속을 알려 드리도록 '알림 보내기' 허용도 물어봐요(거절해도 첫 화면에는 모여요).",
                )
            },
            confirmButton = {
                TextButton({
                    askOn = false
                    Finder.setOn(context, true)
                    version++
                    if (Build.VERSION.SDK_INT >= 33 && !state.notices) notify.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else if (!state.granted) context.openSettings(*accessIntents(context))
                }) { Text("켜기") }
            },
            dismissButton = { TextButton({ askOn = false }) { Text("취소") } },
        )
    }
    if (askDelete) {
        AlertDialog(
            onDismissRequest = { askDelete = false },
            title = { Text("자동으로 찾은 기록을 모두 지울까요?") },
            text = { Text("알림에서 저장한 글과 찾은 약속을 지워요. 달력에 넣은 일정은 남아요. 되돌릴 수 없어요.") },
            confirmButton = { TextButton({ askDelete = false; onDeleteAll() }) { Text("모두 지우기") } },
            dismissButton = { TextButton({ askDelete = false }) { Text("취소") } },
        )
    }
}

/** 첫 화면의 "찾은 약속". */
@Composable
fun FoundCard(
    items: List<Found>,
    expanded: Boolean,
    onExpand: () -> Unit,
    onAdd: (Found) -> Unit,
    onDismiss: (Found) -> Unit,
    onOpen: (Found) -> Unit,
) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("찾은 약속 ${items.size}건", style = MaterialTheme.typography.titleLarge)
            for (f in if (expanded) items else items.take(2)) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(Notices.whenText(f.date, f.time), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                        Text("${f.title} · ${f.source}", style = MaterialTheme.typography.labelLarge)
                        Text(f.sentence, style = MaterialTheme.typography.bodyLarge, maxLines = 3)
                        BigButton("달력에 넣기", { onAdd(f) })
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            BigButton("아니에요", { onDismiss(f) }, Modifier.weight(1f), filled = false)
                            BigButton("열기", { onOpen(f) }, Modifier.weight(1f), filled = false)
                        }
                    }
                }
            }
            if (!expanded && items.size > 2) BigButton("모두 보기", onExpand, filled = false)
        }
    }
}
