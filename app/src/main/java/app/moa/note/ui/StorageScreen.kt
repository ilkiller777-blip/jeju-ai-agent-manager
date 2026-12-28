package app.moa.note.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import app.moa.note.notify.MessageListener
import app.moa.note.speech.Methods
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.moa.note.StorageState
import java.util.Locale

fun formatBytes(bytes: Long): String = when {
    bytes >= 1L shl 30 -> String.format(Locale.KOREAN, "%.1f GB", bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> String.format(Locale.KOREAN, "%.1f MB", bytes / (1L shl 20).toDouble())
    else -> String.format(Locale.KOREAN, "%,d KB", (bytes + 1023) / 1024)
}

@Composable
fun StorageScreen(
    state: StorageState,
    onBack: () -> Unit,
    onBench: () -> Unit,
    onCancel: () -> Unit,
    onExport: () -> Unit,
    cleaning: Boolean,
    onImport: () -> Unit,
    hideTitles: Boolean,
    onHideTitles: (Boolean) -> Unit,
    onPin: () -> Unit,
    showCalendarButton: Boolean,
    onAllowCalendar: () -> Unit,
    onPurge: () -> Unit,
    onDeleteChats: () -> Unit,
    onFind: () -> Unit,
    onCompare: () -> Unit,
) {
    var askDelete by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    var choosing by rememberSaveable { mutableStateOf(false) }
    var method by remember { mutableStateOf(Methods.chosenLabel(context)) }
    if (choosing) MethodDialog(Methods.chosen(context), { choosing = false }) {
        choosing = false
        Methods.choose(context, it)
        method = it.label
    }
    Page("저장공간", onBack) {
        if (remember { MessageListener.included(context) }) BigButton("자동으로 찾기 설정", onFind)
        Box("말하기") {
            BigButton("듣는 방법: $method", { choosing = true }, filled = false)
            BigButton("인식 비교하기", onCompare, filled = false)
        }
        Box("홈 화면 위젯") {
            Text("위젯의 일정은 홈 화면을 보는 누구에게나 보여요.", style = MaterialTheme.typography.bodyLarge)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(hideTitles, role = Role.Switch, onValueChange = onHideTitles),
                Arrangement.SpaceBetween,
                Alignment.CenterVertically,
            ) {
                Text("일정 제목 숨기기", style = MaterialTheme.typography.titleMedium)
                Switch(hideTitles, null)
            }
            BigButton("홈 화면에 위젯 놓기", onPin)
            if (showCalendarButton) BigButton("위젯에 일정 보이기 (달력 권한 허용)", onAllowCalendar, filled = false)
        }
        Box("내 기록") {
            Line("기록 수", String.format(Locale.KOREAN, "%,d개", state.records))
            Line("글 원래 크기", formatBytes(state.textBytes))
            Line("실제 차지하는 크기", formatBytes(state.dbBytes))
            Text("실제 크기에는 빨리 찾기 위한 목록이 함께 들어 있어요.", style = MaterialTheme.typography.bodyMedium)
        }
        Box("휴대폰") {
            Line("남은 공간", formatBytes(state.freeBytes))
            Line("전체 공간", formatBytes(state.totalBytes))
        }
        BigButton("내 기록 내보내기", onExport, filled = false)
        Box("정리") {
            Text("지우거나 고친 글의 조각이 파일에 남아 있을 수 있어요. 아래 버튼을 누르면 흔적까지 없애요.", style = MaterialTheme.typography.bodyLarge)
            if (cleaning) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("정리하는 중…", style = MaterialTheme.typography.titleMedium)
            }
            BigButton("지운 글 흔적까지 정리", onPurge, filled = false, enabled = !cleaning)
            if (state.chats > 0) {
                Line("가져온 GPT 질문", String.format(Locale.KOREAN, "%,d개", state.chats))
                BigButton("가져온 GPT 대화 모두 지우기", { askDelete = true }, filled = false, enabled = !cleaning)
            }
        }

        Box("1년치 쌓기 시험") {
            Text(
                "하루 223건씩 1년치를 임시로 만들어 크기와 속도를 재요. 컴퓨터가 지어낸 글이라 결과는 대략적인 값이에요. " +
                    "내 기록은 건드리지 않고, 끝나면 임시 파일을 지워요. 몇 분 걸릴 수 있어요.",
                style = MaterialTheme.typography.bodyLarge,
            )
        }
        val progress = state.progress
        if (progress != null) {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            Text("만드는 중… ${(progress * 100).toInt()}%", style = MaterialTheme.typography.titleMedium)
            BigButton("그만두기", onCancel, filled = false)
        } else {
            BigButton("1년치 쌓기 시험", onBench)
        }
        state.report?.let { r ->
            Box("시험 결과 (지어낸 글, 대략적인 값)") {
                Line("기록 수", String.format(Locale.KOREAN, "%,d개", r.records))
                Line("글 원래 크기", formatBytes(r.textBytes))
                Line("1년 차지하는 크기", formatBytes(r.dbBytes))
                Line("5년 예상 크기", formatBytes(r.dbBytes * 5))
                Line("만드는 데 걸린 시간", String.format(Locale.KOREAN, "%.0f초", r.seconds))
                Line("평균 찾기 시간", String.format(Locale.KOREAN, "%.2f초", r.searchMillis / 1000))
            }
        }
        Text("더 보기(선택)", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleLarge)
        BigButton("GPT 대화 가져오기", onImport, filled = false)
    }
    if (askDelete) DeleteChatsDialog({ askDelete = false }) { askDelete = false; onDeleteChats() }
}

@Composable
private fun DeleteChatsDialog(onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("가져온 GPT 대화를 모두 지울까요?") },
        text = { Text("모아에 가져온 대화만 지워요. GPT 앱의 대화와 내려받은 파일은 그대로예요. 되돌릴 수 없어요.") },
        confirmButton = { TextButton(onConfirm) { Text("모두 지우기") } },
        dismissButton = { TextButton(onDismiss) { Text("취소") } },
    )
}

@Composable
private fun Box(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            content()
        }
    }
}

@Composable
private fun Line(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        Text(value, style = MaterialTheme.typography.titleMedium)
    }
}
