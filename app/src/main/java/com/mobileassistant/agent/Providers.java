package com.mobileassistant.agent;

import java.util.ArrayList;
import java.util.List;

/** LLM providers. All of them are reached through an OpenAI-compatible /chat/completions endpoint. */
public final class Providers {
    public static final class P {
        public final String id, name, baseUrl, defaultModel;
        P(String id, String name, String baseUrl, String defaultModel) {
            this.id = id; this.name = name; this.baseUrl = baseUrl; this.defaultModel = defaultModel;
        }
        @Override public String toString() { return name; }
    }

    public static final String DEFAULT_ID = "openrouter";
    public static final String DEFAULT_OPENROUTER_MODEL = "nvidia/nemotron-3.5-lightning:free";

    public static final List<P> ALL = new ArrayList<>();
    static {
        ALL.add(new P("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", DEFAULT_OPENROUTER_MODEL));
        ALL.add(new P("nvidia", "NVIDIA NIM (build.nvidia.com)", "https://integrate.api.nvidia.com/v1", "nvidia/llama-3.3-nemotron-super-49b-v1"));
        ALL.add(new P("openai", "OpenAI", "https://api.openai.com/v1", "gpt-4.1-mini"));
        ALL.add(new P("anthropic", "Anthropic (Claude)", "https://api.anthropic.com/v1", "claude-sonnet-5-5"));
        ALL.add(new P("gemini", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.5-flash"));
        ALL.add(new P("groq", "Groq", "https://api.groq.com/openai/v1", "llama-3.3-70b-versatile"));
        ALL.add(new P("deepseek", "DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat"));
        ALL.add(new P("mistral", "Mistral", "https://api.mistral.ai/v1", "mistral-large-latest"));
        ALL.add(new P("together", "Together AI", "https://api.together.xyz/v1", "meta-llama/Llama-3.3-70B-Instruct-Turbo"));
        ALL.add(new P("custom", "Personalizado (Ollama, LM Studio, otro)", "http://192.168.1.10:11434/v1", "llama3.1"));
    }

    public static P get(String id) {
        for (P p : ALL) if (p.id.equals(id)) return p;
        return ALL.get(0);
    }

    public static int indexOf(String id) {
        for (int i = 0; i < ALL.size(); i++) if (ALL.get(i).id.equals(id)) return i;
        return 0;
    }

    private Providers() {}
}
