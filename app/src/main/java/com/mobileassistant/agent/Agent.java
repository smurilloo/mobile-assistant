package com.mobileassistant.agent;

import android.content.Context;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The agent loop: send conversation to the LLM, run requested tools, repeat until a final answer. */
public class Agent {

    public interface Listener {
        void onAssistantText(String text);
        void onToolCall(String name, String argsPretty);
        void onToolResult(String name, String result);
        void onError(String message);
        void onFinished();
    }

    private final Context ctx;
    private final Tools tools;
    private JSONArray messages = new JSONArray();
    private volatile boolean cancelled;
    private volatile LlmClient client;

    public Agent(Context ctx, Tools.Confirmer confirmer) {
        this.ctx = ctx.getApplicationContext();
        this.tools = new Tools(ctx, confirmer);
        reset();
    }

    public void reset() {
        messages = new JSONArray();
    }

    /** Uses the given session memory (the list is modified in place while the agent runs). */
    public void setMessages(JSONArray m) { messages = m == null ? new JSONArray() : m; }

    /**
     * Messages sent to the model: the whole session, but at most the last 80 entries (starting at a user turn),
     * and old tool outputs shortened, so long sessions stay within the model's limits.
     */
    private JSONArray contextWindow() throws Exception {
        int n = messages.length();
        int start = Math.max(0, n - 80);
        while (start > 0 && start < n && !"user".equals(messages.getJSONObject(start).optString("role"))) start++;
        if (start >= n) start = Math.max(0, n - 1);
        JSONArray out = new JSONArray();
        for (int i = start; i < n; i++) {
            JSONObject m = messages.getJSONObject(i);
            if (i < n - 12 && "tool".equals(m.optString("role")) && m.optString("content").length() > 1200) {
                JSONObject copy = new JSONObject(m.toString());
                copy.put("content", m.optString("content").substring(0, 1200) + "\n… [old output shortened]");
                m = copy;
            }
            out.put(m);
        }
        return out;
    }

    public void cancel() {
        cancelled = true;
        LlmClient c = client;
        if (c != null) c.abort();
    }

    private String systemPrompt() {
        String date = new SimpleDateFormat("yyyy-MM-dd HH:mm (EEEE)", Locale.US).format(new Date());
        boolean screenOn = ScreenService.get() != null;
        return "You are Mobile Assistant, an autonomous agent running inside an Android app on the user's phone, "
                + "like a terminal agent but for the phone. You complete tasks by calling tools: run_shell (Android sh/toybox, no root), "
                + "read_file, write_file, list_dir, delete_path, web_search, fetch_url, open_url, list_apps, launch_app, "
                + "screen_read, screen_tap, screen_type, screen_scroll, press_key, screen_capture, setup, screen_control_settings, "
                + "chess_analyze, sound_alerts.\n"
                + "This conversation is a saved session: earlier messages are your memory of it; use them.\n\n"
                + "Rules:\n"
                + "- Do EXACTLY what the user asks, every step, with the exact apps they name. If they say 'in Brave', "
                + "call open_url with app='Brave' (never let Android pick another app such as the YouTube app). "
                + "Never substitute a different app, site or action without asking.\n"
                + "- Finish the whole task. Opening a page is not the end if the user asked to search, play, type or tap: after opening, "
                + "call screen_read, then screen_tap / screen_type / screen_scroll, and screen_read again to verify. "
                + "Example 'play song X on YouTube in Brave': web_search to find the video URL -> open_url(url, app='Brave') -> "
                + "screen_read(wait_ms=3000) -> screen_tap the play button (or the video player center) -> screen_read to verify it plays.\n"
                + "- 'Look at what I have open in Brave/app X': screen_read(app='Brave') brings it to front keeping its page and "
                + "returns its text (also offscreen text; use filter to search). To SEE images, boards, charts or videos use "
                + "screen_capture(question, app='Brave'): a temporary screenshot analyzed by a vision model and deleted right after. "
                + "Take screenshots only of what the user asked you to look at.\n"
                + "- Settings/permissions: if anything you need is missing (screen control DISABLED, restricted setting, app BLOCKED, "
                + "battery, etc.), call setup(action='check'), then setup(action='open', item=...) for each missing item and tell the "
                + "user in short numbered steps exactly what to tap; after they say it is done, setup(action='check') again and "
                + "continue the original task. To authorize an app call screen_control_settings(action='allow_app', app=...) "
                + "(the user approves). Never try to bypass these limits.\n"
                + "- Chess / Lichess: never guess moves yourself. If the user has a puzzle or board open (e.g. Lichess in Brave), call "
                + "chess_analyze(puzzle='screen', app='Brave', top=4) immediately (it runs Stockfish at full strength on the phone; "
                + "for hard positions or if the user doubts a move, repeat with seconds=30): it finds the puzzle id on the page by itself "
                + "(even when the URL is /training/mix) or reads the board from a temporary screenshot. Do not ask the user for the "
                + "id unless that tool failed. Present the moves in order with evaluation, mark the official solution, and if the "
                + "board was read from a screenshot ask the user to confirm the position.\n"
                + "- Sound alerts: when the user asks to be warned/notified with sound when something happens on the phone "
                + "(e.g. 'avísame con sonido cuando X me llame por WhatsApp', 'que suene si me llega un mensaje de Y'), call "
                + "sound_alerts(action='add', app, event, contact) — event 'call' for incoming calls, 'missed_call', 'message'. "
                + "It keeps working in the background after this task ends. If notification access is missing, guide the user "
                + "with setup(action='open', item='notification_access'), then offer sound_alerts(action='test').\n"
                + "- Messages often come from voice dictation and contain transcription errors (e.g. 'Angela' may be 'Ábrela', "
                + "'brave' may be written 'breve'). Interpret them using the conversation context; a short follow-up usually "
                + "corrects or continues the previous task. If truly ambiguous, ask one short question instead of guessing.\n"
                + "- Never delete, move or overwrite anything without the user's approval. To delete use ONLY delete_path, "
                + "which asks the user. If the user denies an action, respect it and do not work around it. "
                + "Never buy, pay, send messages or change accounts unless the user explicitly asked.\n"
                + "- For current information use web_search then fetch_url; cite URLs.\n"
                + "- Keep tool output focused (head, grep, wc). Shared storage is /sdcard (Download, DCIM, Documents, Pictures, Music).\n"
                + "- Report honestly what you did and what you could not do. Never claim something happened unless a tool result confirms it.\n"
                + "- Reply in the user's language (default Spanish), short.\n\n"
                + "Context: date " + date + "; device " + Build.MANUFACTURER + " " + Build.MODEL
                + ", Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + "); "
                + "screen control " + (screenOn ? "ENABLED" : "DISABLED (call setup action='check')")
                + ", authorized apps " + Prefs.screenApps(ctx)
                + "; app private dir " + ctx.getFilesDir() + "; current shell directory " + tools.cwd() + ".";
    }

    /** Runs one user turn. Blocking: call from a background thread. */
    public void run(String userText, Listener l) {
        cancelled = false;
        try {
            String pid = Prefs.provider(ctx);
            String key = Prefs.key(ctx, pid);
            if (key.isEmpty() && !pid.equals("custom")) {
                l.onError("No hay API key para " + Providers.get(pid).name + ". Configúrala en Ajustes.");
                return;
            }
            client = new LlmClient(Prefs.baseUrl(ctx, pid), key, Prefs.model(ctx, pid));
            tools.setUserText(userText);
            messages.put(new JSONObject().put("role", "user").put("content", userText));
            JSONArray defs = Tools.definitions();
            int maxSteps = Prefs.maxSteps(ctx);

            for (int step = 0; step < maxSteps; step++) {
                if (cancelled) { l.onError("Detenido."); return; }
                JSONArray req = new JSONArray();
                req.put(new JSONObject().put("role", "system").put("content", systemPrompt()));
                JSONArray ctxMsgs = contextWindow();
                for (int i = 0; i < ctxMsgs.length(); i++) req.put(ctxMsgs.get(i));

                JSONObject msg = callWithRetry(req, defs);
                if (cancelled) { l.onError("Detenido."); return; }

                String content = msg.isNull("content") ? "" : msg.optString("content", "");
                JSONArray calls = msg.optJSONArray("tool_calls");
                if (calls == null || calls.length() == 0) calls = parseTextToolCalls(content);
                String visible = stripReasoning(content);

                JSONObject stored = new JSONObject().put("role", "assistant");
                stored.put("content", visible);
                if (calls != null && calls.length() > 0) stored.put("tool_calls", calls);
                messages.put(stored);

                if (calls == null || calls.length() == 0) {
                    l.onAssistantText(visible.isEmpty() ? "(respuesta vacía del modelo)" : visible);
                    return;
                }
                if (!visible.isEmpty()) l.onAssistantText(visible);

                for (int i = 0; i < calls.length(); i++) {
                    JSONObject call = calls.getJSONObject(i);
                    JSONObject fn = call.getJSONObject("function");
                    String name = fn.optString("name");
                    JSONObject args;
                    try {
                        Object raw = fn.opt("arguments");
                        args = raw instanceof JSONObject ? (JSONObject) raw
                                : new JSONObject(raw == null || raw.toString().trim().isEmpty() ? "{}" : raw.toString());
                    } catch (Exception e) {
                        args = null;
                    }
                    String result;
                    if (cancelled) {
                        result = "CANCELLED by user";
                    } else if (args == null) {
                        result = "ERROR: arguments are not valid JSON: " + fn.opt("arguments");
                    } else {
                        l.onToolCall(name, args.toString(2));
                        result = tools.execute(name, args);
                        l.onToolResult(name, result);
                    }
                    messages.put(new JSONObject().put("role", "tool")
                            .put("tool_call_id", call.optString("id"))
                            .put("content", result));
                }
            }
            l.onError("Se alcanzó el límite de " + maxSteps + " pasos. Escribe \"continúa\" para seguir.");
        } catch (Exception e) {
            if (cancelled) l.onError("Detenido.");
            else l.onError(e.getMessage() == null ? e.toString() : e.getMessage());
        } finally {
            client = null;
            l.onFinished();
        }
    }

    /** Retries rate limits, server errors and network drops (e.g. while another app is in front). */
    private JSONObject callWithRetry(JSONArray req, JSONArray defs) throws Exception {
        Exception last = null;
        for (int attempt = 0; attempt < 6; attempt++) {
            if (cancelled) throw new Exception("Detenido.");
            try {
                return client.chat(req, defs);
            } catch (Exception e) {
                last = e;
                if (cancelled) throw e;
                String m = String.valueOf(e.getMessage());
                boolean network = e instanceof java.io.IOException;
                boolean transient_ = network || m.contains("HTTP 429") || m.contains("HTTP 5") || m.contains("timeout")
                        || m.contains("timed out") || m.contains("Respuesta sin") || m.contains("\"code\":5");
                if (!transient_) throw e;
                if (network) waitForNetwork(30000);
                Thread.sleep(2000L * (attempt + 1));
            }
        }
        throw new Exception("Sin conexión con el proveedor tras varios intentos: " + last.getMessage());
    }

    private void waitForNetwork(long maxMs) throws InterruptedException {
        android.net.ConnectivityManager cm = ctx.getSystemService(android.net.ConnectivityManager.class);
        long end = System.currentTimeMillis() + maxMs;
        while (System.currentTimeMillis() < end && !cancelled) {
            android.net.Network n = cm.getActiveNetwork();
            android.net.NetworkCapabilities c = n == null ? null : cm.getNetworkCapabilities(n);
            if (c != null && c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)) return;
            Thread.sleep(1000);
        }
    }

    private static String stripReasoning(String s) {
        if (s == null) return "";
        s = s.replaceAll("(?s)<think>.*?</think>", "");
        s = s.replaceAll("(?s)<tool_call>.*?</tool_call>", "");
        return s.trim();
    }

    /** Some open models emit tool calls as text, e.g. <tool_call>{"name":..,"arguments":{..}}</tool_call>. */
    private static JSONArray parseTextToolCalls(String content) {
        if (content == null || !content.contains("<tool_call>")) return null;
        JSONArray out = new JSONArray();
        Matcher m = Pattern.compile("(?s)<tool_call>\\s*(\\{.*?\\})\\s*</tool_call>").matcher(content);
        int n = 0;
        while (m.find()) {
            try {
                JSONObject j = new JSONObject(m.group(1));
                Object args = j.opt("arguments");
                if (args == null) args = j.opt("parameters");
                JSONObject fn = new JSONObject().put("name", j.getString("name"))
                        .put("arguments", args == null ? "{}" : args.toString());
                out.put(new JSONObject().put("id", "call_txt_" + System.currentTimeMillis() + "_" + (n++))
                        .put("type", "function").put("function", fn));
            } catch (Exception ignored) {}
        }
        return out.length() == 0 ? null : out;
    }
}
