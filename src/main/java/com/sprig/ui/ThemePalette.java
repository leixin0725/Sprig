package com.sprig.ui;

import com.sprig.domain.AppTheme;
import com.sprig.domain.AppearanceSettings;
import javafx.scene.paint.Color;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 可配置交互强调色的唯一来源，同时保存两套既有默认外观对应的强调派生值。
 *
 * <p>中性表面、文字与阅读语义色仍由原有主题样式表负责；这里只接管强调色及
 * 依赖它的前景、焦点晕、选区、主按钮和链接状态。默认值逐项保持既有视觉结果，
 * 用户自定义时则从唯一基准按相对规则派生。</p>
 */
final class ThemePalette {
    private static final String LIGHT_ACCENT = "#7A383F";
    private static final String DARK_ACCENT = "#85C7C0";
    private static final Color HIGH_CONTRAST_LIGHT = Color.web("#FFFFFF");
    private static final Color HIGH_CONTRAST_DARK = Color.web("#0B1211");

    private record Legacy(Color page, Color surface, Color raised, Color focusHaloColor,
                          String onAccent, String onAccentSurface, String primaryBg, String primaryBorder,
                          String primaryText, String primaryHover, String selectionBar, double focusAlpha) {}

    private static final Legacy LIGHT = new Legacy(
            Color.web("#E5E2DA"), Color.web("#DCD7CE"), Color.web("#F4F1EC"), Color.web(LIGHT_ACCENT),
            "#E5E2DA", "#DCD7CE", "#7A383F", "#662D33", "#FAF8F5", "#8A4048", "#7A383F", .18);
    private static final Legacy DARK = new Legacy(
            Color.web("#262626"), Color.web("#212121"), Color.web("#1D1D1D"), Color.web(DARK_ACCENT),
            "#262626", "#212121", "#2F5E59", "#85C7C0", "#FFE6B7", "#386F69", "#2F5E59", .20);

    private ThemePalette() {}

    record Resolved(AppTheme theme, Map<String, String> nativeVars, Map<String, String> webVars) {
        String nativeStyle() {
            return declarations(nativeVars);
        }

        String webStyle() {
            return declarations(webVars);
        }

        String nativeValue(String role) {
            String value = nativeVars.get(role);
            if (value == null) throw new IllegalArgumentException("缺少界面强调色角色 " + role);
            return value;
        }

        String webValue(String role) {
            String value = webVars.get(role);
            if (value == null) throw new IllegalArgumentException("缺少阅读强调色角色 " + role);
            return value;
        }

        private static String declarations(Map<String, String> values) {
            StringBuilder css = new StringBuilder();
            values.forEach((name, value) -> css.append(name).append(": ").append(value).append("; "));
            return css.toString();
        }
    }

    static String defaultAccent(AppTheme theme) {
        return theme == AppTheme.DARK ? DARK_ACCENT : LIGHT_ACCENT;
    }

    static Resolved resolve(AppTheme theme, AppearanceSettings appearance) {
        return resolve(theme, appearance == null ? null : appearance.accentOverride(theme));
    }

    static Resolved resolve(AppTheme theme, String accentOverride) {
        boolean dark = theme == AppTheme.DARK;
        Legacy legacy = dark ? DARK : LIGHT;
        String raw = accentOverride == null || accentOverride.isBlank() ? null : AppearanceSettings.canonicalAccent(accentOverride);
        boolean custom = raw != null && !raw.equals(defaultAccent(theme));
        Color accent = Color.web(raw == null ? defaultAccent(theme) : raw);
        Color halo = alpha(accent, legacy.focusAlpha());

        String onAccent;
        String onAccentSurface;
        String primaryBg;
        String primaryBorder;
        String primaryText;
        String primaryHover;
        String selectionBar;
        if (!custom) {
            onAccent = legacy.onAccent();
            onAccentSurface = legacy.onAccentSurface();
            primaryBg = legacy.primaryBg();
            primaryBorder = legacy.primaryBorder();
            primaryText = legacy.primaryText();
            primaryHover = legacy.primaryHover();
            selectionBar = legacy.selectionBar();
        } else {
            Color foreground = bestForeground(accent);
            Color away = awayFrom(foreground);
            onAccent = hex(foreground);
            onAccentSurface = onAccent;
            primaryBg = hex(accent);
            primaryBorder = hex(mix(accent, away, .12));
            primaryText = onAccent;
            primaryHover = hex(mix(accent, away, .10));
            selectionBar = hex(accent);
        }

        Map<String, String> nativeVars = new LinkedHashMap<>();
        nativeVars.put("-sprig-accent", hex(accent));
        nativeVars.put("-sprig-on-accent", onAccent);
        nativeVars.put("-sprig-on-accent-surface", onAccentSurface);
        nativeVars.put("-sprig-primary-bg", primaryBg);
        nativeVars.put("-sprig-primary-border", primaryBorder);
        nativeVars.put("-sprig-primary-text", primaryText);
        nativeVars.put("-sprig-primary-hover", primaryHover);
        nativeVars.put("-fx-accent", hex(accent));
        nativeVars.put("-fx-focus-color", hex(accent));
        nativeVars.put("-fx-faint-focus-color", rgba(halo));
        nativeVars.put("-fx-selection-bar", selectionBar);

        Map<String, String> webVars = new LinkedHashMap<>();
        webVars.put("--link", hex(accent));
        // 完成态是独立语义色：浅色保留既有默认值，深色使用中性色，不随交互强调色改变。
        webVars.put("--done", dark ? "#999999" : "#7A383F");

        return new Resolved(theme, Map.copyOf(nativeVars), Map.copyOf(webVars));
    }

    /** 返回用户可读的错误；null 表示该覆盖值可用。默认值本身不需要校验。 */
    static String validateAccent(AppTheme theme, String raw) {
        if (raw == null || raw.isBlank()) return null;
        if (AppearanceSettings.canonicalAccent(raw).equals(defaultAccent(theme))) return null;
        Resolved palette = resolve(theme, raw);
        Legacy legacy = theme == AppTheme.DARK ? DARK : LIGHT;
        String themeName = theme.displayName();
        Color accent = Color.web(palette.nativeValue("-sprig-accent"));
        for (Map.Entry<String, Color> surface : Map.of("页面", legacy.page(), "表面", legacy.surface(), "控件底", legacy.raised()).entrySet()) {
            if (contrast(accent, surface.getValue()) < 4.5) {
                return themeName + "强调色在" + surface.getKey() + "上对比度不足 4.5:1，请选择更易读的颜色。";
            }
        }
        Color onAccent = Color.web(palette.nativeValue("-sprig-on-accent"));
        Color primaryBg = Color.web(palette.nativeValue("-sprig-primary-bg"));
        Color primaryHover = Color.web(palette.nativeValue("-sprig-primary-hover"));
        if (contrast(onAccent, accent) < 4.5 || contrast(onAccent, primaryBg) < 4.5 || contrast(onAccent, primaryHover) < 4.5) {
            return themeName + "强调色上的文字对比度不足 4.5:1，请选择更易读的颜色。";
        }
        Color onSurface = Color.web(palette.nativeValue("-sprig-on-accent-surface"));
        if (contrast(onSurface, accent) < 4.5) {
            return themeName + "强调色上的提示文字对比度不足 4.5:1，请选择更易读的颜色。";
        }
        return null;
    }

    static double contrast(Color first, Color second) {
        double a = luminance(first);
        double b = luminance(second);
        return (Math.max(a, b) + .05) / (Math.min(a, b) + .05);
    }

    private static double luminance(Color color) {
        return .2126 * linear(color.getRed()) + .7152 * linear(color.getGreen()) + .0722 * linear(color.getBlue());
    }

    private static double linear(double channel) {
        return channel <= .04045 ? channel / 12.92 : Math.pow((channel + .055) / 1.055, 2.4);
    }

    private static Color bestForeground(Color background) {
        return contrast(HIGH_CONTRAST_LIGHT, background) >= contrast(HIGH_CONTRAST_DARK, background)
                ? HIGH_CONTRAST_LIGHT : HIGH_CONTRAST_DARK;
    }

    private static Color awayFrom(Color foreground) {
        return foreground.equals(HIGH_CONTRAST_LIGHT) ? Color.BLACK : Color.WHITE;
    }

    private static Color mix(Color first, Color second, double amount) {
        return new Color(
                first.getRed() + (second.getRed() - first.getRed()) * amount,
                first.getGreen() + (second.getGreen() - first.getGreen()) * amount,
                first.getBlue() + (second.getBlue() - first.getBlue()) * amount,
                first.getOpacity());
    }

    private static Color alpha(Color color, double opacity) {
        return new Color(color.getRed(), color.getGreen(), color.getBlue(), opacity);
    }

    private static String hex(Color color) {
        return String.format(Locale.ROOT, "#%02X%02X%02X", channel(color.getRed()), channel(color.getGreen()), channel(color.getBlue()));
    }

    private static String rgba(Color color) {
        return String.format(Locale.ROOT, "rgba(%d,%d,%d,%.2f)", channel(color.getRed()), channel(color.getGreen()), channel(color.getBlue()), color.getOpacity());
    }

    private static int channel(double value) {
        return (int) Math.round(value * 255);
    }
}
