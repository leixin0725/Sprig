package com.sprig.ui;

import com.sprig.domain.AppTheme;
import com.sprig.domain.AppearanceSettings;
import javafx.scene.paint.Color;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ThemePaletteTest {

    @Test
    void exposesOnlyAccentDerivedRoles() {
        Set<String> nativeRoles = Set.of(
                "-sprig-accent", "-sprig-on-accent", "-sprig-on-accent-surface",
                "-sprig-primary-bg", "-sprig-primary-border", "-sprig-primary-text", "-sprig-primary-hover",
                "-fx-accent", "-fx-focus-color", "-fx-faint-focus-color", "-fx-selection-bar");
        for (AppTheme theme : AppTheme.values()) {
            ThemePalette.Resolved palette = ThemePalette.resolve(theme, (String) null);
            assertEquals(nativeRoles, palette.nativeVars().keySet());
            assertEquals(Set.of("--link", "--done"), palette.webVars().keySet());
        }
    }

    @Test
    void defaultAccentTokensPreserveLegacyAppearanceExactly() {
        ThemePalette.Resolved light = ThemePalette.resolve(AppTheme.LIGHT, (String) null);
        assertEquals("#7A383F", light.nativeValue("-sprig-accent"));
        assertEquals("#E5E2DA", light.nativeValue("-sprig-on-accent"));
        assertEquals("#DCD7CE", light.nativeValue("-sprig-on-accent-surface"));
        assertEquals("#7A383F", light.nativeValue("-sprig-primary-bg"));
        assertEquals("#662D33", light.nativeValue("-sprig-primary-border"));
        assertEquals("#FAF8F5", light.nativeValue("-sprig-primary-text"));
        assertEquals("#8A4048", light.nativeValue("-sprig-primary-hover"));
        assertEquals("#7A383F", light.nativeValue("-fx-accent"));
        assertEquals("#7A383F", light.nativeValue("-fx-focus-color"));
        assertEquals("rgba(122,56,63,0.18)", light.nativeValue("-fx-faint-focus-color"));
        assertEquals("#7A383F", light.nativeValue("-fx-selection-bar"));
        assertEquals(Map.of("--link", "#7A383F", "--done", "#7A383F"), light.webVars());

        ThemePalette.Resolved dark = ThemePalette.resolve(AppTheme.DARK, (String) null);
        assertEquals("#85C7C0", dark.nativeValue("-sprig-accent"));
        assertEquals("#262626", dark.nativeValue("-sprig-on-accent"));
        assertEquals("#212121", dark.nativeValue("-sprig-on-accent-surface"));
        assertEquals("#2F5E59", dark.nativeValue("-sprig-primary-bg"));
        assertEquals("#85C7C0", dark.nativeValue("-sprig-primary-border"));
        assertEquals("#FFE6B7", dark.nativeValue("-sprig-primary-text"));
        assertEquals("#386F69", dark.nativeValue("-sprig-primary-hover"));
        assertEquals("#85C7C0", dark.nativeValue("-fx-accent"));
        assertEquals("#85C7C0", dark.nativeValue("-fx-focus-color"));
        assertEquals("rgba(133,199,192,0.20)", dark.nativeValue("-fx-faint-focus-color"));
        assertEquals("#2F5E59", dark.nativeValue("-fx-selection-bar"));
        assertEquals(Map.of("--link", "#85C7C0", "--done", "#999999"), dark.webVars());
    }

    @Test
    void representativeCustomAccentsPassContrast() {
        assertNull(ThemePalette.validateAccent(AppTheme.LIGHT, null));
        assertNull(ThemePalette.validateAccent(AppTheme.DARK, null));
        assertNull(ThemePalette.validateAccent(AppTheme.LIGHT, "#7A383F"));
        assertNull(ThemePalette.validateAccent(AppTheme.DARK, "#85C7C0"));
        assertNull(ThemePalette.validateAccent(AppTheme.LIGHT, "#2F5D8C"));
        assertNull(ThemePalette.validateAccent(AppTheme.DARK, "#E0A458"));
        for (AppTheme theme : AppTheme.values()) {
            for (String raw : theme == AppTheme.LIGHT
                    ? new String[]{"#2F5D8C", "#8F2D56"} : new String[]{"#E0A458", "#9BC56A"}) {
                ThemePalette.Resolved palette = ThemePalette.resolve(theme, raw);
                Color accent = Color.web(palette.nativeValue("-sprig-accent"));
                for (String role : new String[]{"-sprig-on-accent", "-sprig-primary-text"}) {
                    assertTrue(ThemePalette.contrast(Color.web(palette.nativeValue(role)), accent) >= 4.5,
                            theme + " " + raw + " " + role);
                }
                assertTrue(ThemePalette.contrast(Color.web(palette.nativeValue("-sprig-on-accent")),
                        Color.web(palette.nativeValue("-sprig-primary-hover"))) >= 4.5);
            }
        }
    }

    @Test
    void customAccentFlowsIntoAllDerivedRolesAndLinksForThatThemeOnly() {
        String customLight = "#2F5D8C";
        String customDark = "#E0A458";
        ThemePalette.Resolved light = ThemePalette.resolve(AppTheme.LIGHT, customLight);
        ThemePalette.Resolved dark = ThemePalette.resolve(AppTheme.DARK, customDark);
        assertEquals(customLight, light.nativeValue("-sprig-accent"));
        assertEquals(customLight, light.nativeValue("-fx-accent"));
        assertEquals(customLight, light.nativeValue("-fx-focus-color"));
        assertEquals(customLight, light.nativeValue("-sprig-primary-bg"));
        assertEquals(customLight, light.webValue("--link"));
        assertEquals("#7A383F", light.webValue("--done"));
        assertNotEquals("#662D33", light.nativeValue("-sprig-primary-border"));
        assertEquals("#FFFFFF", light.nativeValue("-sprig-on-accent"));
        assertNotEquals("#FAF8F5", light.nativeValue("-sprig-primary-text"));

        assertEquals(customDark, dark.nativeValue("-sprig-accent"));
        assertEquals(customDark, dark.nativeValue("-fx-selection-bar"));
        assertEquals(customDark, dark.webValue("--link"));
        assertEquals("#999999", dark.webValue("--done"));
        assertNotEquals("#2F5E59", dark.nativeValue("-sprig-primary-bg"));

        AppearanceSettings perTheme = new AppearanceSettings(AppTheme.LIGHT, 100, customLight, customDark);
        assertEquals(customLight, ThemePalette.resolve(AppTheme.LIGHT, perTheme).nativeValue("-sprig-accent"));
        assertEquals(customDark, ThemePalette.resolve(AppTheme.DARK, perTheme).nativeValue("-sprig-accent"));
    }

    @Test
    void invalidCustomAccentsAreRejectedForReadabilityAndFormat() {
        String lightError = ThemePalette.validateAccent(AppTheme.LIGHT, "#F7F4EF");
        assertTrue(lightError != null && lightError.contains("浅色") && lightError.contains("4.5:1"));
        String darkError = ThemePalette.validateAccent(AppTheme.DARK, "#151918");
        assertTrue(darkError != null && darkError.contains("深色"));
        assertThrows(IllegalArgumentException.class, () -> ThemePalette.resolve(AppTheme.LIGHT, "red"));
        assertThrows(IllegalArgumentException.class, () -> new AppearanceSettings(AppTheme.LIGHT, 100, "#12345", null));
    }
}
