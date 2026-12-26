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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.moa.note.DetailState
import app.moa.note.data.Kind
import app.moa.note.data.Rec
import app.moa.note.data.Result
import app.moa.note.data.Search

/** 아주 긴 글은 이만큼씩 펼친다. */
private const val PAGE = 20_000

@Composable
fun DetailScreen(
    state: DetailState?,
    onBack: () -> Unit,
    onDelete: () -> Unit,
    onEdit: (Rec) -> Unit,
    onOpen: (Result) -> Unit,
    onHandoff: (List<Result>) -> Unit,
) {
    var askDelete by rememberSaveable { mutableStateOf(false) }
    var pages by rememberSaveable { mutableIntStateOf(1) }
    Page("기록", onBack) {
        val rec = state?.rec ?: return@Page
        val chat = rec.kind == Kind.CHAT
        Text(
            "${formatDate(rec.ts.toDate())} ${formatTime(rec.ts.toTime())} · ${rec.source}",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(rec.title, style = MaterialTheme.typography.headlineSmall)
        var start = 0
        var shown = 0
        SelectionContainer {
            Column {
                while (start < rec.body.length && shown < pages) {
                    var end = minOf(start + PAGE, rec.body.length)
                    if (end < rec.body.length && Character.isHighSurrogate(rec.body[end - 1])) end--
                    Text(rec.body.substring(start, end), style = MaterialTheme.typography.bodyLarge)
                    start = end
                    shown++
                }
            }
        }
        if (start < rec.body.length) BigButton("이어서 보기", { pages++ }, filled = false)
        BigButton(
            "GPT에게 넘기기",
            {
                val others = listOfNotNull(state.previous, state.next).map { Search.result(it) } + state.nearby
                onHandoff(listOf(Search.result(rec)) + others)
            },
        )
        // 가져온 대화는 원본 보관용이라 고치지 않는다(다시 가져오면 덮어쓰게 된다)
        if (!chat) BigButton("고치기", { onEdit(rec) }, filled = false)
        BigButton("지우기", { askDelete = true }, filled = false)

        if (state.previous != null || state.next != null) {
            Heading("이 대화의 앞뒤 질문")
            state.previous?.let { Neighbor("이전 질문", it, onOpen) }
            state.next?.let { Neighbor("다음 질문", it, onOpen) }
        }
        if (state.nearby.isNotEmpty()) {
            Heading("그 무렵에 있던 일")
            Text("같은 날의 기록과 일정이에요. 서로 관련이 있다는 뜻은 아니에요.", style = MaterialTheme.typography.bodyMedium)
            for (other in state.nearby) ResultCard(other, emptyList(), showDate = true, onOpen)
        }
        if (state.related.isNotEmpty()) {
            Heading("관련 기록")
            for (other in state.related) {
                Card(Modifier.fillMaxWidth().clickable { onOpen(Search.result(other)) }) {
                    Column(Modifier.padding(16.dp)) {
                        Text(formatDate(other.ts.toDate()), style = MaterialTheme.typography.labelLarge)
                        Text(other.title, style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
    }
    if (askDelete) {
        val note = if (state?.rec?.kind == Kind.CHAT) "같은 파일을 다시 가져오면 다시 들어와요."
        else "달력에 넣은 일정은 달력에 그대로 남아요."
        AlertDialog(
            onDismissRequest = { askDelete = false },
            title = { Text("이 기록을 지울까요?") },
            text = { Text("지우면 되돌릴 수 없어요. $note") },
            confirmButton = { TextButton({ askDelete = false; onDelete() }) { Text("지우기") } },
            dismissButton = { TextButton({ askDelete = false }) { Text("취소") } },
        )
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleLarge)
}

/** 같은 대화는 제목이 같으므로 질문 첫머리를 보여 준다. */
@Composable
private fun Neighbor(label: String, rec: Rec, onOpen: (Result) -> Unit) {
    Card(Modifier.fillMaxWidth().clickable { onOpen(Search.result(rec)) }) {
        Column(Modifier.padding(16.dp)) {
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(
                rec.body.take(200).removePrefix("나: ").substringBefore("\n\nGPT:"),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
