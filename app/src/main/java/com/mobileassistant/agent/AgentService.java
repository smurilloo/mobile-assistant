package com.mobileassistant.agent;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * Foreground service kept alive while the agent works. Without it, Android (especially MIUI/HyperOS)
 * cuts network access as soon as the agent opens another app (Brave, YouTube…), which caused
 * "Unable to resolve host" / "Software caused connection abort".
 */
public class AgentService extends Service {
    private static final String CH_WORK = "agent_work";
    private static final String CH_CONFIRM = "agent_confirm";
    private static final int ID_WORK = 1, ID_CONFIRM = 2;

    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;

    public static void start(Context c) {
        try { c.startForegroundService(new Intent(c, AgentService.class)); } catch (Exception ignored) {}
    }

    public static void stop(Context c) {
        c.stopService(new Intent(c, AgentService.class));
        cancelConfirm(c);
    }

    private static void channels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CH_WORK, "Asistente trabajando", NotificationManager.IMPORTANCE_LOW));
        nm.createNotificationChannel(new NotificationChannel(CH_CONFIRM, "Confirmaciones", NotificationManager.IMPORTANCE_HIGH));
    }

    private static PendingIntent openApp(Context c) {
        Intent i = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        return PendingIntent.getActivity(c, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** Tells the user (who may be in another app) that a confirmation is waiting. */
    public static void notifyConfirm(Context c, String title) {
        channels(c);
        Notification n = new Notification.Builder(c, CH_CONFIRM)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle("Mobile Assistant necesita tu confirmación")
                .setContentText(title + " — toca para responder")
                .setContentIntent(openApp(c))
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_REMINDER)
                .build();
        try { c.getSystemService(NotificationManager.class).notify(ID_CONFIRM, n); } catch (Exception ignored) {}
    }

    /** Tells the user (who may be in Brave or another app) that the task finished. */
    public static void notifyDone(Context c) {
        channels(c);
        Notification n = new Notification.Builder(c, CH_CONFIRM)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Mobile Assistant terminó la tarea")
                .setContentText("Toca para ver la respuesta")
                .setContentIntent(openApp(c))
                .setAutoCancel(true)
                .build();
        try { c.getSystemService(NotificationManager.class).notify(ID_CONFIRM, n); } catch (Exception ignored) {}
    }

    public static void cancelConfirm(Context c) {
        c.getSystemService(NotificationManager.class).cancel(ID_CONFIRM);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        channels(this);
        Notification n = new Notification.Builder(this, CH_WORK)
                .setSmallIcon(android.R.drawable.ic_popup_sync)
                .setContentTitle("Mobile Assistant")
                .setContentText("Trabajando en tu tarea…")
                .setContentIntent(openApp(this))
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            startForeground(ID_WORK, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else
            startForeground(ID_WORK, n);
        PowerManager pm = getSystemService(PowerManager.class);
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MobileAssistant:agent");
        wake.acquire(30 * 60 * 1000L);
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm != null) {
            wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "MobileAssistant:wifi");
            wifi.acquire();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) { return START_NOT_STICKY; }

    @Override
    public void onDestroy() {
        if (wake != null && wake.isHeld()) wake.release();
        if (wifi != null && wifi.isHeld()) wifi.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
