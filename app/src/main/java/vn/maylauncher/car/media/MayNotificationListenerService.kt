package vn.maylauncher.car.media

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Cần cho việc đọc nhạc đang phát (MediaSession) và danh sách thông báo trong Control Center. */
class MayNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        instance = this
        onChanged?.invoke()
    }

    override fun onListenerDisconnected() {
        instance = null
        onChanged?.invoke()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        onChanged?.invoke()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        onChanged?.invoke()
    }

    companion object {
        private var instance: MayNotificationListenerService? = null

        /** Chỉ được gán khi Control Center đang mở. */
        var onChanged: (() -> Unit)? = null

        fun current(limit: Int): List<StatusBarNotification> = runCatching {
            instance?.activeNotifications.orEmpty()
                .filter { it.isClearable }
                .sortedByDescending { it.postTime }
                .take(limit)
        }.getOrDefault(emptyList())

        fun dismiss(key: String) {
            runCatching { instance?.cancelNotification(key) }
        }

        fun dismissAll() {
            runCatching { instance?.cancelAllNotifications() }
        }
    }
}
