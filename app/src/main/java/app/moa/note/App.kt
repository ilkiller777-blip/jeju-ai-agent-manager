package app.moa.note

import android.app.Application
import app.moa.note.data.Bench
import app.moa.note.data.Store

class App : Application() {
    val store by lazy { Store(this) }

    override fun onCreate() {
        super.onCreate()
        Bench.cleanUp(this) // 시험 도중 앱이 꺼졌다면 남은 임시 파일을 지운다
    }
}
