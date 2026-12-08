package com.mobileassistant.agent;

import android.accessibilityservice.AccessibilityService;
import android.content.ContentResolver;
import android.content.Context;
import android.provider.Settings;
import android.view.accessibility.AccessibilityEvent;

/** Accessibility service that lets the agent read the screen and tap/type/swipe in authorized apps. */
public class ScreenService extends AccessibilityService {
    private static volatile ScreenService instance;

    public static ScreenService get() { return instance; }

    /**
     * Turns this service on without the user going to Settings. Only works if the user granted
     * WRITE_SECURE_SETTINGS once from a computer:
     * adb shell pm grant com.mobileassistant.agent android.permission.WRITE_SECURE_SETTINGS
     */
    public static boolean enableWithSecureSettings(Context c) {
        if (c.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") != 0) return false;
        try {
            ContentResolver cr = c.getContentResolver();
            String me = c.getPackageName() + "/" + ScreenService.class.getName();
            String cur = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (cur == null || cur.isEmpty()) cur = me;
            else if (!cur.contains(me)) cur = cur + ":" + me;
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, cur);
            Settings.Secure.putString(cr, Settings.Secure.ACCESSIBILITY_ENABLED, "1");
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @Override protected void onServiceConnected() { instance = this; }
    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}
    @Override public void onInterrupt() {}
    @Override public void onDestroy() { instance = null; super.onDestroy(); }
}
