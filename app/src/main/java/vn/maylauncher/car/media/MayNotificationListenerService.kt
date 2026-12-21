package vn.maylauncher.car.media

import android.service.notification.NotificationListenerService

/**
 * Required by Android MediaSessionManager.getActiveSessions() so May Launcher
 * can display live song metadata, album art, and control Spotify / YouTube Music / Zing MP3.
 */
class MayNotificationListenerService : NotificationListenerService()
