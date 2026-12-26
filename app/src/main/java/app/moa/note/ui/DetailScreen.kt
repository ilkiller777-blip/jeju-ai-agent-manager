package app.moa.note.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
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
import app.moa.note.DetailState
import app.moa.note.data.Rec

@Composable
fun DetailScreen(state: DetailState?, onBack: () -> Unit, onDelete: () -> Unit, onEdit: (Rec) -> Unit, onOpen: (Long) -> Unit) {
    var askDelete by rememberSaveable { mutableStateOf(false) }
    Page("기록", onBack) {
        val rec = state?.rec ?: return@Page
        Text(
            "${formatDate(rec.ts.toDate())} ${formatTime(rec.ts.toTime())} · ${rec.source}",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(rec.title, style = MaterialTheme.typography.headlineSmall)
        SelectionContainer { Text(rec.body, style = MaterialTheme.typography.bodyLarge) }
        BigButton("고치기", { onEdit(rec) })
        BigButton("지우기", { askDelete = true }, filled = false)
        if (state.related.isNotEmpty()) {
            Text("관련 기록", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleLarge)
            for (other in state.related) {
                Card(Modifier.fillMaxWidth().clickable { onOpen(other.id) }) {
                    Column(Modifier.padding(16.dp)) {
                        Text(formatDate(other.ts.toDate()), style = MaterialTheme.typography.labelLarge)
                        Text(other.title, style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
    }
    if (askDelete) {
        AlertDialog(
            onDismissRequest = { askDelete = false },
            title = { Text("이 기록을 지울까요?") },
            text = { Text("지우면 되돌릴 수 없어요. 달력에 넣은 일정은 달력에 그대로 남아요.") },
            confirmButton = { TextButton({ askDelete = false; onDelete() }) { Text("지우기") } },
            dismissButton = { TextButton({ askDelete = false }) { Text("취소") } },
        )
    }
}
