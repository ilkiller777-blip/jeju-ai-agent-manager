package app.moa.note.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.moa.note.HandoffState
import app.moa.note.data.Handoff
import java.util.Locale

/** 보낼 글을 고르고 그대로 확인하는 화면. 아래 버튼을 눌러야 나간다. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HandoffScreen(state: HandoffState, toGpt: Boolean, onChange: (HandoffState) -> Unit, onBack: () -> Unit, onSend: (String) -> Unit) {
    val composed = remember(state.instruction, state.checked, state.items) {
        Handoff.compose(state.instruction, state.checked.sorted().map { state.items[it].text })
    }
    val preview = remember(composed.text) { pieces(composed.text) }
    Scaffold(
        modifier = Modifier.fillMaxSize().imePadding(),
        topBar = {
            TopAppBar(
                title = { Text("GPT에게 넘기기") },
                navigationIcon = {
                    TextButton(onBack, Modifier.heightIn(min = 48.dp)) { Text("← 취소", style = MaterialTheme.typography.titleMedium) }
                },
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Column(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (composed.cut) {
                        Text(
                            String.format(Locale.KOREAN, "너무 길어서 앞의 %,d자만 넘어가요. 선택을 줄이면 다 넘길 수 있어요.", Handoff.LIMIT),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Text(
                        if (toGpt) "누르면 이 내용이 GPT 앱으로 넘어갑니다"
                        else "GPT 앱이 없어요. 누르면 보낼 앱을 고르는 창이 열려요",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    BigButton(
                        if (toGpt) "GPT에게 넘기기" else "보낼 앱 고르기",
                        { onSend(composed.text) },
                        enabled = state.checked.isNotEmpty(),
                    )
                }
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                OutlinedTextField(
                    value = state.instruction,
                    onValueChange = { onChange(state.copy(instruction = it.take(2000))) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("GPT에게 부탁할 말") },
                    textStyle = MaterialTheme.typography.bodyLarge,
                )
            }
            item { Text("넣을 기록 (${state.checked.size}개 선택)", style = MaterialTheme.typography.titleLarge) }
            itemsIndexed(state.items) { i, item ->
                val checked = i in state.checked
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(checked, role = Role.Checkbox) {
                        onChange(state.copy(checked = if (it) state.checked + i else state.checked - i))
                    },
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked, onCheckedChange = null)
                    Text(item.label, style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
            item { Text("보낼 내용 그대로 보기", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleLarge) }
            itemsIndexed(preview) { _, piece -> Text(piece, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

/** 긴 글을 줄 경계에서 나눠, 보이는 부분만 그리게 한다. */
private fun pieces(text: String): List<String> {
    val out = ArrayList<String>()
    val piece = StringBuilder()
    for (line in text.lineSequence().flatMap { if (it.isEmpty()) sequenceOf("") else it.chunkedSequence(1500) }) {
        if (piece.isNotEmpty() && piece.length + line.length > 1500) {
            out.add(piece.toString())
            piece.clear()
        } else if (piece.isNotEmpty()) {
            piece.append('\n')
        }
        piece.append(line)
    }
    out.add(piece.toString())
    return out
}
