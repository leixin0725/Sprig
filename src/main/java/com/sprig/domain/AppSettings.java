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
        int zoomPercent
) {

    public static final int DEFAULT_ZOOM = 100;

    public AppSettings(ModelProviderPreset provider, String baseUrl, String modelId, String apiKey, AppTheme theme) {
        this(provider, baseUrl, modelId, apiKey, theme, DEFAULT_ZOOM);
    }

    public AppSettings {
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
        return new AppSettings(provider, baseUrl, modelId, apiKey, Objects.requireNonNull(nextTheme), zoomPercent);
    }
}
