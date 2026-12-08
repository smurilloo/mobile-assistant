package com.mobileassistant.agent;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Chat sessions saved on the phone. Each session keeps its LLM messages (its memory) and the bubbles
 * shown on screen, so it can be resumed after closing the app.
 */
public final class SessionStore {

    public static final class Session {
        public String id, title = "Nueva sesión";
        public long created, updated;
        public JSONArray messages = new JSONArray();  // conversation sent to the LLM
        public JSONArray display = new JSONArray();   // bubbles: {k: kind, h: header, t: text}

        /** Readable transcript of the session for the history viewer. */
        public String transcript() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < display.length(); i++) {
                JSONObject d = display.optJSONObject(i);
                if (d == null) continue;
                String k = d.optString("k"), t = d.optString("t");
                switch (k) {
                    case "user": sb.append("🧑 Tú:\n").append(t).append("\n\n"); break;
                    case "assistant": sb.append("🤖 Asistente:\n").append(t).append("\n\n"); break;
                    case "tool":
                        String h = d.optString("h");
                        if (h.startsWith("▶")) sb.append("   🔧 ").append(h.substring(1).trim()).append('\n');
                        break;
                    case "error": sb.append("⚠ ").append(t).append("\n\n"); break;
                    default: sb.append("ℹ ").append(t).append("\n\n");
                }
            }
            return sb.length() == 0 ? "(sesión vacía)" : sb.toString().trim();
        }

        /** Last thing the user asked, for the list preview. */
        public String lastUserMessage() {
            for (int i = display.length() - 1; i >= 0; i--) {
                JSONObject d = display.optJSONObject(i);
                if (d != null && "user".equals(d.optString("k"))) return d.optString("t");
            }
            return "";
        }

        public int userTurns() {
            int n = 0;
            for (int i = 0; i < display.length(); i++)
                if ("user".equals(display.optJSONObject(i).optString("k"))) n++;
            return n;
        }
    }

    private final Context ctx;
    private final File dir;

    public SessionStore(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.dir = new File(this.ctx.getFilesDir(), "sessions");
        dir.mkdirs();
    }

    private File file(String id) { return new File(dir, id + ".json"); }

    /** Maximum number of sessions kept; older ones are deleted automatically. */
    public static final int MAX_SESSIONS = 20;

    public Session create() {
        Session s = new Session();
        s.created = s.updated = System.currentTimeMillis();
        s.id = "s" + s.created;
        setCurrent(s.id);
        prune(s.id);
        return s;
    }

    /** Keeps only the MAX_SESSIONS most recently used sessions (never deletes keepId). */
    public void prune(String keepId) {
        List<Session> all = list();
        int kept = keepId != null && !file(keepId).exists() ? 1 : 0; // a new, not yet saved session counts too
        for (Session s : all) {
            if (s.id.equals(keepId) || kept < MAX_SESSIONS) { kept++; continue; }
            file(s.id).delete();
        }
    }

    public void save(Session s) {
        try {
            s.updated = System.currentTimeMillis();
            JSONObject j = new JSONObject();
            j.put("id", s.id).put("title", s.title).put("created", s.created).put("updated", s.updated)
                    .put("messages", s.messages).put("display", s.display);
            File tmp = new File(dir, s.id + ".tmp");
            try (FileOutputStream os = new FileOutputStream(tmp)) {
                os.write(j.toString().getBytes(StandardCharsets.UTF_8));
            }
            File dst = file(s.id);
            boolean isNew = !dst.exists();
            if (!tmp.renameTo(dst)) { dst.delete(); tmp.renameTo(dst); }
            if (isNew) prune(s.id);
        } catch (Exception ignored) {}
    }

    public Session load(String id) {
        File f = file(id);
        if (!f.exists()) return null;
        try (FileInputStream in = new FileInputStream(f)) {
            JSONObject j = new JSONObject(LlmClient.readAll(in));
            Session s = new Session();
            s.id = j.getString("id");
            s.title = j.optString("title", s.title);
            s.created = j.optLong("created");
            s.updated = j.optLong("updated");
            s.messages = j.optJSONArray("messages") == null ? new JSONArray() : j.getJSONArray("messages");
            s.display = j.optJSONArray("display") == null ? new JSONArray() : j.getJSONArray("display");
            return s;
        } catch (Exception e) {
            return null;
        }
    }

    /** All sessions, most recently used first (only metadata is relevant to callers). */
    public List<Session> list() {
        List<Session> out = new ArrayList<>();
        File[] files = dir.listFiles((d, n) -> n.endsWith(".json"));
        if (files != null) for (File f : files) {
            Session s = load(f.getName().replace(".json", ""));
            if (s != null) out.add(s);
        }
        out.sort((a, b) -> Long.compare(b.updated, a.updated));
        return out;
    }

    public void setCurrent(String id) {
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString("current_session", id).apply();
    }

    /** The session used last, or a new one. */
    public Session current() {
        String id = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("current_session", null);
        Session s = id == null ? null : load(id);
        return s != null ? s : create();
    }

    public int deleteAll() {
        int n = 0;
        File[] files = dir.listFiles();
        if (files != null) for (File f : files) if (f.delete()) n++;
        return n;
    }

    /** Deletes the n most recently used sessions; returns their ids. */
    public List<String> deleteLast(int n) {
        List<String> ids = new ArrayList<>();
        List<Session> all = list();
        for (int i = 0; i < n && i < all.size(); i++) {
            if (file(all.get(i).id).delete()) ids.add(all.get(i).id);
        }
        return ids;
    }

    public void delete(String id) { file(id).delete(); }
}
