package com.sprig.domain;

import java.util.Objects;

/**
 * 应用级设置（模型提供商、API Key 与界面主题）。
 */
public record AppSettings(
        ModelProviderPreset provider,
        String baseUrl,
        String modelId,
        String apiKey,
        AppTheme theme,
        int zoomPercent,
        int contextWindowOverride,
        Boolean visionCapable,
        int maxToolRounds
) {

    public static final int DEFAULT_ZOOM = 100;

    public AppSettings(ModelProviderPreset provider, String baseUrl, String modelId, String apiKey, AppTheme theme) {
        this(provider, baseUrl, modelId, apiKey, theme, DEFAULT_ZOOM);
    }

    public AppSettings(ModelProviderPreset provider, String baseUrl, String modelId, String apiKey,
                       AppTheme theme, int zoomPercent) {
        this(provider, baseUrl, modelId, apiKey, theme, zoomPercent, 0, null);
    }

    public AppSettings(ModelProviderPreset provider, String baseUrl, String modelId, String apiKey,
                       AppTheme theme, int zoomPercent, int contextWindowOverride) {
        this(provider, baseUrl, modelId, apiKey, theme, zoomPercent, contextWindowOverride, null);
    }

    public static final int DEFAULT_MAX_TOOL_ROUNDS = 30;

    public AppSettings(ModelProviderPreset provider, String baseUrl, String modelId, String apiKey,
                       AppTheme theme, int zoomPercent, int contextWindowOverride, Boolean visionCapable) {
        this(provider, baseUrl, modelId, apiKey, theme, zoomPercent, contextWindowOverride, visionCapable,
                DEFAULT_MAX_TOOL_ROUNDS);
    }

    public AppSettings {
        if (maxToolRounds < 1) throw new IllegalArgumentException("工具调用轮数上限必须为正整数");
        if (contextWindowOverride < 0) throw new IllegalArgumentException("上下文窗口不能为负数");
        if (zoomPercent < 80 || zoomPercent > 150) zoomPercent = DEFAULT_ZOOM;
        provider = provider == null ? ModelProviderPreset.DEEPSEEK : provider;
        baseUrl = baseUrl == null ? "" : baseUrl.trim();
        modelId = modelId == null ? "" : modelId.trim();
        apiKey = apiKey == null ? "" : apiKey.trim();
        theme = theme == null ? AppTheme.LIGHT : theme;
    }

    public static AppSettings defaults() {
        return new AppSettings(
                ModelProviderPreset.DEEPSEEK,
                ModelProviderPreset.DEEPSEEK.defaultBaseUrl(),
                ModelProviderPreset.DEEPSEEK.defaultModelId(),
                "",
                AppTheme.LIGHT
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
        String envName = provider.fallbackEnvVar();
        if (envName != null && !envName.isBlank()) {
            String envValue = System.getenv(envName);
            if (envValue != null && !envValue.isBlank()) {
                return envValue.trim();
            }
        }
        return "";
    }

    public boolean hasEnvFallbackApiKey() {
        if (!apiKey.isBlank()) {
            return false;
        }
        String envName = provider.fallbackEnvVar();
        if (envName == null || envName.isBlank()) {
            return false;
        }
        String envValue = System.getenv(envName);
        return envValue != null && !envValue.isBlank();
    }

    public AppSettings withTheme(AppTheme nextTheme) {
        return new AppSettings(provider, baseUrl, modelId, apiKey, Objects.requireNonNull(nextTheme),
                zoomPercent, contextWindowOverride, visionCapable, maxToolRounds);
    }

    /**
     * 本轮配置是否允许发送图片：显式开关优先；自动判断只覆盖常见视觉模型名称，未知模型保守视为不支持。
     */
    public boolean supportsVision() {
        if (visionCapable != null) {
            return visionCapable;
        }
        String model = effectiveModelId().toLowerCase(java.util.Locale.ROOT);
        if (model.isBlank()) {
            return false;
        }
        return switch (provider) {
            case DEEPSEEK -> false;
            case OPENAI -> model.startsWith("gpt-4o") || model.startsWith("gpt-4.1") || model.startsWith("gpt-5")
                    || model.startsWith("o1") || model.startsWith("o3") || model.startsWith("o4")
                    || model.startsWith("chatgpt-4o");
            case QWEN -> model.contains("vl") || model.contains("omni") || model.contains("qvq");
            case CUSTOM -> model.contains("vision") || model.contains("gpt-4o") || model.contains("gpt-4.1")
                    || model.contains("gpt-5") || model.contains("omni") || model.contains("gemini")
                    || model.contains("claude") || model.contains("-vl") || model.contains("vl-")
                    || model.contains("qvq");
        };
    }

    public AppSettings withVision(Boolean next) {
        return new AppSettings(provider, baseUrl, modelId, apiKey, theme, zoomPercent, contextWindowOverride, next, maxToolRounds);
    }
}
