
package com.smartchanting.tab.remote

import android.app.Notification
import android.service.notification.NotificationListenerService

class ExternalMediaNotificationListener : NotificationListenerService() {
    override fun onNotificationPosted(sbn: android.service.notification.StatusBarNotification?) {
        super.onNotificationPosted(sbn)
    }

    override fun onNotificationRemoved(sbn: android.service.notification.StatusBarNotification?) {
        super.onNotificationRemoved(sbn)
    }
}
