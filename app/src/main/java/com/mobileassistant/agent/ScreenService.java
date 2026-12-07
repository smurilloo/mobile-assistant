package com.mobileassistant.agent;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;

/** Accessibility service that lets the agent read the screen and tap/type/swipe in other apps. */
public class ScreenService extends AccessibilityService {
    private static volatile ScreenService instance;

    public static ScreenService get() { return instance; }

    @Override protected void onServiceConnected() { instance = this; }
    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}
    @Override public void onInterrupt() {}
    @Override public void onDestroy() { instance = null; super.onDestroy(); }
}
