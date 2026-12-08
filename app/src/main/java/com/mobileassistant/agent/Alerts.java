package com.mobileassistant.agent;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.Normalizer;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Sound alerts: rules that watch notifications of other apps (e.g. a WhatsApp call from a contact) and play a loud
 * alarm through the phone speaker, even when the phone is on silent. Rules are evaluated by {@link AlertListener};
 * notification contents are only checked against the rules, never stored or sent anywhere.
 */
public final class Alerts {

    /** Pseudo package meaning "the phone's own dialer" (normal phone calls). */
    public static final String PHONE = "phone";
    static final Set<String> DIALERS = new HashSet<>(Arrays.asList(
            "com.android.dialer", "com.google.android.dialer", "com.android.incallui", "com.android.server.telecom",
            "com.samsung.android.dialer", "com.samsung.android.incallui", "com.android.phone", "com.miui.voip"));

    public static final String[] EVENTS = {"call", "missed_call", "message", "any"};

    private static final Pattern INCOMING = Pattern.compile("entrante|incoming|te esta llamando|is calling|llamada de voz|videollamada|voice call|video call");
    private static final Pattern NOT_RINGING = Pattern.compile("en curso|ongoing|(?<!esta )llamando|(?<!is )calling|saliente|outgoing|perdida|missed|finalizada|ended|sin contestar|unanswered");
    private static final Pattern MISSED = Pattern.compile("perdida|missed|sin contestar|unanswered|no contestada");

    // ------------------------------------------------------------------ rules storage

    private static SharedPreferences sp(Context c) { return c.getSharedPreferences("alerts", Context.MODE_PRIVATE); }

    public static JSONArray rules(Context c) {
        try { return new JSONArray(sp(c).getString("rules", "[]")); } catch (Exception e) { return new JSONArray(); }
    }

    private static void saveRules(Context c, JSONArray a) { sp(c).edit().putString("rules", a.toString()).apply(); }

    public static JSONObject add(Context c, String app, String event, String contact, String keyword,
                                 int seconds, boolean onlySilent, String label) throws Exception {
        JSONArray a = rules(c);
        int id = sp(c).getInt("next_id", 1);
        sp(c).edit().putInt("next_id", id + 1).apply();
        JSONObject r = new JSONObject()
                .put("id", id).put("app", app).put("event", event)
                .put("contact", contact == null ? "" : contact.trim())
                .put("keyword", keyword == null ? "" : keyword.trim())
                .put("seconds", Math.max(5, Math.min(300, seconds)))
                .put("only_silent", onlySilent)
                .put("label", label == null ? "" : label.trim())
                .put("enabled", true)
                .put("created", System.currentTimeMillis());
        a.put(r);
        saveRules(c, a);
        return r;
    }

    public static boolean remove(Context c, int id) {
        JSONArray a = rules(c), out = new JSONArray();
        boolean found = false;
        for (int i = 0; i < a.length(); i++) {
            JSONObject r = a.optJSONObject(i);
            if (r.optInt("id") == id) found = true; else out.put(r);
        }
        if (found) saveRules(c, out);
        return found;
    }

    public static boolean setEnabled(Context c, int id, boolean on) {
        JSONArray a = rules(c);
        for (int i = 0; i < a.length(); i++) {
            JSONObject r = a.optJSONObject(i);
            if (r.optInt("id") == id) {
                try { r.put("enabled", on); } catch (Exception ignored) {}
                saveRules(c, a);
                return true;
            }
        }
        return false;
    }

    public static JSONObject find(Context c, int id) {
        JSONArray a = rules(c);
        for (int i = 0; i < a.length(); i++) if (a.optJSONObject(i).optInt("id") == id) return a.optJSONObject(i);
        return null;
    }

    static String appName(Context c, String pkg) {
        if (PHONE.equals(pkg)) return "Teléfono (llamadas normales)";
        if ("*".equals(pkg)) return "cualquier app";
        try {
            return String.valueOf(c.getPackageManager().getApplicationLabel(c.getPackageManager().getApplicationInfo(pkg, 0)));
        } catch (Exception e) { return pkg; }
    }

    /** One-line Spanish description of a rule, for the user. */
    public static String describe(Context c, JSONObject r) {
        String ev;
        switch (r.optString("event")) {
            case "call": ev = "llamada entrante"; break;
            case "missed_call": ev = "llamada perdida"; break;
            case "message": ev = "mensaje"; break;
            default: ev = "cualquier notificación"; break;
        }
        StringBuilder sb = new StringBuilder("#").append(r.optInt("id")).append(" ")
                .append(r.optBoolean("enabled", true) ? "" : "[pausada] ")
                .append(ev).append(" de ").append(appName(c, r.optString("app")));
        if (!r.optString("contact").isEmpty()) sb.append(", contacto «").append(r.optString("contact")).append("»");
        if (!r.optString("keyword").isEmpty()) sb.append(", texto «").append(r.optString("keyword")).append("»");
        sb.append(" → alarma ").append(r.optInt("seconds", 30)).append(" s");
        sb.append(r.optBoolean("only_silent", true) ? " (solo si el móvil está en silencio/vibración/No molestar)" : " (siempre)");
        long last = r.optLong("last_fired", 0);
        if (last > 0) sb.append("; última vez ").append(new SimpleDateFormat("dd/MM HH:mm", Locale.US).format(new Date(last)));
        return sb.toString();
    }

    // ------------------------------------------------------------------ notification access

    public static ComponentName listener(Context c) { return new ComponentName(c, AlertListener.class); }

    public static boolean accessGranted(Context c) {
        if (Build.VERSION.SDK_INT >= 27)
            return c.getSystemService(NotificationManager.class).isNotificationListenerAccessGranted(listener(c));
        String s = Settings.Secure.getString(c.getContentResolver(), "enabled_notification_listeners");
        return s != null && s.contains(listener(c).flattenToString());
    }

    /** Grants notification access without the Settings page; only works after adb granted WRITE_SECURE_SETTINGS. */
    public static boolean enableWithSecureSettings(Context c) {
        if (c.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") != 0) return false;
        try {
            String me = listener(c).flattenToString();
            String cur = Settings.Secure.getString(c.getContentResolver(), "enabled_notification_listeners");
            if (cur == null || cur.isEmpty()) cur = me;
            else if (!cur.contains(me)) cur = cur + ":" + me;
            Settings.Secure.putString(c.getContentResolver(), "enabled_notification_listeners", cur);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ matching

    static String norm(String s) {
        if (s == null) return "";
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    }

    private static boolean appMatches(String rulePkg, String pkg) {
        if ("*".equals(rulePkg)) return true;
        if (PHONE.equals(rulePkg)) return DIALERS.contains(pkg);
        return rulePkg.equals(pkg);
    }

    static String text(Notification n) {
        Bundle e = n.extras;
        if (e == null) return "";
        StringBuilder sb = new StringBuilder();
        for (String k : new String[]{Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_BIG_TEXT,
                Notification.EXTRA_SUB_TEXT, Notification.EXTRA_CONVERSATION_TITLE}) {
            CharSequence v = e.getCharSequence(k);
            if (v != null) sb.append(v).append(" \n");
        }
        if (n.tickerText != null) sb.append(n.tickerText);
        return sb.toString();
    }

    private static boolean eventMatches(String event, Notification n, String t) {
        boolean callCat = Notification.CATEGORY_CALL.equals(n.category);
        switch (event) {
            case "call":
                if (NOT_RINGING.matcher(t).find()) return false;
                return INCOMING.matcher(t).find()
                        || (callCat && (n.fullScreenIntent != null || (n.actions != null && n.actions.length >= 2)));
            case "missed_call":
                return MISSED.matcher(t).find();
            case "message":
                if (callCat || (n.flags & Notification.FLAG_ONGOING_EVENT) != 0) return false;
                return Notification.CATEGORY_MESSAGE.equals(n.category) || n.category == null || n.category.isEmpty();
            default:
                return (n.flags & Notification.FLAG_ONGOING_EVENT) == 0 || callCat;
        }
    }

    /** Is the phone silenced (silent, vibrate or Do Not Disturb, or ring volume at 0)? */
    public static boolean phoneSilenced(Context c) {
        AudioManager am = c.getSystemService(AudioManager.class);
        if (am.getRingerMode() != AudioManager.RINGER_MODE_NORMAL) return true;
        if (am.getStreamVolume(AudioManager.STREAM_RING) == 0) return true;
        int f = c.getSystemService(NotificationManager.class).getCurrentInterruptionFilter();
        return f != NotificationManager.INTERRUPTION_FILTER_ALL && f != NotificationManager.INTERRUPTION_FILTER_UNKNOWN;
    }

    private static final Map<String, Long> recent = new HashMap<>();

    /** Called for every posted notification. Starts the alarm if a rule matches. */
    static void onPosted(Context c, StatusBarNotification sbn) {
        String pkg = sbn.getPackageName();
        if (pkg.equals(c.getPackageName())) return;
        Notification n = sbn.getNotification();
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
        JSONArray rules = rules(c);
        if (rules.length() == 0) return;
        String t = norm(text(n));
        String title = n.extras == null ? "" : String.valueOf(n.extras.getCharSequence(Notification.EXTRA_TITLE, ""));
        for (int i = 0; i < rules.length(); i++) {
            JSONObject r = rules.optJSONObject(i);
            if (r == null || !r.optBoolean("enabled", true)) continue;
            String event = r.optString("event", "any");
            if (!appMatches(r.optString("app"), pkg)) continue;
            if (!eventMatches(event, n, t)) continue;
            String contact = norm(r.optString("contact"));
            if (!contact.isEmpty() && !t.contains(contact)) continue;
            String kw = norm(r.optString("keyword"));
            if (!kw.isEmpty() && !t.contains(kw)) continue;
            if (r.optBoolean("only_silent", true) && !phoneSilenced(c)) continue;
            // Apps re-post the same call notification every few seconds: alert once per notification (and per rule).
            String dedupe = r.optInt("id") + "|" + sbn.getKey();
            long now = System.currentTimeMillis();
            long window = event.equals("call") ? 120_000 : 20_000;
            synchronized (recent) {
                Long prev = recent.get(dedupe);
                if (prev != null && now - prev < window) continue;
                if (!event.equals("call")) {
                    Long prevRule = recent.get("rule|" + r.optInt("id"));
                    if (prevRule != null && now - prevRule < 20_000) continue;
                }
                if (recent.size() > 200) recent.clear();
                recent.put(dedupe, now);
                recent.put("rule|" + r.optInt("id"), now);
            }
            try { r.put("last_fired", now); saveRules(c, rules); } catch (Exception ignored) {}
            String what = event.equals("call") ? "Llamada de " : event.equals("missed_call") ? "Llamada perdida: " : "";
            Player.start(c, what + (title.isEmpty() ? appName(c, pkg) : title) + " (" + appName(c, pkg) + ")",
                    r.optInt("seconds", 30), event.equals("call") ? sbn.getKey() : null);
            return;
        }
    }

    /** Called when a notification goes away: an answered/rejected call stops its alarm. */
    static void onRemoved(StatusBarNotification sbn) {
        Player.stopIfKey(sbn.getKey());
    }

    // ------------------------------------------------------------------ alarm player

    public static final class Player {
        private static final String CH = "sound_alerts";
        private static final int NOTIF_ID = 40;
        private static MediaPlayer mp;
        private static String key;
        private static int savedVolume = -1;
        private static BroadcastReceiver unlock;
        private static Context app;
        private static final Handler h = new Handler(Looper.getMainLooper());
        private static final Runnable timeout = Player::stop;

        public static synchronized boolean playing() { return mp != null; }

        public static void start(Context c, String message, int seconds, String notifKey) {
            h.post(() -> startOnMain(c.getApplicationContext(), message, seconds, notifKey));
        }

        private static synchronized void startOnMain(Context c, String message, int seconds, String notifKey) {
            stopInternal();
            app = c;
            key = notifKey;
            AudioManager am = c.getSystemService(AudioManager.class);
            try {
                savedVolume = am.getStreamVolume(AudioManager.STREAM_ALARM);
                am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0);
            } catch (Exception e) { savedVolume = -1; }
            Uri uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
            if (uri == null) uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
            if (uri == null) uri = Settings.System.DEFAULT_RINGTONE_URI;
            try {
                MediaPlayer p = new MediaPlayer();
                p.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
                p.setWakeMode(c, PowerManager.PARTIAL_WAKE_LOCK);
                p.setDataSource(c, uri);
                p.setLooping(true);
                p.prepare();
                p.start();
                mp = p;
            } catch (Exception e) {
                try { // last resort: the alarm tone bundled with Android
                    MediaPlayer p = MediaPlayer.create(c, Settings.System.DEFAULT_ALARM_ALERT_URI);
                    if (p != null) { p.setLooping(true); p.start(); mp = p; }
                } catch (Exception ignored) {}
            }
            try {
                Vibrator v = c.getSystemService(Vibrator.class);
                if (v != null) v.vibrate(VibrationEffect.createWaveform(new long[]{0, 800, 600}, 0),
                        new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build());
            } catch (Exception ignored) {}
            notifyAlert(c, message);
            // Unlocking the phone means the user noticed: stop.
            unlock = new BroadcastReceiver() {
                @Override public void onReceive(Context ctx, Intent i) { stop(); }
            };
            try { c.registerReceiver(unlock, new IntentFilter(Intent.ACTION_USER_PRESENT)); } catch (Exception ignored) { unlock = null; }
            h.removeCallbacks(timeout);
            h.postDelayed(timeout, Math.max(5, seconds) * 1000L);
        }

        private static void notifyAlert(Context c, String message) {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            NotificationChannel ch = new NotificationChannel(CH, "Alertas de sonido", NotificationManager.IMPORTANCE_HIGH);
            ch.setSound(null, null); // the alarm is played by the app itself
            nm.createNotificationChannel(ch);
            PendingIntent stopPi = PendingIntent.getBroadcast(c, 40, new Intent(c, AlertStopReceiver.class),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification n = new Notification.Builder(c, CH)
                    .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                    .setContentTitle("🔔 " + message)
                    .setContentText("Toca para detener la alarma")
                    .setContentIntent(stopPi)
                    .setDeleteIntent(stopPi)
                    .addAction(new Notification.Action.Builder(null, "Detener", stopPi).build())
                    .setCategory(Notification.CATEGORY_ALARM)
                    .setAutoCancel(true)
                    .build();
            try { nm.notify(NOTIF_ID, n); } catch (Exception ignored) {}
        }

        static synchronized void stopIfKey(String k) {
            if (key != null && key.equals(k)) h.post(Player::stop);
        }

        public static synchronized void stop() {
            Context c = app;
            stopInternal();
            if (c != null) try { c.getSystemService(NotificationManager.class).cancel(NOTIF_ID); } catch (Exception ignored) {}
        }

        private static void stopInternal() {
            h.removeCallbacks(timeout);
            if (mp != null) {
                try { mp.stop(); } catch (Exception ignored) {}
                try { mp.release(); } catch (Exception ignored) {}
                mp = null;
            }
            key = null;
            Context c = app;
            if (c == null) return;
            try { Vibrator v = c.getSystemService(Vibrator.class); if (v != null) v.cancel(); } catch (Exception ignored) {}
            if (unlock != null) { try { c.unregisterReceiver(unlock); } catch (Exception ignored) {} unlock = null; }
            if (savedVolume >= 0) {
                try { c.getSystemService(AudioManager.class).setStreamVolume(AudioManager.STREAM_ALARM, savedVolume, 0); } catch (Exception ignored) {}
                savedVolume = -1;
            }
        }
    }

    // ------------------------------------------------------------------ tool for the agent

    static String status(Context c) {
        StringBuilder sb = new StringBuilder("Notification access (needed to watch other apps): ")
                .append(accessGranted(c) ? "GRANTED" : "MISSING — call setup(action='open', item='notification_access') and guide the user")
                .append("\nPhone now: ").append(phoneSilenced(c) ? "silenced (silent/vibrate/DND)" : "ringer normal")
                .append("\nAlarm playing: ").append(Player.playing() ? "yes" : "no").append("\nRules:\n");
        JSONArray a = rules(c);
        if (a.length() == 0) sb.append("(none)\n");
        for (int i = 0; i < a.length(); i++) sb.append("- ").append(describe(c, a.optJSONObject(i))).append('\n');
        return sb.toString().trim();
    }

    private Alerts() {}
}
