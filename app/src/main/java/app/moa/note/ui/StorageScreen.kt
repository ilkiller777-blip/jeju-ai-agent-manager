package app.moa.note.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
    onPurge: () -> Unit,
    onDeleteChats: () -> Unit,
) {
    var askDelete by rememberSaveable { mutableStateOf(false) }
    Page("저장공간", onBack) {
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
        BigButton("GPT 대화 가져오기", onImport, filled = false)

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
