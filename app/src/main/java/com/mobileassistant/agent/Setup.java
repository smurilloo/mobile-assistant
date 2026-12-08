package com.mobileassistant.agent;

import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.PowerManager;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Checklist of everything the assistant needs on the phone, with the exact settings page to fix each item.
 * Used both by the in-app "Configuración necesaria" screen and by the agent's setup tool.
 */
public final class Setup {

    public static final class Item {
        public final String id, title, howTo;
        public final boolean ok, critical;
        Item(String id, String title, boolean ok, boolean critical, String howTo) {
            this.id = id; this.title = title; this.ok = ok; this.critical = critical; this.howTo = howTo;
        }
    }

    static boolean isXiaomi() {
        String m = (Build.MANUFACTURER + " " + Build.BRAND).toLowerCase(Locale.ROOT);
        return m.contains("xiaomi") || m.contains("redmi") || m.contains("poco");
    }

    private static boolean installed(Context c, String pkg) {
        try { c.getPackageManager().getPackageInfo(pkg, 0); return true; } catch (Exception e) { return false; }
    }

    public static List<Item> check(Context c) {
        List<Item> out = new ArrayList<>();
        boolean a11y = ScreenService.get() != null;
        String restricted = Build.VERSION.SDK_INT >= 33
                ? " If Android shows 'Restricted setting' / 'Ajuste restringido': open 'restricted' first "
                + "(App info > ⋮ menu top-right > 'Allow restricted settings' / 'Permitir ajustes restringidos'), then come back."
                : "";
        out.add(new Item("accessibility", "Control de pantalla (servicio de accesibilidad)", a11y, true,
                "Settings > Accessibility > Downloaded apps / Installed services > 'Mobile Assistant: control de pantalla' > ON."
                        + restricted));
        if (Build.VERSION.SDK_INT >= 33)
            out.add(new Item("restricted", "Permitir ajustes restringidos (Android 13+, apps instaladas desde APK)", a11y, true,
                    "App info of Mobile Assistant > ⋮ menu (top-right) > 'Allow restricted settings'. "
                            + "If the menu has no such option it is already allowed."));
        boolean brave = installed(c, "com.brave.browser");
        out.add(new Item("screen_apps", "Brave autorizado para control de pantalla",
                !brave || Prefs.screenAppAllowed(c, "com.brave.browser"), true,
                "Open Mobile Assistant Settings > 'Apps autorizadas' and check Brave (or use screen_control_settings allow_app)."));
        out.add(new Item("screenshot", "Pantallazos para analizar imágenes (Android 11+)",
                Build.VERSION.SDK_INT >= 30 && a11y, false,
                Build.VERSION.SDK_INT >= 30 ? "Works automatically once screen control is ON."
                        : "Not available: needs Android 11 or newer."));
        out.add(new Item("notification_access", "Acceso a notificaciones (alertas de sonido: llamadas de WhatsApp, etc.)",
                Alerts.accessGranted(c), false,
                "Settings > Notification access / Acceso a notificaciones (Device & app notifications) > "
                        + "'Mobile Assistant: alertas de sonido' > ON." + restricted));
        boolean battery = c.getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(c.getPackageName());
        out.add(new Item("battery", "Sin restricciones de batería (que Android no apague el asistente)", battery, true,
                "Allow 'Don't optimize' / 'Sin restricciones' for Mobile Assistant."));
        if (isXiaomi())
            out.add(new Item("autostart", "Inicio automático (Xiaomi/HyperOS) — revisar manualmente", false, false,
                    "Security app > Permissions > Autostart > enable Mobile Assistant. Xiaomi otherwise turns off the "
                            + "accessibility service when the app is closed. Android does not let apps read this setting."));
        out.add(new Item("notifications", "Notificaciones (avisos de confirmación y tarea terminada)",
                c.getSystemService(NotificationManager.class).areNotificationsEnabled(), false,
                "Allow notifications for Mobile Assistant."));
        out.add(new Item("all_files", "Acceso a todos los archivos (/sdcard)",
                Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager(), false,
                "Allow 'Manage all files' for Mobile Assistant."));
        out.add(new Item("install_updates", "Instalar actualizaciones desde la app",
                c.getPackageManager().canRequestPackageInstalls(), false,
                "Allow 'Install unknown apps' / 'Permitir de esta fuente' for Mobile Assistant."));
        out.add(new Item("api_key", "API key del proveedor LLM", !Prefs.key(c, Prefs.provider(c)).isEmpty()
                || Prefs.provider(c).equals("custom"), true, "Open Mobile Assistant Settings and paste the API key."));
        return out;
    }

    public static String report(Context c) {
        StringBuilder sb = new StringBuilder("Setup checklist:\n");
        for (Item i : check(c)) {
            sb.append(i.ok ? "[OK] " : (i.critical ? "[MISSING] " : "[optional/missing] ")).append(i.id).append(" — ").append(i.title);
            if (!i.ok) sb.append("\n      fix: ").append(i.howTo);
            sb.append('\n');
        }
        sb.append("Use setup(action='open', item=<id>) to open the exact settings page, then guide the user step by step.");
        return sb.toString();
    }

    private static Intent appDetails(Context c) {
        return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + c.getPackageName()));
    }

    /** Opens the settings page that fixes the given item. Returns a short description of what was opened. */
    public static String open(Context c, String id) {
        Intent i;
        String what;
        switch (id) {
            case "accessibility":
                if (ScreenService.enableWithSecureSettings(c)) return "Enabled automatically (WRITE_SECURE_SETTINGS).";
                i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
                what = "Accessibility settings";
                break;
            case "notification_access":
                if (Alerts.enableWithSecureSettings(c)) return "Enabled automatically (WRITE_SECURE_SETTINGS).";
                i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
                what = "Notification access settings";
                break;
            case "restricted":
            case "autostart_fallback":
                i = appDetails(c);
                what = "App info of Mobile Assistant";
                break;
            case "screen_apps":
                i = new Intent(c, SettingsActivity.class);
                what = "Mobile Assistant settings (Apps autorizadas)";
                break;
            case "battery":
                i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + c.getPackageName()));
                what = "Battery optimization request";
                break;
            case "autostart":
                i = new Intent().setComponent(new ComponentName("com.miui.securitycenter",
                        "com.miui.permcenter.autostart.AutoStartManagementActivity"));
                what = "Xiaomi Autostart manager";
                break;
            case "notifications":
                i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.getPackageName());
                what = "Notification settings";
                break;
            case "all_files":
                i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + c.getPackageName()));
                what = "All files access";
                break;
            case "install_updates":
                i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + c.getPackageName()));
                what = "Install unknown apps";
                break;
            case "api_key":
                i = new Intent(c, SettingsActivity.class);
                what = "Mobile Assistant settings";
                break;
            default:
                return "ERROR: unknown item '" + id + "'";
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            c.startActivity(i);
        } catch (Exception e) {
            Intent fb = appDetails(c).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(fb);
            what = "App info (the specific page is not available on this phone)";
        }
        return "Opened: " + what;
    }

    private Setup() {}
}
