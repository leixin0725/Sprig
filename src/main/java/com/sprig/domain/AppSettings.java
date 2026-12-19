package com.sprig.domain;

/**
 * 一个模型配置的连接参数。界面外观由 {@link AppearanceSettings} 独立保存。
 */
public record AppSettings(
        ModelProviderPreset provider,
        String baseUrl,
        String modelId,
        String apiKey,
        int contextWindowOverride
) {

    public AppSettings(ModelProviderPreset provider, String baseUrl, String modelId, String apiKey) {
        this(provider, baseUrl, modelId, apiKey, 0);
    }

    public AppSettings {
        if (contextWindowOverride < 0) throw new IllegalArgumentException("上下文窗口不能为负数");
        provider = provider == null ? ModelProviderPreset.DEEPSEEK : provider;
        baseUrl = baseUrl == null ? "" : baseUrl.trim();
        modelId = modelId == null ? "" : modelId.trim();
        apiKey = apiKey == null ? "" : apiKey.trim();
    }

    public static AppSettings defaults() {
        return new AppSettings(
                ModelProviderPreset.DEEPSEEK,
                ModelProviderPreset.DEEPSEEK.defaultBaseUrl(),
                ModelProviderPreset.DEEPSEEK.defaultModelId(),
                ""
        );
    }

    /** 0 表示尚无可靠的窗口容量，界面只显示实际输入量。 */
    public int contextWindowTokens() {
        if (contextWindowOverride > 0) return contextWindowOverride;
        String model = effectiveModelId();
        return switch (provider) {
            case DEEPSEEK -> switch (model) {
                case "deepseek-flash", "deepseek-v4-flash", "deepseek-v4-pro",
                     "deepseek-chat", "deepseek-reasoner" -> 1_000_000;
                default -> 0;
            };
            case OPENAI -> model.equals("gpt-4o-mini") || model.equals("gpt-4o-mini-2024-07-18") ? 128_000 : 0;
            case QWEN -> model.equals("qwen-plus") ? 1_000_000 : 0;
            case CUSTOM -> 0;
        };
    }

    @Override
    public String toString() {
        return provider.displayName() + " · " + effectiveModelId();
    }

    public String effectiveBaseUrl() {
        return baseUrl.isBlank() ? provider.defaultBaseUrl() : baseUrl;
    }

    public String effectiveModelId() {
        return modelId.isBlank() ? provider.defaultModelId() : modelId;
    }

    /**
     * 优先返回用户保存的 API Key，若为空则回退读取对应提供商的环境变量。
     */
    public String effectiveApiKey() {
        if (!apiKey.isBlank()) {
            return apiKey;
        }
        String envName = presetEnvVar();
        if (envName == null || envName.isBlank()) return "";
        String value = System.getenv(envName);
        return value == null ? "" : value.trim();
    }

    public boolean hasEnvFallbackApiKey() {
        if (!apiKey.isBlank()) return false;
        String envName = presetEnvVar();
        return envName != null && !envName.isBlank()
                && System.getenv(envName) != null && !System.getenv(envName).isBlank();
    }

    private String presetEnvVar() {
        return provider.fallbackEnvVar();
    }
}
