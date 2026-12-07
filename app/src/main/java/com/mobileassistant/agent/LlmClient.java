package com.mobileassistant.agent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Minimal OpenAI-compatible chat-completions client with tool calling. */
public class LlmClient {
    private final String baseUrl, apiKey, model;
    private volatile HttpURLConnection current;

    public LlmClient(String baseUrl, String apiKey, String model) {
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        this.apiKey = apiKey;
        this.model = model;
    }

    public void abort() {
        HttpURLConnection c = current;
        if (c != null) try { c.disconnect(); } catch (Exception ignored) {}
    }

    private HttpURLConnection open(String path, String method) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(baseUrl + path).openConnection();
        con.setRequestMethod(method);
        con.setConnectTimeout(30000);
        con.setReadTimeout(240000);
        con.setRequestProperty("Content-Type", "application/json");
        con.setRequestProperty("Accept", "application/json");
        if (!apiKey.isEmpty()) {
            con.setRequestProperty("Authorization", "Bearer " + apiKey);
            if (baseUrl.contains("anthropic.com")) {
                con.setRequestProperty("x-api-key", apiKey);
                con.setRequestProperty("anthropic-version", "2023-06-01");
            }
        }
        if (baseUrl.contains("openrouter.ai")) {
            con.setRequestProperty("HTTP-Referer", "https://github.com/mobile-assistant");
            con.setRequestProperty("X-Title", "Mobile Assistant");
        }
        return con;
    }

    static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return bo.toString("UTF-8");
    }

    /** Returns the assistant "message" object of the first choice. */
    public JSONObject chat(JSONArray messages, JSONArray tools) throws Exception {
        JSONObject body = new JSONObject();
        body.put("model", model);
        body.put("messages", messages);
        if (tools != null && tools.length() > 0) {
            body.put("tools", tools);
            body.put("tool_choice", "auto");
        }
        body.put("temperature", 0.3);

        HttpURLConnection con = open("/chat/completions", "POST");
        current = con;
        try {
            con.setDoOutput(true);
            try (OutputStream os = con.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int code = con.getResponseCode();
            String resp = readAll(code >= 400 ? con.getErrorStream() : con.getInputStream());
            if (code >= 400) throw new Exception("HTTP " + code + ": " + shorten(resp, 600));
            JSONObject j = new JSONObject(resp.trim());
            if (j.has("error")) throw new Exception("API: " + shorten(j.get("error").toString(), 600));
            JSONArray choices = j.optJSONArray("choices");
            if (choices == null || choices.length() == 0) throw new Exception("Respuesta sin 'choices': " + shorten(resp, 400));
            return choices.getJSONObject(0).getJSONObject("message");
        } finally {
            current = null;
            con.disconnect();
        }
    }

    public List<String> listModels() throws Exception {
        HttpURLConnection con = open("/models", "GET");
        try {
            int code = con.getResponseCode();
            String resp = readAll(code >= 400 ? con.getErrorStream() : con.getInputStream());
            if (code >= 400) throw new Exception("HTTP " + code + ": " + shorten(resp, 300));
            JSONObject j = new JSONObject(resp);
            JSONArray data = j.optJSONArray("data");
            if (data == null) data = j.optJSONArray("models");
            List<String> out = new ArrayList<>();
            if (data != null) for (int i = 0; i < data.length(); i++) {
                Object o = data.get(i);
                if (o instanceof JSONObject) {
                    String id = ((JSONObject) o).optString("id", ((JSONObject) o).optString("name"));
                    if (!id.isEmpty()) out.add(id.replaceFirst("^models/", ""));
                }
            }
            Collections.sort(out);
            return out;
        } finally {
            con.disconnect();
        }
    }

    static String shorten(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
