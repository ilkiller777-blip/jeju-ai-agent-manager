package app.moa.note.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.moa.note.Filter
import app.moa.note.HomeState
import app.moa.note.R
import app.moa.note.data.ChatSummary
import app.moa.note.data.Kind
import app.moa.note.data.Result
import app.moa.note.notify.MessageListener
import androidx.compose.ui.platform.LocalContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    query: String,
    state: HomeState,
    speaking: Boolean,
    showCalendarButton: Boolean,
    onQuery: (String) -> Unit,
    onMic: () -> Unit,
    onSpeak: () -> Unit,
    onAllowCalendar: () -> Unit,
    onOpen: (Result) -> Unit,
    onMemo: () -> Unit,
    onStorage: () -> Unit,
    filter: Filter,
    onFilter: (Filter) -> Unit,
    onHandoff: (List<Result>) -> Unit,
    onSchedule: () -> Unit,
    onPin: () -> Unit,
    focusSearch: Int,
    timeOrder: Boolean?,
    onTimeOrder: (Boolean) -> Unit,
    onFind: () -> Unit,
    inbox: (@Composable () -> Unit)? = null,
) {
    val searching = query.isNotBlank()
    val focus = remember { FocusRequester() }
    val context = LocalContext.current
    val autoFind = remember { MessageListener.included(context) }
    LaunchedEffect(focusSearch) { if (focusSearch > 0) focus.requestFocus() }
    Scaffold(
        modifier = Modifier.fillMaxSize().imePadding(),
        topBar = {
            TopAppBar(
                title = { Text("모아", fontWeight = FontWeight.Bold) },
                actions = {
                    if (autoFind) TextButton(onFind, Modifier.heightIn(min = 48.dp)) {
                        Text("자동 찾기", style = MaterialTheme.typography.titleMedium)
                    }
                    TextButton(onStorage, Modifier.heightIn(min = 48.dp)) {
                        Text("저장공간", style = MaterialTheme.typography.titleMedium)
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = onMemo) { Text("+ 메모", style = MaterialTheme.typography.titleLarge) }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = onQuery,
                    modifier = Modifier.weight(1f).heightIn(min = 64.dp).focusRequester(focus),
                    placeholder = { Text("무엇을 찾을까요?") },
                    textStyle = MaterialTheme.typography.titleMedium,
                    maxLines = 3,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    trailingIcon = if (searching) {
                        { TextButton({ onQuery("") }) { Text("지움") } }
                    } else null,
                )
                FilledTonalIconButton(onMic, Modifier.size(64.dp)) {
                    Icon(painterResource(R.drawable.ic_mic), contentDescription = "말로 찾기")
                }
            }
            if (!searching) BigButton("약속 말하기", onSchedule, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            if (state.searching) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (showCalendarButton && searching) item {
                    BigButton("달력도 함께 찾기 (권한 허용)", onAllowCalendar, filled = false)
                }
                if (!searching && inbox != null) item(key = "found") { inbox() }
                if (state.results.isEmpty()) {
                    if (!state.searching) {
                        item { Empty(searching) }
                        if (!searching) item { BigButton("홈 화면에 위젯 놓기", onPin, filled = false) }
                    }
                } else if (searching) {
                    // 대화에서만 찾은 결과는 출처를 고를 것이 없다
                    val filter = if (state.chatOnly) Filter.ALL else filter
                    val accepted = state.results.filter(filter::accepts)
                    // 통화·대화가 여러 날에 걸쳐 있으면 말이 어떻게 바뀌었는지 차례로 볼 수 있게
                    val voices = accepted.filter { it.kind == Kind.VOICE }
                    val canOrder = voices.map { it.ts.toDate() }.distinct().size > 1
                    val inOrder = canOrder && (timeOrder ?: (voices.size == accepted.size))
                    val shown = if (inOrder) accepted.sortedBy { it.ts } else accepted
                    if (!state.chatOnly) item {
                        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                            for (f in Filter.entries) {
                                FilterChip(
                                    selected = f == filter,
                                    onClick = { onFilter(f) },
                                    label = { Text(f.label, style = MaterialTheme.typography.titleSmall) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }
                    }
                    val summary = state.summary
                    if (summary != null && (filter == Filter.ALL || filter == Filter.GPT)) item { SummaryCard(summary) }
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                if (shown.isEmpty()) "이 출처에는 없어요" else "${shown.size}건 보여드려요",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            if (shown.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                BigButton(if (speaking) "그만 읽기" else "읽어주기", onSpeak, Modifier.weight(1f), filled = false)
                                BigButton("GPT에게 넘기기", { onHandoff(shown) }, Modifier.weight(1f), filled = false)
                            }
                        }
                    }
                    if (canOrder) item {
                        FilterChip(
                            selected = inOrder,
                            onClick = { onTimeOrder(!inOrder) },
                            label = { Text(if (inOrder) "시간순 (옛날 → 최근)" else "시간순", style = MaterialTheme.typography.titleSmall) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                    for (r in shown) item { ResultCard(r, state.keywords, showDate = true, onOpen) }
                } else {
                    for ((date, group) in state.results.groupBy { it.ts.toDate() }) {
                        item {
                            Text(
                                formatDate(date),
                                Modifier.padding(top = 8.dp),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        for (r in group) item(key = r.recId) { ResultCard(r, emptyList(), showDate = false, onOpen) }
                    }
                }
            }
        }
    }
}

fun summaryText(s: ChatSummary): String {
    fun at(ts: Long) = "${formatDate(ts.toDate())} ${formatTime(ts.toTime())}"
    val note = if (s.anyWord) "낱말이 모두 든 질문은 없어서, 하나라도 든 질문을 셌어요.\n" else ""
    return "${note}GPT에게 ${s.count}번 물어보셨어요.\n처음: ${at(s.first)}\n가장 최근: ${at(s.last)}"
}

@Composable
private fun SummaryCard(summary: ChatSummary) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Text(summaryText(summary), Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun Empty(searching: Boolean) {
    Text(
        if (searching) "찾는 기록이 없어요.\n다른 낱말로 찾아보세요."
        else "아직 기록이 없어요.\n\n'약속 말하기'나 '+ 메모'를 누르거나,\n카카오톡·문자의 글, 통화 녹음의 글 파일을\n'공유'해서 '모아에 저장'을 골라 주세요.",
        Modifier.fillMaxWidth().padding(vertical = 32.dp),
        style = MaterialTheme.typography.titleMedium,
    )
}

@Composable
fun ResultCard(r: Result, keywords: List<String>, showDate: Boolean, onOpen: (Result) -> Unit) {
    val time = if (r.allDay) "하루 종일" else formatTime(r.ts.toTime())
    val date = if (showDate) "${formatDate(r.ts.toDate())} " else ""
    Card(Modifier.fillMaxWidth().clickable { onOpen(r) }) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("$date$time · ${r.source}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(highlight(r.title, keywords), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (r.snippet.isNotBlank() && r.snippet != r.title) {
                Text(highlight(r.snippet, keywords), style = MaterialTheme.typography.bodyLarge, maxLines = if (r.kind == Kind.VOICE) 6 else 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
fun highlight(text: String, keywords: List<String>): AnnotatedString {
    val style = SpanStyle(
        background = MaterialTheme.colorScheme.primaryContainer,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
        fontWeight = FontWeight.Bold,
    )
    return buildAnnotatedString {
        append(text)
        for (k in keywords) {
            var at = text.indexOf(k, ignoreCase = true)
            while (at >= 0) {
                addStyle(style, at, at + k.length)
                at = text.indexOf(k, at + k.length, ignoreCase = true)
            }
        }
    }
}
