package app.moa.note.ui

import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.platform.LocalView
import app.moa.note.ImportState
import java.util.Locale

/** 파일 고르기 창에서 보여 줄 종류. 휴대폰마다 zip의 이름표가 달라 몇 가지를 함께 넣는다. */
val EXPORT_TYPES = arrayOf("application/zip", "application/x-zip-compressed", "application/json", "application/octet-stream")

@Composable
fun ImportScreen(state: ImportState, onBack: () -> Unit, onPick: () -> Unit, onCancel: () -> Unit) {
    // 가져오는 동안 화면이 꺼지지 않게
    val view = LocalView.current
    DisposableEffect(state.running) {
        view.keepScreenOn = state.running
        onDispose { view.keepScreenOn = false }
    }
    Page("GPT 대화 가져오기", onBack) {
        val report = state.report
        if (!state.running && report?.found != true) {
            Text(
                "1. GPT 앱이나 웹의 설정 → 데이터 관리 → '데이터 내보내기'를 눌러요.\n\n" +
                    "2. 메일로 온 링크에서 zip 파일을 내려받아요.\n\n" +
                    "3. 아래 버튼으로 그 zip 파일을 골라요. 압축은 풀지 않아도 돼요.",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                "메뉴 이름은 GPT 버전에 따라 다를 수 있어요. 파일은 휴대폰 안에서만 읽고 어디에도 보내지 않아요.",
                style = MaterialTheme.typography.bodyLarge,
            )
        }
        state.message?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
        if (state.running) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("가져오는 중… 이 화면을 열어 두세요.", style = MaterialTheme.typography.titleMedium)
        }
        if (report != null && report.found) {
            Text(String.format(Locale.KOREAN, "읽은 대화 %,d개", report.conversations), style = MaterialTheme.typography.titleMedium)
            Text(
                String.format(
                    Locale.KOREAN,
                    "새로 %,d건, 바뀐 것 %,d건, 이미 있던 것 %,d건, 읽지 못한 것 %,d건",
                    report.added, report.changed, report.same, report.broken,
                ),
                style = MaterialTheme.typography.titleMedium,
            )
            Text("질문 하나와 그 답을 1건으로 세요. 읽지 못한 것은 대화 단위예요.", style = MaterialTheme.typography.bodyMedium)
        }
        if (state.running) {
            BigButton("그만두기", onCancel, filled = false)
        } else {
            if (report != null && report.found) {
                Text("내려받은 zip 파일에는 대화가 그대로 들어 있어요. 이제 필요 없으면 '내 파일'에서 직접 지워 주세요.", style = MaterialTheme.typography.bodyLarge)
                BigButton("마치기", onBack)
            }
            BigButton(if (report == null) "파일 고르기" else "다른 파일 고르기", onPick, filled = report == null)
        }
    }
}
