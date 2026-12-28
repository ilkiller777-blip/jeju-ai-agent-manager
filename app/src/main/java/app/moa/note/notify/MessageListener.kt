package app.moa.note.notify

import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.concurrent.Executors

/** 사용자가 "알림 접근"을 허용한 경우에만 시스템이 연결한다. 꺼 두면 아무것도 읽지 않는다. */
class MessageListener : NotificationListenerService() {
    override fun onListenerConnected() {
        connected = true
    }

    override fun onListenerDisconnected() {
        connected = false
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val app = applicationContext
        if (sbn == null || sbn.packageName !in Messages.APPS || !Finder.on(app)) return
        worker.execute { runCatching { Finder.posted(app, sbn.packageName, sbn.notification, sbn.postTime) } }
    }

    companion object {
        /** 파일 설치용(lite)에는 이 서비스가 없다. */
        fun included(context: Context): Boolean = runCatching {
            context.packageManager.getServiceInfo(ComponentName(context, MessageListener::class.java), 0)
        }.isSuccess

        @Volatile
        var connected = false
            private set
        private val worker = Executors.newSingleThreadExecutor()
    }
}
