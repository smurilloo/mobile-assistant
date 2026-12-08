package com.mobileassistant.agent;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Environment;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tools the agent can call. Safety rule: nothing is deleted or overwritten without the user's
 * explicit approval through {@link Confirmer}.
 */
public class Tools {

    public interface Confirmer {
        /** Blocks until the user answers. Returns true only if the user allowed the action. */
        boolean confirm(String title, String detail);
    }

    private static final String UA =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36";

    /**
     * Shell commands that can delete, move or overwrite data. Any match requires confirmation.
     */
    private static final Pattern DESTRUCTIVE = Pattern.compile(
            "(^|[\\s;&|`(])(sudo\\s+)?(rm|rmdir|unlink|shred|dd|mkfs[.\\w]*|truncate|wipe|mv|format|fdisk|parted)(\\s|$)"
                    + "|\\s-delete\\b"
                    + "|\\bpm\\s+(uninstall|clear|disable)"
                    + "|\\bcmd\\s+package\\s+(uninstall|clear)"
                    + "|\\breboot\\b"
                    + "|\\bsed\\s+(-\\w*\\s+)*-i"
                    + "|(^|[^>&0-9])>(?!>)(?!\\s*&)(?!\\s*/dev/null)");

    private final Context ctx;
    private final Confirmer confirmer;
    private final ScreenTools screen;
    private File cwd;
    private volatile String userText = "";

    /** The user's current request, used to honour an explicitly named browser/app. */
    public void setUserText(String t) { userText = t == null ? "" : t; }

    public Tools(Context ctx, Confirmer confirmer) {
        this.ctx = ctx.getApplicationContext();
        this.confirmer = confirmer;
        this.screen = new ScreenTools(this.ctx, confirmer);
        ChessTools.init(this.ctx);
        File ext = Environment.getExternalStorageDirectory();
        this.cwd = (ext != null && ext.canRead()) ? ext : ctx.getFilesDir();
    }

    public String cwd() { return cwd.getAbsolutePath(); }

    // ------------------------------------------------------------------ definitions

    private static JSONObject fn(String name, String desc, JSONObject props, String... required) throws Exception {
        JSONObject params = new JSONObject();
        params.put("type", "object");
        params.put("properties", props);
        params.put("required", new JSONArray(Arrays.asList(required)));
        JSONObject f = new JSONObject();
        f.put("name", name);
        f.put("description", desc);
        f.put("parameters", params);
        return new JSONObject().put("type", "function").put("function", f);
    }

    private static JSONObject prop(String type, String desc) throws Exception {
        return new JSONObject().put("type", type).put("description", desc);
    }

    public static JSONArray definitions() {
        try {
            JSONArray a = new JSONArray();
            a.put(fn("run_shell",
                    "Run a command in the Android shell (/system/bin/sh with toybox: ls, cat, grep, find, cp, mkdir, ps, df, du, getprop, date, ping, curl if present, etc.). "
                            + "Runs with this app's permissions (no root). The working directory persists between calls. "
                            + "Commands that delete, move or overwrite data are shown to the user for approval first.",
                    new JSONObject()
                            .put("command", prop("string", "The shell command to run"))
                            .put("timeout_seconds", prop("integer", "Max seconds to wait (default 60, max 600)")),
                    "command"));
            a.put(fn("read_file", "Read a text file from the phone.",
                    new JSONObject()
                            .put("path", prop("string", "Absolute path, or relative to the current directory"))
                            .put("max_chars", prop("integer", "Max characters to return (default 20000)")),
                    "path"));
            a.put(fn("write_file", "Create a text file or append to one. Overwriting an existing file asks the user first.",
                    new JSONObject()
                            .put("path", prop("string", "Absolute path, or relative to the current directory"))
                            .put("content", prop("string", "Text to write"))
                            .put("append", prop("boolean", "Append instead of overwriting (default false)")),
                    "path", "content"));
            a.put(fn("list_dir", "List a directory with sizes and dates.",
                    new JSONObject().put("path", prop("string", "Directory path (default: current directory)"))));
            a.put(fn("delete_path", "Delete a file or directory. ALWAYS asks the user for approval; never delete by other means.",
                    new JSONObject()
                            .put("path", prop("string", "File or directory to delete"))
                            .put("reason", prop("string", "Why it should be deleted, shown to the user")),
                    "path", "reason"));
            a.put(fn("web_search", "Search the web and return the top results (title, URL, snippet).",
                    new JSONObject()
                            .put("query", prop("string", "Search query"))
                            .put("max_results", prop("integer", "Default 8")),
                    "query"));
            a.put(fn("fetch_url", "Download a web page or API URL and return its readable text (HTML is converted to text).",
                    new JSONObject()
                            .put("url", prop("string", "http(s) URL"))
                            .put("max_chars", prop("integer", "Max characters to return (default 15000)")),
                    "url"));
            a.put(fn("open_url", "Open a URL (web page, YouTube, maps, tel:, mailto:…) so the user sees it. "
                            + "IMPORTANT: if the user names a browser or app (Brave, Chrome, Firefox…), pass it in 'app' — "
                            + "otherwise Android opens the default app (e.g. YouTube links open the YouTube app).",
                    new JSONObject()
                            .put("url", prop("string", "URL or URI to open"))
                            .put("app", prop("string", "Optional app that must open it: name (e.g. 'Brave') or package (com.brave.browser)")),
                    "url"));
            a.put(fn("list_apps", "List installed apps that can be launched (label | package).",
                    new JSONObject().put("filter", prop("string", "Optional text to filter by name or package"))));
            a.put(fn("launch_app", "Open an installed app by package name or app label.",
                    new JSONObject().put("app", prop("string", "Package name (com.example.app) or visible app name")), "app"));
            a.put(fn("screen_read",
                    "Read the elements on screen (index, type, text, center coordinates), including web-page text scrolled out "
                            + "of view (marked offscreen). Pass 'app' to bring that app (e.g. Brave) to the front first, keeping its "
                            + "current page. Pass 'filter' to list only elements containing a text. Text-only: for boards, images, "
                            + "videos or canvas use screen_capture.",
                    new JSONObject()
                            .put("app", prop("string", "Optional app to bring to front first, e.g. 'Brave'"))
                            .put("filter", prop("string", "Optional text to search for, e.g. 'Puzzle'"))
                            .put("wait_ms", prop("integer", "Wait before reading so the page loads (default 1500)"))));
            a.put(fn("screen_capture",
                    "Take a TEMPORARY screenshot of an authorized app (e.g. Brave) and have a vision model look at it, answering "
                            + "your question about the image. The screenshot is deleted right after. Use it when the user asks you "
                            + "to look at/analyze what is on screen, or when screen_read cannot see it (images, boards, charts, video).",
                    new JSONObject()
                            .put("question", prop("string", "What to look for or analyze in the image (be specific)"))
                            .put("app", prop("string", "Optional app to bring to front first, e.g. 'Brave'")),
                    "question"));
            a.put(fn("setup",
                    "Check and fix the phone configuration the assistant needs (screen control/accessibility, restricted settings, "
                            + "authorized apps, battery, Xiaomi autostart, notifications, files, updates, API key). "
                            + "action='check' lists what is OK/missing with how to fix it; action='open' with item=<id> opens the exact "
                            + "settings page so you can guide the user step by step.",
                    new JSONObject()
                            .put("action", prop("string", "check | open"))
                            .put("item", prop("string", "Item id from check, for action='open'")),
                    "action"));
            a.put(fn("screen_tap", "Tap an element on the screen: by index from the last screen_read, by its visible text, or by x,y coordinates.",
                    new JSONObject()
                            .put("index", prop("integer", "Element index from screen_read"))
                            .put("text", prop("string", "Visible text or description of the element"))
                            .put("x", prop("integer", "X coordinate in pixels"))
                            .put("y", prop("integer", "Y coordinate in pixels"))));
            a.put(fn("screen_type", "Type text into a text field on screen (the focused one, or the one matching 'target').",
                    new JSONObject()
                            .put("text", prop("string", "Text to type"))
                            .put("target", prop("string", "Optional: label/hint/id of the field"))
                            .put("submit", prop("boolean", "Press Enter/search after typing (default false)")),
                    "text"));
            a.put(fn("screen_scroll", "Scroll the screen.",
                    new JSONObject().put("direction", prop("string", "down (see content below), up, left or right")), "direction"));
            a.put(fn("press_key", "Press a system key: back, home, recents, notifications, quick_settings, lock_screen, screenshot.",
                    new JSONObject().put("key", prop("string", "Key name")), "key"));
            a.put(fn("screen_control_settings",
                    "Check or change screen control. Actions: 'status' (is it enabled, which apps are authorized), "
                            + "'enable' (turn the accessibility service on, or open the settings page and guide the user), "
                            + "'allow_app' (authorize an app for screen control; the user must approve), 'disallow_app'.",
                    new JSONObject()
                            .put("action", prop("string", "status | enable | allow_app | disallow_app"))
                            .put("app", prop("string", "App name or package for allow_app/disallow_app")),
                    "action"));
            a.put(fn("sound_alerts",
                    "Watch the phone's notifications and play a LOUD alarm through the speaker (even on silent) when something "
                            + "happens, e.g. 'warn me with sound when a WhatsApp contact calls me'. Actions: 'add' (create a rule; "
                            + "the user approves), 'list' (rules + whether notification access is granted), 'remove' (by id), "
                            + "'pause'/'resume' (by id), 'test' (play the alarm a few seconds), 'stop' (stop a ringing alarm). "
                            + "The alarm stops when the call notification goes away (answered/rejected), when the user unlocks "
                            + "the phone or taps 'Detener', or after 'seconds'. Needs notification access: if missing, guide the user "
                            + "with setup(action='open', item='notification_access').",
                    new JSONObject()
                            .put("action", prop("string", "add | list | remove | pause | resume | test | stop"))
                            .put("app", prop("string", "For add: app to watch, name or package ('WhatsApp' = com.whatsapp, "
                                    + "'phone' = normal phone calls, '*' = any app). Default WhatsApp."))
                            .put("event", prop("string", "For add: call (incoming call ringing) | missed_call | message | any. Default call."))
                            .put("contact", prop("string", "For add: only when this contact/name appears (as shown in the notification). Empty = anyone."))
                            .put("keyword", prop("string", "For add: only when the notification text contains this word"))
                            .put("seconds", prop("integer", "For add/test: max seconds the alarm sounds (default 30, max 300)"))
                            .put("only_when_silent", prop("boolean", "For add: only alarm when the phone is on silent/vibrate/Do Not Disturb (default true)"))
                            .put("id", prop("integer", "Rule id for remove/pause/resume")),
                    "action"));
            a.put(fn("chess_analyze",
                    "Analyze a chess position with an engine and return the best moves (multi-PV, with evaluation and lines). "
                            + "puzzle='screen' (use this when the user has a puzzle/board open, e.g. Lichess in Brave): finds the "
                            + "puzzle id on the page by itself, and if there is none, takes a temporary screenshot and reads the board. "
                            + "Also accepts a Lichess puzzle id (5 chars), URL (lichess.org/training/XXXXX) or 'daily', or any FEN.",
                    new JSONObject()
                            .put("puzzle", prop("string", "'screen', a Lichess puzzle id/URL, or 'daily'"))
                            .put("app", prop("string", "With puzzle='screen': app showing the board (default Brave)"))
                            .put("fen", prop("string", "FEN of the position (if not a Lichess puzzle)"))
                            .put("moves_played", prop("integer", "For puzzles: how many solution moves (both sides) were already played on the board (default 0)"))
                            .put("top", prop("integer", "How many best moves to return (default 4, max 5)"))
                            .put("seconds", prop("integer", "Engine thinking time (default 12, max 60). More = deeper and stronger."))));
            return a;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    // ------------------------------------------------------------------ dispatch

    public String execute(String name, JSONObject args) {
        try {
            switch (name) {
                case "run_shell": return runShell(args.getString("command"), args.optInt("timeout_seconds", 60));
                case "read_file": return readFile(args.getString("path"), args.optInt("max_chars", 20000));
                case "write_file": return writeFile(args.getString("path"), args.getString("content"), args.optBoolean("append", false));
                case "list_dir": return listDir(args.optString("path", ""));
                case "delete_path": return deletePath(args.getString("path"), args.optString("reason", ""));
                case "web_search": return webSearch(args.getString("query"), args.optInt("max_results", 8));
                case "fetch_url": return fetchUrl(args.getString("url"), args.optInt("max_chars", 15000));
                case "open_url": return openUrl(args.getString("url"), args.optString("app", ""));
                case "screen_read": {
                    String err = front(args.optString("app", ""));
                    return err != null ? err : screen.read(args.optInt("wait_ms", 1500), args.optString("filter", ""));
                }
                case "screen_capture": return screenCapture(args.getString("question"), args.optString("app", ""));
                case "setup": {
                    String act = args.getString("action");
                    if (act.equals("open")) return Setup.open(ctx, args.optString("item", "")) + "\n\n" + Setup.report(ctx);
                    return Setup.report(ctx);
                }
                case "screen_tap": return screen.tap(args.optInt("index", -1), args.optString("text", ""),
                        args.optInt("x", -1), args.optInt("y", -1));
                case "screen_type": return screen.type(args.getString("text"), args.optString("target", ""), args.optBoolean("submit", false));
                case "screen_scroll": return screen.swipe(args.optString("direction", "down"));
                case "press_key": return screen.key(args.getString("key"));
                case "screen_control_settings": return screenSettings(args.getString("action"), args.optString("app", ""));
                case "chess_analyze": {
                    String pz = args.optString("puzzle", "").trim();
                    String fen = args.optString("fen", "").trim();
                    if (pz.equalsIgnoreCase("screen") || (pz.isEmpty() && fen.isEmpty()))
                        return chessFromScreen(args.optString("app", ""), args.optInt("moves_played", 0), args.optInt("top", 4),
                                args.optInt("seconds", 0));
                    return ChessTools.analyze(pz, fen, args.optInt("moves_played", 0), args.optInt("top", 4), args.optInt("seconds", 0));
                }
                case "sound_alerts": return soundAlerts(args);
                case "list_apps": return listApps(args.optString("filter", ""));
                case "launch_app": return launchApp(args.getString("app"));
                default: return "ERROR: unknown tool '" + name + "'";
            }
        } catch (Exception e) {
            return "ERROR: " + e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    private File resolve(String path) {
        if (path == null || path.trim().isEmpty()) return cwd;
        path = path.trim();
        if (path.equals("~")) return ctx.getFilesDir();
        if (path.startsWith("~/")) return new File(ctx.getFilesDir(), path.substring(2));
        File f = new File(path);
        return f.isAbsolute() ? f : new File(cwd, path);
    }

    // ------------------------------------------------------------------ shell

    public static boolean isDestructive(String cmd) {
        return DESTRUCTIVE.matcher(cmd).find();
    }

    private String runShell(String command, int timeout) throws Exception {
        timeout = Math.max(1, Math.min(timeout, 600));
        boolean destructive = isDestructive(command);
        if (destructive || Prefs.confirmAllShell(ctx)) {
            String title = destructive ? "⚠️ Comando que puede borrar/modificar datos" : "Ejecutar comando";
            if (!confirmer.confirm(title, "Directorio: " + cwd + "\n\n$ " + command)) {
                return "DENIED: the user did not allow this command. Do not try to achieve the same effect another way; ask the user instead.";
            }
        }
        // Track `cd` so the working directory persists between calls.
        String marker = "__CWD_MARKER__";
        String wrapped = command + "\n__rc=$?; echo; echo " + marker + "; pwd; exit $__rc";
        ProcessBuilder pb = new ProcessBuilder("sh", "-c", wrapped);
        pb.directory(cwd.isDirectory() ? cwd : ctx.getFilesDir());
        pb.redirectErrorStream(true);
        pb.environment().put("HOME", ctx.getFilesDir().getAbsolutePath());
        pb.environment().put("TMPDIR", ctx.getCacheDir().getAbsolutePath());
        Process p = pb.start();
        p.getOutputStream().close();
        StringBuilder out = new StringBuilder();
        Thread reader = new Thread(() -> {
            try (InputStream in = p.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    synchronized (out) {
                        if (out.length() < 200000) out.append(new String(buf, 0, n, StandardCharsets.UTF_8));
                    }
                }
            } catch (Exception ignored) {}
        });
        reader.start();
        boolean finished = p.waitFor(timeout, TimeUnit.SECONDS);
        if (!finished) p.destroyForcibly();
        reader.join(2000);
        String text;
        synchronized (out) { text = out.toString(); }
        int idx = text.lastIndexOf(marker);
        if (idx >= 0) {
            String newCwd = text.substring(idx + marker.length()).trim();
            File f = new File(newCwd);
            if (f.isDirectory()) cwd = f;
            text = text.substring(0, idx).replaceAll("\\n$", "");
        }
        String status = finished ? "exit code " + p.exitValue() : "TIMEOUT after " + timeout + "s (process killed)";
        return clip(text, 12000) + "\n[" + status + ", cwd=" + cwd + "]";
    }

    // ------------------------------------------------------------------ files

    private String readFile(String path, int max) throws Exception {
        File f = resolve(path);
        if (!f.exists()) return "ERROR: not found: " + f;
        if (f.isDirectory()) return listDir(f.getAbsolutePath());
        byte[] data;
        try (FileInputStream in = new FileInputStream(f)) {
            int len = (int) Math.min(f.length(), Math.max(max, 1000) * 4L);
            data = new byte[len];
            int off = 0, n;
            while (off < len && (n = in.read(data, off, len - off)) > 0) off += n;
            if (off < len) data = Arrays.copyOf(data, off);
        }
        String s = new String(data, StandardCharsets.UTF_8);
        return "File " + f + " (" + f.length() + " bytes):\n" + clip(s, max);
    }

    private String writeFile(String path, String content, boolean append) throws Exception {
        File f = resolve(path);
        if (f.isDirectory()) return "ERROR: is a directory: " + f;
        if (f.exists() && !append) {
            if (!confirmer.confirm("⚠️ Sobrescribir archivo",
                    "El archivo ya existe y su contenido será reemplazado:\n" + f + " (" + f.length() + " bytes)")) {
                return "DENIED: the user did not allow overwriting " + f + ". You may write to a different file name.";
            }
        }
        File parent = f.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(f, append), StandardCharsets.UTF_8)) {
            w.write(content);
        }
        return (append ? "Appended " : "Wrote ") + content.length() + " chars to " + f;
    }

    private String listDir(String path) {
        File d = resolve(path);
        if (!d.exists()) return "ERROR: not found: " + d;
        File[] files = d.listFiles();
        if (files == null) return "ERROR: cannot read " + d + " (permission denied? grant 'All files access' in the app menu)";
        Arrays.sort(files, (a, b) -> {
            if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
            return a.getName().compareToIgnoreCase(b.getName());
        });
        SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
        StringBuilder sb = new StringBuilder(d.getAbsolutePath()).append(" (").append(files.length).append(" entries)\n");
        int count = 0;
        for (File f : files) {
            if (++count > 500) { sb.append("… (truncated)\n"); break; }
            sb.append(f.isDirectory() ? "[DIR] " : "      ")
                    .append(f.getName())
                    .append(f.isDirectory() ? "/" : "  " + human(f.length()))
                    .append("  ").append(df.format(new Date(f.lastModified()))).append('\n');
        }
        return sb.toString();
    }

    private String deletePath(String path, String reason) {
        File f = resolve(path);
        if (!f.exists()) return "ERROR: not found: " + f;
        String what = f.isDirectory() ? "la carpeta (y TODO su contenido)" : "el archivo";
        String detail = "El asistente quiere borrar " + what + ":\n\n" + f
                + (f.isFile() ? " (" + human(f.length()) + ")" : "")
                + (reason.isEmpty() ? "" : "\n\nMotivo: " + reason)
                + "\n\nEsta acción no se puede deshacer.";
        if (!confirmer.confirm("🗑️ ¿Borrar?", detail)) {
            return "DENIED: the user did not allow deleting " + f + ". Do not retry or delete it another way.";
        }
        int[] n = {0};
        boolean ok = deleteRec(f, n);
        return (ok ? "Deleted " : "Partially deleted ") + f + " (" + n[0] + " items)";
    }

    private static boolean deleteRec(File f, int[] n) {
        boolean ok = true;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) ok &= deleteRec(k, n);
        }
        if (f.delete()) n[0]++; else ok = false;
        return ok;
    }

    // ------------------------------------------------------------------ web

    private static HttpURLConnection openHttp(String url) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(20000);
        con.setReadTimeout(40000);
        con.setInstanceFollowRedirects(true);
        con.setRequestProperty("User-Agent", UA);
        con.setRequestProperty("Accept-Language", "es,en;q=0.8");
        return con;
    }

    private static String httpGet(String url, int maxBytes) throws Exception {
        HttpURLConnection con = openHttp(url);
        try {
            int code = con.getResponseCode();
            InputStream in = code >= 400 ? con.getErrorStream() : con.getInputStream();
            if (in == null) return "";
            byte[] buf = new byte[16384];
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            int n;
            while ((n = in.read(buf)) > 0 && bo.size() < maxBytes) bo.write(buf, 0, n);
            in.close();
            String body = bo.toString("UTF-8");
            if (code >= 400) throw new Exception("HTTP " + code);
            return body;
        } finally {
            con.disconnect();
        }
    }

    private String webSearch(String query, int max) throws Exception {
        max = Math.max(1, Math.min(max, 15));
        String q = URLEncoder.encode(query, "UTF-8");
        List<String[]> results = new ArrayList<>();
        try {
            String html = httpGet("https://html.duckduckgo.com/html/?q=" + q, 1_500_000);
            Matcher m = Pattern.compile("class=\"result__a\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>(.*?)(?=class=\"result__a\"|$)",
                    Pattern.DOTALL).matcher(html);
            while (m.find() && results.size() < max) {
                String href = m.group(1).replace("&amp;", "&");
                Matcher u = Pattern.compile("uddg=([^&]+)").matcher(href);
                if (u.find()) href = URLDecoder.decode(u.group(1), "UTF-8");
                if (href.startsWith("//")) href = "https:" + href;
                if (href.contains("duckduckgo.com/y.js")) continue; // ads
                String snippet = "";
                Matcher s = Pattern.compile("class=\"result__snippet\"[^>]*>(.*?)</a>", Pattern.DOTALL).matcher(m.group(3));
                if (s.find()) snippet = htmlToText(s.group(1));
                results.add(new String[]{htmlToText(m.group(2)), href, snippet});
            }
        } catch (Exception ignored) {}
        if (results.isEmpty()) {
            String html = httpGet("https://www.bing.com/search?q=" + q, 1_500_000);
            Matcher m = Pattern.compile("<li class=\"b_algo\"(.*?)</li>", Pattern.DOTALL).matcher(html);
            while (m.find() && results.size() < max) {
                String block = m.group(1);
                Matcher a = Pattern.compile("<h2[^>]*>\\s*<a[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>", Pattern.DOTALL).matcher(block);
                if (!a.find()) continue;
                String snippet = "";
                Matcher p = Pattern.compile("<p[^>]*>(.*?)</p>", Pattern.DOTALL).matcher(block);
                if (p.find()) snippet = htmlToText(p.group(1));
                results.add(new String[]{htmlToText(a.group(2)), a.group(1).replace("&amp;", "&"), snippet});
            }
        }
        if (results.isEmpty()) return "No results (the search engine may have blocked the request). Try fetch_url on a specific site.";
        StringBuilder sb = new StringBuilder("Results for: " + query + "\n\n");
        int i = 1;
        for (String[] r : results) sb.append(i++).append(". ").append(r[0]).append("\n   ").append(r[1]).append("\n   ").append(r[2]).append("\n\n");
        return sb.toString();
    }

    private String fetchUrl(String url, int max) throws Exception {
        if (!url.matches("(?i)^https?://.*")) url = "https://" + url;
        HttpURLConnection con = openHttp(url);
        String type;
        String body;
        int code;
        try {
            code = con.getResponseCode();
            type = String.valueOf(con.getContentType());
            InputStream in = code >= 400 ? con.getErrorStream() : con.getInputStream();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            if (in != null) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0 && bo.size() < 3_000_000) bo.write(buf, 0, n);
                in.close();
            }
            body = bo.toString("UTF-8");
            url = con.getURL().toString();
        } finally {
            con.disconnect();
        }
        String text = type.contains("html") || body.trim().startsWith("<") ? htmlToText(body) : body;
        return "URL: " + url + "\nHTTP " + code + " (" + type + ")\n\n" + clip(text, max);
    }

    static String htmlToText(String html) {
        String s = html;
        Matcher t = Pattern.compile("<title[^>]*>(.*?)</title>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE).matcher(s);
        String title = t.find() ? t.group(1).trim() : "";
        s = s.replaceAll("(?is)<(script|style|noscript|svg|head|template)[^>]*>.*?</\\1>", " ");
        s = s.replaceAll("(?is)<!--.*?-->", " ");
        s = s.replaceAll("(?i)<a\\s[^>]*href=\"(https?://[^\"]+)\"[^>]*>", "[$1] ");
        s = s.replaceAll("(?i)<(br|/p|/div|/h[1-6]|/li|/tr|/section|/article|/header|/footer)[^>]*>", "\n");
        s = s.replaceAll("(?i)<li[^>]*>", "\n• ");
        s = s.replaceAll("<[^>]+>", " ");
        s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'");
        s = s.replaceAll("[ \\t\\x0B\\f\\r]+", " ").replaceAll("\\n\\s*\\n+", "\n\n").trim();
        // Drop link URLs when they make the text unreadably long.
        if (s.length() > 40000) s = s.replaceAll("\\[https?://[^\\]]+\\] ", "");
        return title.isEmpty() ? s : "Title: " + title + "\n\n" + s;
    }

    /** Browsers the user may name; used when the model forgets to pass 'app'. */
    private static final String[][] BROWSERS = {
            {"brave", "com.brave.browser"}, {"chrome", "com.android.chrome"}, {"firefox", "org.mozilla.firefox"},
            {"edge", "com.microsoft.emmx"}, {"opera", "com.opera.browser"}, {"vivaldi", "com.vivaldi.browser"},
            {"duckduckgo", "com.duckduckgo.mobile.android"}, {"samsung internet", "com.sec.android.app.sbrowser"},
            {"mi browser", "com.mi.globalbrowser"}, {"tor", "org.torproject.torbrowser"},
    };

    private boolean installed(String pkg) {
        try { ctx.getPackageManager().getPackageInfo(pkg, 0); return true; } catch (Exception e) { return false; }
    }

    private String browserNamedByUser() {
        String t = " " + userText.toLowerCase(Locale.ROOT) + " ";
        for (String[] b : BROWSERS) {
            if (Pattern.compile("\\b" + Pattern.quote(b[0]) + "\\b").matcher(t).find() && installed(b[1])) return b[1];
        }
        return null;
    }

    private String appLabel(String pkg) {
        try {
            PackageManager pm = ctx.getPackageManager();
            return String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
        } catch (Exception e) { return pkg; }
    }

    private String openUrl(String url, String app) {
        Uri uri = Uri.parse(url.contains(":") ? url : "https://" + url);
        PackageManager pm = ctx.getPackageManager();
        String pkg = null;
        if (app != null && !app.trim().isEmpty()) {
            pkg = resolvePackage(app.trim());
            if (pkg == null) return "ERROR: app '" + app + "' is not installed (use list_apps). Nothing was opened.";
        } else {
            pkg = browserNamedByUser();
        }
        Intent i = new Intent(Intent.ACTION_VIEW, uri);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (pkg != null) {
            i.setPackage(pkg);
            i.putExtra("create_new_tab", true);
            i.putExtra(android.provider.Browser.EXTRA_APPLICATION_ID, pkg);
            try {
                ctx.startActivity(i);
            } catch (android.content.ActivityNotFoundException e) {
                return "ERROR: " + appLabel(pkg) + " cannot open this URL. Nothing was opened.";
            }
            return "Opened " + uri + " in " + appLabel(pkg) + " (" + pkg + ")";
        }
        ResolveInfo ri = pm.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY);
        ctx.startActivity(i);
        String handler = ri == null || ri.activityInfo == null ? "the default app" : appLabel(ri.activityInfo.packageName);
        return "Opened " + uri + " with " + handler;
    }

    /** Package name for an app given as package or visible label (exact match first). */
    private String resolvePackage(String app) {
        if (installed(app)) return app;
        String a = app.toLowerCase(Locale.ROOT);
        for (String[] b : BROWSERS) if (a.equals(b[0]) && installed(b[1])) return b[1];
        PackageManager pm = ctx.getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> list = pm.queryIntentActivities(main, 0);
        for (ResolveInfo ri : list)
            if (String.valueOf(ri.loadLabel(pm)).toLowerCase(Locale.ROOT).equals(a)) return ri.activityInfo.packageName;
        for (ResolveInfo ri : list)
            if (String.valueOf(ri.loadLabel(pm)).toLowerCase(Locale.ROOT).contains(a)) return ri.activityInfo.packageName;
        return null;
    }

    // ------------------------------------------------------------------ apps

    private String listApps(String filter) {
        PackageManager pm = ctx.getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> list = pm.queryIntentActivities(main, 0);
        List<String> rows = new ArrayList<>();
        String f = filter.toLowerCase(Locale.ROOT);
        for (ResolveInfo ri : list) {
            String label = String.valueOf(ri.loadLabel(pm));
            String pkg = ri.activityInfo.packageName;
            if (f.isEmpty() || label.toLowerCase(Locale.ROOT).contains(f) || pkg.toLowerCase(Locale.ROOT).contains(f))
                rows.add(label + " | " + pkg);
        }
        java.util.Collections.sort(rows, String.CASE_INSENSITIVE_ORDER);
        return rows.isEmpty() ? "No apps found" : rows.size() + " apps:\n" + String.join("\n", rows);
    }

    private String launchApp(String app) {
        String pkg = resolvePackage(app);
        Intent launch = pkg == null ? null : ctx.getPackageManager().getLaunchIntentForPackage(pkg);
        if (launch == null) return "ERROR: app not found: " + app + " (use list_apps)";
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ctx.startActivity(launch);
        return "Launched " + appLabel(pkg) + " (" + pkg + ")";
    }

    // ------------------------------------------------------------------ screenshots & screen chess

    /** Brings the named app to the front if given. Returns an error text or null. */
    private String front(String app) throws Exception {
        if (app == null || app.trim().isEmpty()) return null;
        if (ScreenService.get() == null) return ScreenTools.NOT_ENABLED;
        String pkg = resolvePackage(app.trim());
        if (pkg == null) return "ERROR: app not installed: " + app;
        return screen.bringToFront(pkg);
    }

    private String screenCapture(String question, String app) throws Exception {
        String err = front(app);
        if (err != null) return err;
        Thread.sleep(500);
        File shot = screen.screenshot();
        try {
            Vision.Answer a = Vision.ask(ctx, shot, question);
            return "Screenshot of " + screen.foregroundPackage() + " analyzed by " + a.model
                    + " (temporary image already deleted):\n" + a.text;
        } finally {
            shot.delete();
        }
    }

    private String chessFromScreen(String app, int movesPlayed, int top, int seconds) throws Exception {
        if (ScreenService.get() == null) return ScreenTools.NOT_ENABLED + "\nUse setup(action='check') and guide the user.";
        String pkg = resolvePackage(app == null || app.trim().isEmpty() ? "Brave" : app.trim());
        if (pkg == null) return "ERROR: app not installed: " + app;
        String err = screen.bringToFront(pkg);
        if (err != null) return err;
        Thread.sleep(800);
        // 1) Puzzle id written on the page (works even when the URL is lichess.org/training/mix).
        for (int attempt = 0; attempt < 3; attempt++) {
            String text = screen.allText();
            if (text.isEmpty()) return "BLOCKED or unreadable screen. " + screen.read(0, "");
            String id = ChessTools.findPuzzleIdInText(text);
            if (id != null) {
                return "Found Lichess puzzle id " + id + " on the page.\n" + ChessTools.analyze(id, "", movesPlayed, top, seconds);
            }
            if (attempt < 2) { screen.swipe("down"); Thread.sleep(1200); }
        }
        screen.swipe("up");
        screen.swipe("up");
        Thread.sleep(1000);
        // 2) No id: read the board from a temporary screenshot.
        File shot = screen.screenshot();
        Vision.Answer a;
        try {
            a = Vision.ask(ctx, shot, ChessTools.VISION_FEN_PROMPT);
        } finally {
            shot.delete();
        }
        String fen = ChessTools.fenFromVision(a.text);
        if (fen == null) {
            return "No puzzle id on the page and the vision model (" + a.model + ") did not return a valid position:\n"
                    + Tools.clip(a.text, 1500) + "\nAsk the user to open the puzzle link (Share) or tell you the FEN.";
        }
        return "No puzzle id on the page; board read from a temporary screenshot by " + a.model
                + ". WARNING: image reading can confuse pieces; tell the user to check this position: " + fen + "\n\n"
                + ChessTools.analyze("", fen, 0, top, seconds);
    }

    // ------------------------------------------------------------------ screen control settings

    private String screenStatus() {
        StringBuilder sb = new StringBuilder("Screen control service: ")
                .append(ScreenService.get() != null ? "ENABLED" : "DISABLED").append("\nAuthorized apps:\n");
        for (String p : Prefs.screenApps(ctx)) sb.append("- ").append(appLabel(p)).append(" (").append(p).append(")\n");
        sb.append("(Mobile Assistant itself is always allowed.)");
        return sb.toString();
    }

    private String screenSettings(String action, String app) throws Exception {
        switch (action.toLowerCase(Locale.ROOT)) {
            case "status":
                return screenStatus();
            case "enable": {
                if (ScreenService.get() != null) return "Already enabled.\n" + screenStatus();
                if (ScreenService.enableWithSecureSettings(ctx)) {
                    for (int i = 0; i < 20 && ScreenService.get() == null; i++) Thread.sleep(250);
                    if (ScreenService.get() != null) return "Enabled screen control automatically.\n" + screenStatus();
                }
                Intent i = new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                return "Android does not let apps turn on accessibility by themselves, so I opened Settings > Accessibility. "
                        + "Tell the user, in their language: open 'Downloaded apps / Installed services' > "
                        + "'Mobile Assistant: control de pantalla' > turn it on. If Android says 'Restricted setting', first go to "
                        + "Settings > Apps > Mobile Assistant > ⋮ menu > 'Allow restricted settings'. Then ask them to repeat the request.";
            }
            case "allow_app": {
                String pkg = resolvePackage(app);
                if (pkg == null) return "ERROR: app not installed: " + app + " (use list_apps)";
                java.util.Set<String> set = Prefs.screenApps(ctx);
                if (set.contains(pkg)) return appLabel(pkg) + " is already authorized.\n" + screenStatus();
                if (!confirmer.confirm("Autorizar control de pantalla",
                        "¿Permitir que el asistente lea la pantalla y toque/escriba en:\n\n" + appLabel(pkg) + " (" + pkg + ")?\n\n"
                                + "Puedes quitarla luego en Ajustes > Apps con control de pantalla.")) {
                    return "DENIED: the user did not authorize " + appLabel(pkg) + ". Do not use screen tools on it.";
                }
                set.add(pkg);
                Prefs.setScreenApps(ctx, set);
                return "Authorized " + appLabel(pkg) + ".\n" + screenStatus();
            }
            case "disallow_app": {
                String pkg = resolvePackage(app);
                java.util.Set<String> set = Prefs.screenApps(ctx);
                if (pkg == null || !set.remove(pkg)) return "Not in the authorized list: " + app;
                Prefs.setScreenApps(ctx, set);
                return "Removed " + appLabel(pkg) + ".\n" + screenStatus();
            }
            default:
                return "ERROR: action must be status, enable, allow_app or disallow_app";
        }
    }

    // ------------------------------------------------------------------ sound alerts

    private String soundAlerts(JSONObject args) throws Exception {
        String action = args.optString("action", "list").toLowerCase(Locale.ROOT).trim();
        int id = args.optInt("id", -1);
        switch (action) {
            case "list":
            case "status":
                return Alerts.status(ctx);
            case "add": {
                String app = args.optString("app", "").trim();
                String pkg;
                String al = Alerts.norm(app);
                if (app.isEmpty() || al.equals("whatsapp")) pkg = "com.whatsapp";
                else if (app.equals("*") || al.equals("any") || al.equals("cualquiera")) pkg = "*";
                else if (al.matches("phone|telefono|llamadas|dialer|marcador|calls")) pkg = Alerts.PHONE;
                else if (al.contains("whatsapp business")) pkg = "com.whatsapp.w4b";
                else pkg = resolvePackage(app);
                if (pkg == null) return "ERROR: app not installed: " + app + " (use list_apps)";
                if (pkg.startsWith("com.whatsapp") && !installed(pkg) && installed("com.whatsapp.w4b")) pkg = "com.whatsapp.w4b";
                String event = args.optString("event", "call").toLowerCase(Locale.ROOT).trim();
                if (!Arrays.asList(Alerts.EVENTS).contains(event))
                    return "ERROR: event must be one of " + Arrays.toString(Alerts.EVENTS);
                JSONObject preview = new JSONObject().put("id", 0).put("app", pkg).put("event", event)
                        .put("contact", args.optString("contact", "").trim()).put("keyword", args.optString("keyword", "").trim())
                        .put("seconds", Math.max(5, Math.min(300, args.optInt("seconds", 30))))
                        .put("only_silent", args.optBoolean("only_when_silent", true));
                String desc = Alerts.describe(ctx, preview).replaceFirst("^#0 ", "");
                if (!confirmer.confirm("Crear alerta de sonido",
                        "¿Vigilar las notificaciones y sonar una alarma por el altavoz cuando llegue:\n\n" + desc + "?\n\n"
                                + "Las notificaciones solo se comparan con esta regla en el teléfono; no se guardan ni se envían a ningún sitio.")) {
                    return "DENIED: the user did not approve this alert rule.";
                }
                JSONObject r = Alerts.add(ctx, pkg, event, preview.optString("contact"), preview.optString("keyword"),
                        preview.optInt("seconds"), preview.optBoolean("only_silent"), "");
                String warn = Alerts.accessGranted(ctx) ? ""
                        : "\nWARNING: notification access is NOT granted yet, so the rule cannot work. Call setup(action='open', "
                        + "item='notification_access') and tell the user to turn on 'Mobile Assistant: alertas de sonido' "
                        + "(if Android says 'Restricted setting', first App info > ⋮ > Allow restricted settings).";
                String tip = Setup.isXiaomi() ? "\nTip for the user: on Xiaomi also enable Autostart and battery 'No restrictions' so it keeps working with the app closed." : "";
                return "Created rule: " + Alerts.describe(ctx, r) + warn + tip
                        + "\nTell the user that the contact name must match how it appears in the notification (their contact name), "
                        + "and offer sound_alerts(action='test') so they hear it.";
            }
            case "remove":
                if (id < 0) return "ERROR: give the rule id (see action='list')\n" + Alerts.status(ctx);
                return Alerts.remove(ctx, id) ? "Removed rule #" + id + ".\n" + Alerts.status(ctx) : "No rule #" + id;
            case "pause":
            case "resume":
                if (id < 0) return "ERROR: give the rule id (see action='list')";
                return Alerts.setEnabled(ctx, id, action.equals("resume")) ? (action.equals("resume") ? "Resumed" : "Paused") + " rule #" + id
                        : "No rule #" + id;
            case "test":
                Alerts.Player.start(ctx, "Prueba de alerta", Math.max(3, Math.min(15, args.optInt("seconds", 5))), null);
                return "Playing the alarm for a few seconds through the speaker (alarm volume, also on silent). "
                        + "Ask the user whether they heard it.";
            case "stop":
                Alerts.Player.stop();
                return "Alarm stopped.";
            default:
                return "ERROR: action must be add, list, remove, pause, resume, test or stop";
        }
    }

    // ------------------------------------------------------------------ helpers

    static String clip(String s, int max) {
        if (s.length() <= max) return s;
        return s.substring(0, max) + "\n… [truncated, " + (s.length() - max) + " more chars]";
    }

    static String human(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format(Locale.US, "%.1f KB", b / 1024.0);
        if (b < 1024L * 1024 * 1024) return String.format(Locale.US, "%.1f MB", b / 1048576.0);
        return String.format(Locale.US, "%.2f GB", b / 1073741824.0);
    }
}
