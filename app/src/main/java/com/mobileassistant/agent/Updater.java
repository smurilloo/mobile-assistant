package com.mobileassistant.agent;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Self-update from the latest GitHub release of {@link BuildConfig#UPDATE_REPO}. */
public final class Updater {

    public static final class Release {
        public String tag, notes, apkUrl;
        public long size;
    }

    public interface Progress { void onProgress(long done, long total); }

    public static Release latest() throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(
                "https://api.github.com/repos/" + BuildConfig.UPDATE_REPO + "/releases/latest").openConnection();
        con.setConnectTimeout(20000);
        con.setReadTimeout(30000);
        con.setRequestProperty("Accept", "application/vnd.github+json");
        con.setRequestProperty("User-Agent", "MobileAssistant-Updater");
        try {
            int code = con.getResponseCode();
            if (code == 404) throw new Exception("El repositorio aún no tiene releases publicados.");
            String body = LlmClient.readAll(code >= 400 ? con.getErrorStream() : con.getInputStream());
            if (code >= 400) throw new Exception("GitHub HTTP " + code + ": " + LlmClient.shorten(body, 200));
            JSONObject j = new JSONObject(body);
            Release r = new Release();
            r.tag = j.optString("tag_name");
            r.notes = j.optString("body", "");
            JSONArray assets = j.optJSONArray("assets");
            if (assets != null) for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.getJSONObject(i);
                if (a.optString("name").toLowerCase().endsWith(".apk")) {
                    r.apkUrl = a.optString("browser_download_url");
                    r.size = a.optLong("size");
                    break;
                }
            }
            if (r.apkUrl == null) throw new Exception("El release " + r.tag + " no contiene un .apk");
            return r;
        } finally {
            con.disconnect();
        }
    }

    /** True if version tag a (e.g. "v1.2.0") is newer than b ("1.1"). */
    public static boolean isNewer(String a, String b) {
        String[] x = a.replaceAll("[^0-9.]", "").split("\\.");
        String[] y = b.replaceAll("[^0-9.]", "").split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length && !x[i].isEmpty() ? Integer.parseInt(x[i]) : 0;
            int q = i < y.length && !y[i].isEmpty() ? Integer.parseInt(y[i]) : 0;
            if (p != q) return p > q;
        }
        return false;
    }

    public static File download(Context c, Release r, Progress progress) throws Exception {
        File out = new File(c.getCacheDir(), "update.apk");
        HttpURLConnection con = (HttpURLConnection) new URL(r.apkUrl).openConnection();
        con.setInstanceFollowRedirects(true);
        con.setConnectTimeout(20000);
        con.setReadTimeout(60000);
        con.setRequestProperty("User-Agent", "MobileAssistant-Updater");
        try {
            int code = con.getResponseCode();
            if (code >= 400) throw new Exception("Descarga falló: HTTP " + code);
            long total = con.getContentLengthLong() > 0 ? con.getContentLengthLong() : r.size;
            try (InputStream in = con.getInputStream(); OutputStream os = new FileOutputStream(out)) {
                byte[] buf = new byte[65536];
                long done = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    os.write(buf, 0, n);
                    done += n;
                    progress.onProgress(done, total);
                }
            }
        } finally {
            con.disconnect();
        }
        return out;
    }

    /** Hands the APK to the system installer; {@link InstallReceiver} shows the confirmation screen. */
    public static void install(Context c, File apk) throws Exception {
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(c.getPackageName());
        int id = pi.createSession(params);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (InputStream in = new FileInputStream(apk); OutputStream os = s.openWrite("update.apk", 0, apk.length())) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                s.fsync(os);
            }
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            PendingIntent done = PendingIntent.getBroadcast(c, id, new Intent(c, InstallReceiver.class), flags);
            s.commit(done.getIntentSender());
        }
    }

    private Updater() {}
}
