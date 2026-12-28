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
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.Surface
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.moa.note.DetailState
import app.moa.note.data.Kind
import app.moa.note.data.Rec
import app.moa.note.data.Result
import app.moa.note.data.Search

/** 아주 긴 글은 이만큼씩 펼친다. */
private const val PAGE = 20_000
private const val EDIT_LIMIT = 50_000

private fun pageRanges(body: String): List<IntRange> = buildList {
    var start = 0
    while (start < body.length) {
        var end = minOf(start + PAGE, body.length)
        if (end < body.length && Character.isHighSurrogate(body[end - 1])) end--
        add(start until end)
        start = end
    }
}

/** 낱말이 나오는 자리(앞에서부터, 최대 500곳). */
private fun matchesIn(body: String, words: List<String>): List<Int> = words
    .flatMap { w -> generateSequence(body.indexOf(w, ignoreCase = true)) { body.indexOf(w, it + w.length, ignoreCase = true) }.takeWhile { it >= 0 }.take(500).toList() }
    .distinct().sorted().take(500)

@Composable
fun DetailScreen(
    state: DetailState?,
    onBack: () -> Unit,
    onDelete: () -> Unit,
    onEdit: (Rec) -> Unit,
    onOpen: (Result) -> Unit,
    onHandoff: (List<Result>) -> Unit,
    appointment: @Composable () -> Unit = {},
) {
    var askDelete by rememberSaveable { mutableStateOf(false) }
    var pages by rememberSaveable { mutableIntStateOf(1) }
    val body = state?.rec?.body.orEmpty()
    val words = state?.keywords.orEmpty()
    val ranges = remember(body) { pageRanges(body) }
    val matches = remember(body, words) { matchesIn(body, words) }
    var at by rememberSaveable { mutableIntStateOf(0) }
    var jumps by remember { mutableIntStateOf(0) }
    val layouts = remember(body) { mutableStateMapOf<Int, TextLayoutResult>() }
    val requesters = remember(body) { List(ranges.size) { BringIntoViewRequester() } }
    // 고른 일치 지점이 든 쪽까지 펼치고, 그려진 뒤에 그 줄로 옮긴다
    LaunchedEffect(matches, jumps) {
        val offset = matches.getOrNull(at) ?: return@LaunchedEffect
        val page = ranges.indexOfFirst { offset in it }
        if (page < 0) return@LaunchedEffect
        pages = maxOf(pages, page + 1)
        while (layouts[page] == null) withFrameNanos {}
        withFrameNanos {}
        val box = layouts.getValue(page).getBoundingBox(offset - ranges[page].first)
        requesters[page].bringIntoView(box.copy(top = box.top - 200f, bottom = box.bottom + 400f))
    }
    val next: @Composable () -> Unit = {
        if (matches.isNotEmpty()) Surface(tonalElevation = 3.dp) {
            BigButton(
                "다음 일치 (${at + 1}/${matches.size})",
                { at = (at + 1) % matches.size; jumps++ },
                Modifier.navigationBarsPadding().padding(16.dp),
            )
        }
    }
    Page("기록", onBack, bottom = next) {
        val rec = state?.rec ?: return@Page
        val chat = rec.kind == Kind.CHAT
        Text(
            "${formatDate(rec.ts.toDate())} ${formatTime(rec.ts.toTime())} · ${rec.source}",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(highlight(rec.title, words), style = MaterialTheme.typography.headlineSmall)
        // 긴 글 아래로 밀리지 않게 제목 바로 밑에
        if (!chat) appointment()
        SelectionContainer {
            Column {
                for (i in 0 until minOf(pages, ranges.size)) {
                    Text(
                        highlight(rec.body.substring(ranges[i].first, ranges[i].last + 1), words),
                        Modifier.bringIntoViewRequester(requesters[i]),
                        style = MaterialTheme.typography.bodyLarge,
                        onTextLayout = { layouts[i] = it },
                    )
                }
            }
        }
        if (pages < ranges.size) BigButton("이어서 보기", { pages++ }, filled = false)
        BigButton(
            "GPT에게 넘기기",
            {
                val others = listOfNotNull(state.previous, state.next).map { Search.result(it) } + state.nearby
                onHandoff(listOf(Search.result(rec)) + others)
            },
        )
        // 가져온 대화는 원본 보관용이라 고치지 않는다(다시 가져오면 덮어쓰게 된다). 아주 긴 글은 화면이 감당하지 못한다
        if (!chat && rec.body.length <= EDIT_LIMIT) BigButton("고치기", { onEdit(rec) }, filled = false)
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
