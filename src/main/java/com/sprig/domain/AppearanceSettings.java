package com.sprig.domain;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 全局界面外观，独立于模型配置保存与预览。
 *
 * @param theme 当前深浅主题
 * @param zoomPercent 全局缩放百分比，只接受受支持的档位范围
 * @param accentLight 浅色强调色覆盖值；null 表示使用浅色主题默认强调色
 * @param accentDark 深色强调色覆盖值；null 表示使用深色主题默认强调色
 */
public record AppearanceSettings(AppTheme theme, int zoomPercent, String accentLight, String accentDark) {
    public static final int DEFAULT_ZOOM = 100;
    private static final Pattern ACCENT = Pattern.compile("#[0-9A-Fa-f]{6}");

    public AppearanceSettings(AppTheme theme, int zoomPercent) {
        this(theme, zoomPercent, null, null);
    }

    public AppearanceSettings {
        if (zoomPercent < 80 || zoomPercent > 150) zoomPercent = DEFAULT_ZOOM;
        theme = theme == null ? AppTheme.LIGHT : theme;
        accentLight = canonicalAccent(accentLight);
        accentDark = canonicalAccent(accentDark);
    }

    public static AppearanceSettings defaults() {
        return new AppearanceSettings(AppTheme.LIGHT, DEFAULT_ZOOM);
    }

    /** 空值恢复主题默认；非空值必须是六位不透明 sRGB 色值。 */
    public static String canonicalAccent(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String value = raw.trim();
        if (!ACCENT.matcher(value).matches()) {
            throw new IllegalArgumentException("强调色必须是 #RRGGBB 格式");
        }
        return value.toUpperCase(Locale.ROOT);
    }

    public String accentOverride(AppTheme target) {
        return target == AppTheme.DARK ? accentDark : accentLight;
    }

    public AppearanceSettings withTheme(AppTheme next) {
        return new AppearanceSettings(next, zoomPercent, accentLight, accentDark);
    }

    public AppearanceSettings withZoom(int next) {
        return new AppearanceSettings(theme, next, accentLight, accentDark);
    }

    public AppearanceSettings withAccent(AppTheme target, String color) {
        return target == AppTheme.DARK
                ? new AppearanceSettings(theme, zoomPercent, accentLight, color)
                : new AppearanceSettings(theme, zoomPercent, color, accentDark);
    }
}
