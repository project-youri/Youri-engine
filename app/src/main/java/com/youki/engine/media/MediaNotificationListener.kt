package com.youki.engine.media

import android.service.notification.NotificationListenerService

/**
 * Empty on purpose for now.
 *
 * Android only lists an app under "Notification access" (and only lets
 * MediaSessionManager.getActiveSessions() work for it) if the app declares a
 * NotificationListenerService. Next step: read the active MediaSession here
 * (song title + cover) and feed it to the audio visualizer.
 */
class MediaNotificationListener : NotificationListenerService()
