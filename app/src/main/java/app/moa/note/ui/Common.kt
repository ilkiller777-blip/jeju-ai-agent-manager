package app.moa.note.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val light = lightColorScheme(
    primary = Color(0xFF1F6F5B), onPrimary = Color.White,
    primaryContainer = Color(0xFFCFEFE4), onPrimaryContainer = Color(0xFF002018),
    secondaryContainer = Color(0xFFD9E8E1), onSecondaryContainer = Color(0xFF0E1F19),
    background = Color(0xFFF8FAF8), surface = Color(0xFFF8FAF8),
    surfaceContainer = Color(0xFFECF1EE), surfaceContainerHigh = Color(0xFFE6ECE8),
    surfaceContainerHighest = Color(0xFFE0E7E3), surfaceContainerLow = Color(0xFFF2F5F3),
)
private val dark = darkColorScheme(
    primary = Color(0xFF8AD6BD), onPrimary = Color(0xFF00382B),
    primaryContainer = Color(0xFF005140), onPrimaryContainer = Color(0xFFCFEFE4),
    secondaryContainer = Color(0xFF344C43), onSecondaryContainer = Color(0xFFD9E8E1),
    background = Color(0xFF101413), surface = Color(0xFF101413),
    surfaceContainer = Color(0xFF1C211F), surfaceContainerHigh = Color(0xFF262B29),
    surfaceContainerHighest = Color(0xFF313634), surfaceContainerLow = Color(0xFF181D1B),
)

@Composable
fun MoaTheme(content: @Composable () -> Unit) {
    val base = Typography()
    // 한글이 낱말 중간에서 줄바꿈되지 않게
    fun TextStyle.byWord() = copy(lineBreak = LineBreak.Paragraph.copy(wordBreak = LineBreak.WordBreak.Phrase))
    val typography = base.copy(
        bodyLarge = base.bodyLarge.byWord(),
        bodyMedium = base.bodyMedium.byWord(),
        titleMedium = base.titleMedium.byWord(),
    )
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) dark else light, typography = typography, content = content)
}

private val dateFormat = DateTimeFormatter.ofPattern("M월 d일 (E)", Locale.KOREAN)
private val yearFormat = DateTimeFormatter.ofPattern("yyyy년 M월 d일 (E)", Locale.KOREAN)
private val timeFormat = DateTimeFormatter.ofPattern("a h:mm", Locale.KOREAN)

/** 올해가 아니면 연도를 붙인다. */
fun formatDate(date: LocalDate): String = (if (date.year == LocalDate.now().year) dateFormat else yearFormat).format(date)

fun formatTime(time: LocalTime): String = timeFormat.format(time)

fun Long.toDate(): LocalDate = Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault()).toLocalDate()

fun Long.toTime(): LocalTime = Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault()).toLocalTime()

@Composable
fun BigButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, filled: Boolean = true) {
    val m = modifier.fillMaxWidth().heightIn(min = 56.dp) // weight를 주면 그 폭 안에서 채운다
    if (filled) {
        Button(onClick, m, enabled = enabled) { Text(text, style = MaterialTheme.typography.titleMedium) }
    } else {
        OutlinedButton(onClick, m, enabled = enabled) { Text(text, style = MaterialTheme.typography.titleMedium) }
    }
}

/** 제목 줄과 뒤로 버튼이 있는 세로 화면. [bottom]은 아래에 고정. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Page(
    title: String,
    onBack: () -> Unit,
    backText: String = "← 뒤로",
    bottom: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    Scaffold(
        modifier = Modifier.fillMaxSize().imePadding(),
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    TextButton(onBack, Modifier.heightIn(min = 48.dp)) {
                        Text(backText, style = MaterialTheme.typography.titleMedium)
                    }
                },
            )
        },
        bottomBar = { Row(Modifier.fillMaxWidth()) { bottom() } },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) { content() }
    }
}
