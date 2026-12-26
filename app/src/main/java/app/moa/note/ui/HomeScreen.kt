package app.moa.note.ui

import androidx.compose.foundation.clickable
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.moa.note.HomeState
import app.moa.note.R
import app.moa.note.data.Result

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
) {
    val searching = query.isNotBlank()
    Scaffold(
        modifier = Modifier.fillMaxSize().imePadding(),
        topBar = {
            TopAppBar(
                title = { Text("모아", fontWeight = FontWeight.Bold) },
                actions = {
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
                    modifier = Modifier.weight(1f).heightIn(min = 64.dp),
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
            if (state.searching) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (showCalendarButton && searching) item {
                    BigButton("달력도 함께 찾기 (권한 허용)", onAllowCalendar, filled = false)
                }
                if (state.results.isEmpty()) {
                    if (!state.searching) item { Empty(searching) }
                } else if (searching) {
                    item {
                        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                            Text("${state.results.size}건 찾았어요", style = MaterialTheme.typography.titleMedium)
                            FilledTonalButton(onSpeak, Modifier.heightIn(min = 48.dp)) { Text(if (speaking) "그만 읽기" else "읽어주기") }
                        }
                    }
                    for (r in state.results) item { ResultCard(r, state.keywords, showDate = true, onOpen) }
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

@Composable
private fun Empty(searching: Boolean) {
    Text(
        if (searching) "찾는 기록이 없어요.\n다른 낱말로 찾아보세요."
        else "아직 기록이 없어요.\n\n아래 '+ 메모'를 누르거나,\n카카오톡·문자에서 글을 '공유'해서\n'모아에 저장'을 골라 주세요.",
        Modifier.fillMaxWidth().padding(vertical = 32.dp),
        style = MaterialTheme.typography.titleMedium,
    )
}

@Composable
private fun ResultCard(r: Result, keywords: List<String>, showDate: Boolean, onOpen: (Result) -> Unit) {
    val time = if (r.allDay) "하루 종일" else formatTime(r.ts.toTime())
    val date = if (showDate) "${formatDate(r.ts.toDate())} " else ""
    Card(Modifier.fillMaxWidth().clickable { onOpen(r) }) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("$date$time · ${r.source}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(highlight(r.title, keywords), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (r.snippet.isNotBlank() && r.snippet != r.title) {
                Text(highlight(r.snippet, keywords), style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun highlight(text: String, keywords: List<String>): AnnotatedString {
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
