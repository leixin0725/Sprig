package com.sprig.domain;

/**
 * 界面主题模式。
 */
public enum AppTheme {
    LIGHT("浅色 (AAEL)"),
    DARK("深色 (Nessum)");

    private final String displayName;

    AppTheme(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }

    public static AppTheme fromName(String raw) {
        if (raw == null || raw.isBlank()) {
            return LIGHT;
        }
        try {
            return AppTheme.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            return LIGHT;
        }
    }
}
