package app.moa.note.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.moa.note.TalkViewModel
import java.time.LocalDate

/** 긴 글·글 파일을 받았을 때: 대화 저장과 찾은 약속 후보. */
@Composable
fun TalkScreen(talk: TalkViewModel, onClose: () -> Unit, onAdd: (Int) -> Unit, onPlain: () -> Unit) {
    var pickDate by rememberSaveable { mutableStateOf(false) }
    var pickTime by rememberSaveable { mutableStateOf(false) }
    var askLeave by rememberSaveable { mutableStateOf(false) }
    val text = talk.text
    val done = talk.savedRec != null
    val close = { if (done || text == null) onClose() else askLeave = true }
    BackHandler { close() }

    Page(
        title = "대화 저장",
        onBack = close,
        backText = if (done) "← 닫기" else "← 취소",
        bottom = {
            if (text != null) Surface(tonalElevation = 3.dp) {
                Column(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    talk.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (done) {
                        Text("대화를 저장했어요.", style = MaterialTheme.typography.titleMedium)
                        BigButton("닫기", onClose)
                    } else {
                        BigButton("대화 저장", talk::save, enabled = !talk.saving)
                    }
                }
            }
        },
    ) {
        if (text == null) {
            val error = talk.error
            if (error == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("읽는 중…", style = MaterialTheme.typography.titleMedium)
            } else {
                Text(error, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
                BigButton("닫기", onClose)
            }
            return@Page
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((call, label) in listOf(true to "통화", false to "대화")) {
                FilterChip(
                    selected = talk.call == call,
                    onClick = { talk.chooseCall(call) },
                    enabled = !done,
                    label = { Text(label, style = MaterialTheme.typography.titleMedium) },
                    modifier = Modifier.weight(1f).heightIn(min = 56.dp),
                )
            }
        }
        OutlinedTextField(
            value = talk.title,
            onValueChange = talk::changeTitle,
            enabled = !done,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("상대 이름이나 제목") },
            singleLine = true,
        )
        BigButton("대화한 날: ${formatDate(talk.time.toLocalDate())}", { pickDate = true }, filled = false, enabled = !done)
        BigButton("대화한 시간: ${formatTime(talk.time.toLocalTime())}", { pickTime = true }, filled = false, enabled = !done)
        if (!talk.timeKnown) Text("언제 한 대화인지 알 수 없어 지금으로 했어요. 다르면 눌러서 고쳐 주세요.", style = MaterialTheme.typography.bodyLarge)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("내용 (${"%,d".format(text.length)}자)", style = MaterialTheme.typography.labelLarge)
                Text(text.take(300), style = MaterialTheme.typography.bodyLarge, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
        }
        if (!talk.isFile && !done) {
            TextButton(onPlain, Modifier.heightIn(min = 48.dp)) { Text("대화가 아니에요 (일반 글로 저장)") }
        }

        Text("찾은 약속 후보", style = MaterialTheme.typography.titleLarge)
        if (talk.candidates.isEmpty()) {
            Text("날짜나 시간이 든 약속은 찾지 못했어요.", style = MaterialTheme.typography.bodyLarge)
        } else {
            Text("낱말로 고른 것이라 틀리거나 빠질 수 있어요. 원래 말을 확인해 주세요.", style = MaterialTheme.typography.bodyMedium)
        }
        val today = LocalDate.now()
        talk.candidates.forEachIndexed { index, c ->
            val past = c.date.isBefore(today)
            val added = talk.key(c) in talk.added
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "${formatDate(c.date)} ${c.time?.let(::formatTime) ?: "시간 없음"}" + if (past) " · 지난 날짜" else "",
                        style = MaterialTheme.typography.titleMedium,
                        color = if (past) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary,
                    )
                    Text("“${c.sentence}”", style = MaterialTheme.typography.bodyLarge)
                    BigButton(if (added) "넣음" else "달력에 넣기", { onAdd(index) }, enabled = !added, filled = !past)
                }
            }
        }
    }

    if (pickDate) DatePick(talk.time.toLocalDate(), { pickDate = false }) { talk.changeTime(it.atTime(talk.time.toLocalTime())) }
    if (pickTime) TimePick(talk.time.toLocalTime(), { pickTime = false }, null) { talk.changeTime(talk.time.toLocalDate().atTime(it)) }
    if (askLeave) {
        AlertDialog(
            onDismissRequest = { askLeave = false },
            title = { Text("대화를 저장하지 않고 나갈까요?") },
            text = if (talk.added.isEmpty()) null else ({ Text("달력에 넣은 일정은 남아요.") }),
            confirmButton = { TextButton({ askLeave = false; onClose() }) { Text("나가기") } },
            dismissButton = { TextButton({ askLeave = false }) { Text("계속 보기") } },
        )
    }
}
