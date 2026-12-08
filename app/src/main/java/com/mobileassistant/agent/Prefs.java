package com.mobileassistant.agent;

import android.content.Context;
import android.content.SharedPreferences;

/** Per-provider settings: API key, model and base URL are stored separately for each provider. */
public final class Prefs {
    private static SharedPreferences sp(Context c) { return c.getSharedPreferences("settings", Context.MODE_PRIVATE); }

    public static String provider(Context c) { return sp(c).getString("provider", Providers.DEFAULT_ID); }
    public static void setProvider(Context c, String id) { sp(c).edit().putString("provider", id).apply(); }

    /** Copies a key built into this APK into storage, so later updates without a built-in key keep working. */
    public static void migrate(Context c) {
        if (!sp(c).contains("key_openrouter") && !BuildConfig.DEFAULT_OPENROUTER_KEY.isEmpty())
            sp(c).edit().putString("key_openrouter", BuildConfig.DEFAULT_OPENROUTER_KEY).apply();
    }

    public static String key(Context c, String id) {
        String k = sp(c).getString("key_" + id, null);
        if (k == null && id.equals("openrouter")) k = BuildConfig.DEFAULT_OPENROUTER_KEY;
        return k == null ? "" : k.trim();
    }
    public static String model(Context c, String id) {
        String m = sp(c).getString("model_" + id, "");
        return m.isEmpty() ? Providers.get(id).defaultModel : m.trim();
    }
    public static String baseUrl(Context c, String id) {
        String u = sp(c).getString("url_" + id, "");
        return u.isEmpty() ? Providers.get(id).baseUrl : u.trim();
    }
    public static void save(Context c, String id, String key, String model, String url) {
        sp(c).edit().putString("key_" + id, key.trim()).putString("model_" + id, model.trim())
                .putString("url_" + id, url.trim()).apply();
    }

    /** Model used for screenshots/images. OpenRouter default: free NVIDIA Nemotron VL. */
    public static String visionModel(Context c, String id) {
        String m = sp(c).getString("vmodel_" + id, "");
        if (!m.isEmpty()) return m.trim();
        return id.equals("openrouter") ? "nvidia/nemotron-3.5-super-vl:free" : model(c, id);
    }
    public static void setVisionModel(Context c, String id, String m) { sp(c).edit().putString("vmodel_" + id, m.trim()).apply(); }

    public static boolean confirmAllShell(Context c) { return sp(c).getBoolean("confirm_all_shell", false); }
    public static void setConfirmAllShell(Context c, boolean v) { sp(c).edit().putBoolean("confirm_all_shell", v).apply(); }

    // ---- screen control allow-list (apps where the agent may read/tap/type) ----
    public static final String[] DEFAULT_SCREEN_APPS = {"com.brave.browser"};

    public static java.util.Set<String> screenApps(Context c) {
        java.util.Set<String> def = new java.util.HashSet<>(java.util.Arrays.asList(DEFAULT_SCREEN_APPS));
        return new java.util.HashSet<>(sp(c).getStringSet("screen_apps", def));
    }
    public static void setScreenApps(Context c, java.util.Set<String> apps) {
        sp(c).edit().putStringSet("screen_apps", new java.util.HashSet<>(apps)).apply();
    }
    public static boolean screenAppAllowed(Context c, String pkg) {
        return pkg != null && (pkg.equals(c.getPackageName()) || screenApps(c).contains(pkg));
    }

    public static int maxSteps(Context c) { return sp(c).getInt("max_steps", 25); }
    public static void setMaxSteps(Context c, int v) { sp(c).edit().putInt("max_steps", v).apply(); }

    private Prefs() {}
}
