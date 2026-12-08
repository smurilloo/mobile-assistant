package com.mobileassistant.agent;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** "Detener" button / tap on the alarm notification. */
public class AlertStopReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) { Alerts.Player.stop(); }
}
