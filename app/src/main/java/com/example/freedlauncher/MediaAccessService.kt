package com.example.freedlauncher

import android.service.notification.NotificationListenerService

/** Enabled only by the user. The launcher uses this grant to query media sessions.
 * It does not read, store, modify, or forward any notifications. */
class MediaAccessService : NotificationListenerService()
