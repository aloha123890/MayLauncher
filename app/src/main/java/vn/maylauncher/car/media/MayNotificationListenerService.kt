package vn.maylauncher.car.media

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Cần cho việc đọc nhạc đang phát (MediaSession) và danh sách thông báo trong Control Center. */
class MayNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        instance = this
        notifyChanged()
    }

    override fun onListenerDisconnected() {
        instance = null
        notifyChanged()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        notifyChanged()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        notifyChanged()
    }

    companion object {
        private var instance: MayNotificationListenerService? = null

        /** Chỉ có phần tử khi Control Center hoặc màn phụ đang mở. */
        val listeners = LinkedHashSet<() -> Unit>()

        private fun notifyChanged() = listeners.toList().forEach { it() }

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
