package com.sprig.domain;

/**
 * 预设模型提供商（均基于 OpenAI 兼容协议）。
 */
public enum ModelProviderPreset {
    DEEPSEEK("DeepSeek", "https://api.deepseek.com", "deepseek-chat", "DEEPSEEK_API_KEY"),
    OPENAI("OpenAI", "https://api.openai.com/v1", "gpt-4o-mini", "OPENAI_API_KEY"),
    QWEN("通义千问 (Qwen)", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus", "DASHSCOPE_API_KEY"),
    CUSTOM("自定义 (OpenAI 兼容)", "", "", "");

    private final String displayName;
    private final String defaultBaseUrl;
    private final String defaultModelId;
    private final String fallbackEnvVar;

    ModelProviderPreset(String displayName, String defaultBaseUrl, String defaultModelId, String fallbackEnvVar) {
        this.displayName = displayName;
        this.defaultBaseUrl = defaultBaseUrl;
        this.defaultModelId = defaultModelId;
        this.fallbackEnvVar = fallbackEnvVar;
    }

    public String displayName() {
        return displayName;
    }

    public String defaultBaseUrl() {
        return defaultBaseUrl;
    }

    public String defaultModelId() {
        return defaultModelId;
    }

    public String fallbackEnvVar() {
        return fallbackEnvVar;
    }

    public static ModelProviderPreset fromName(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEEPSEEK;
        }
        try {
            return ModelProviderPreset.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            return DEEPSEEK;
        }
    }
}
