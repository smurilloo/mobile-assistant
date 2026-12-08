package com.mobileassistant.agent;

import android.content.Context;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.util.LinkedHashSet;
import java.util.Set;

/** Sends an image plus a question to a vision-capable model of the active provider. */
public final class Vision {

    /** Free OpenRouter vision models tried in order after the configured one. */
    static final String[] OPENROUTER_FALLBACKS = {
            "nvidia/nemotron-3.5-super-vl:free", "google/gemma-4-31b-it:free", "google/gemma-4-26b-a4b-it:free"};

    public static final class Answer {
        public final String model, text;
        Answer(String model, String text) { this.model = model; this.text = text; }
    }

    public static Answer ask(Context c, File jpg, String question) throws Exception {
        byte[] data;
        try (FileInputStream in = new FileInputStream(jpg)) {
            data = new byte[(int) jpg.length()];
            int off = 0, n;
            while (off < data.length && (n = in.read(data, off, data.length - off)) > 0) off += n;
        }
        String url = "data:image/jpeg;base64," + Base64.encodeToString(data, Base64.NO_WRAP);
        JSONArray content = new JSONArray()
                .put(new JSONObject().put("type", "text").put("text", question))
                .put(new JSONObject().put("type", "image_url").put("image_url", new JSONObject().put("url", url)));
        JSONArray msgs = new JSONArray().put(new JSONObject().put("role", "user").put("content", content));

        String pid = Prefs.provider(c);
        Set<String> models = new LinkedHashSet<>();
        models.add(Prefs.visionModel(c, pid));
        if (pid.equals("openrouter")) for (String m : OPENROUTER_FALLBACKS) models.add(m);

        StringBuilder errors = new StringBuilder();
        for (String model : models) {
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    JSONObject m = new LlmClient(Prefs.baseUrl(c, pid), Prefs.key(c, pid), model).chat(msgs, null);
                    String text = m.isNull("content") ? "" : m.optString("content", "").replaceAll("(?s)<think>.*?</think>", "").trim();
                    if (!text.isEmpty()) return new Answer(model, text);
                    errors.append(model).append(": empty answer; ");
                    break;
                } catch (Exception e) {
                    errors.append(model).append(": ").append(LlmClient.shorten(e.getMessage(), 160)).append("; ");
                    if (!String.valueOf(e.getMessage()).contains("429")) break;
                    Thread.sleep(4000);
                }
            }
        }
        throw new Exception("No vision model answered. " + errors
                + "Set a vision-capable model in Settings > 'Modelo de visión'.");
    }

    private Vision() {}
}
