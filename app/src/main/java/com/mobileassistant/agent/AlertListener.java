package com.mobileassistant.agent;

import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/** Receives other apps' notifications (once the user grants notification access) and checks them against the alert rules. */
public class AlertListener extends NotificationListenerService {
    private static volatile boolean connected;

    public static boolean connected() { return connected; }

    @Override public void onListenerConnected() { connected = true; }
    @Override public void onListenerDisconnected() { connected = false; }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        try { Alerts.onPosted(this, sbn); } catch (Exception ignored) {}
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        try { Alerts.onRemoved(sbn); } catch (Exception ignored) {}
    }
}
