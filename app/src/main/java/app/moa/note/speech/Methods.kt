package app.moa.note.speech

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.speech.RecognitionService

/** "듣는 방법" 하나. [id]는 저장하는 값이고, 설치된 음성 서비스면 [component]가 있다. */
data class Method(val id: String, val label: String, val component: ComponentName? = null)

object Methods {
    const val AUTO = "auto"
    /** 휴대폰의 기본 음성 창 */
    const val WINDOW = "window"
    /** 키보드의 마이크 */
    const val KEYBOARD = "keyboard"
    const val SAMSUNG_KEYBOARD = "com.samsung.android.honeyboard"

    private const val KEY = "listenMethod"
    private const val LABEL = "listenLabel"

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun chosen(context: Context): String = prefs(context).getString(KEY, AUTO) ?: AUTO

    /** 고른 서비스가 지워진 뒤에도 무엇이었는지 말할 수 있게 이름도 둔다. */
    fun chosenLabel(context: Context): String = prefs(context).getString(LABEL, null) ?: "자동"

    /** 고르면 마이크를 거절했던 것도 잊고 다시 물어볼 수 있게 한다. */
    fun choose(context: Context, method: Method) {
        prefs(context).edit().putString(KEY, method.id).putString(LABEL, method.label)
            .putBoolean(Listen.REFUSED, false).apply()
    }

    private fun samsung(pkg: String) = pkg.startsWith("com.samsung.") || pkg.startsWith("com.sec.")

    /** 설치된 음성 인식 서비스 가운데 모아가 연결할 수 있는 것. 삼성 것을 먼저 놓는다. */
    fun services(context: Context): List<Method> {
        val pm = context.packageManager
        val found = runCatching { pm.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0) }
            .getOrDefault(emptyList())
            .mapNotNull { it.serviceInfo }
            .filter { s ->
                s.exported && (s.permission == null || context.checkSelfPermission(s.permission) == PackageManager.PERMISSION_GRANTED)
            }
        val labels = found.map { it to it.applicationInfo.loadLabel(pm).toString() }
        return labels
            .map { (s, app) ->
                // 한 앱에 서비스가 여럿이면 구별되게
                val label = if (labels.count { it.second == app } > 1) "$app (${s.name.substringAfterLast('.')})" else app
                val component = ComponentName(s.packageName, s.name)
                Method(component.flattenToString(), label, component)
            }
            .sortedWith(compareBy<Method> { !samsung(it.component!!.packageName) }.thenBy { it.label })
    }

    fun all(context: Context): List<Method> = listOf(Method(AUTO, "자동")) + services(context) +
        Method(KEYBOARD, "삼성 키보드로 말하기") + Method(WINDOW, "휴대폰의 기본 음성 창")

    fun samsungKeyboard(context: Context): Boolean = runCatching {
        Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
    }.getOrNull()?.substringBefore('/') == SAMSUNG_KEYBOARD
}
