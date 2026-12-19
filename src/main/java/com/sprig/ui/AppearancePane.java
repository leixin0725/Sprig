package com.sprig.ui;

import com.sprig.domain.AppTheme;
import com.sprig.domain.AppearanceSettings;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.paint.Color;
import javafx.util.StringConverter;

import java.util.Objects;
import java.util.function.IntConsumer;

/**
 * 全局外观编辑：主题、缩放和每个主题唯一的强调色。只产生预览与草稿，不直接落库。
 */
final class AppearancePane extends GridPane {
    private final ThemeManager themes;
    private final IntConsumer previewZoom;
    private final Runnable onPreview;
    private final ComboBox<AppTheme> theme = new ComboBox<>();
    private final ComboBox<Integer> zoom = new ComboBox<>();
    private final ColorPicker light = new ColorPicker();
    private final ColorPicker dark = new ColorPicker();
    private boolean loading;

    AppearancePane(AppearanceSettings initial, ThemeManager themes, IntConsumer previewZoom, Runnable onPreview) {
        this.themes = Objects.requireNonNull(themes);
        this.previewZoom = Objects.requireNonNull(previewZoom);
        this.onPreview = Objects.requireNonNull(onPreview);
        setHgap(12);
        setVgap(8);
        setPadding(new Insets(0, 16, 12, 16));
        setPrefWidth(550);
        initControls(initial);
        bindEvents();
    }

    private void initControls(AppearanceSettings initial) {
        loading = true;
        theme.getItems().setAll(AppTheme.values());
        theme.setConverter(new StringConverter<>() {
            @Override public String toString(AppTheme value) { return value == null ? "" : value.displayName(); }
            @Override public AppTheme fromString(String value) { return null; }
        });
        theme.setMaxWidth(Double.MAX_VALUE);
        theme.setValue(initial.theme());

        zoom.getItems().setAll(80, 90, 100, 110, 125, 150);
        zoom.setConverter(new StringConverter<>() {
            @Override public String toString(Integer value) { return value == null ? "" : value + "%"; }
            @Override public Integer fromString(String value) { return null; }
        });
        zoom.setMaxWidth(Double.MAX_VALUE);
        zoom.setValue(initial.zoomPercent());

        configurePicker(light, initial, AppTheme.LIGHT);
        configurePicker(dark, initial, AppTheme.DARK);

        add(new Label("界面主题:"), 0, 0);
        add(theme, 1, 0);
        add(new Label("全局缩放:"), 0, 1);
        add(zoom, 1, 1);
        add(new Label("浅色强调色:"), 0, 2);
        add(pickerRow(light, AppTheme.LIGHT), 1, 2);
        add(new Label("深色强调色:"), 0, 3);
        add(pickerRow(dark, AppTheme.DARK), 1, 3);
        GridPane.setHgrow(theme, Priority.ALWAYS);
        GridPane.setHgrow(zoom, Priority.ALWAYS);
        loading = false;
    }

    private void configurePicker(ColorPicker picker, AppearanceSettings initial, AppTheme target) {
        String override = initial.accentOverride(target);
        picker.setValue(Color.web(override == null ? ThemePalette.defaultAccent(target) : override));
        picker.setMaxWidth(Double.MAX_VALUE);
        picker.setAccessibleText(target.displayName() + "强调色");
    }

    private HBox pickerRow(ColorPicker picker, AppTheme target) {
        Button reset = new Button("恢复默认");
        reset.setAccessibleText(target.displayName() + "强调色恢复默认");
        reset.setOnAction(event -> picker.setValue(Color.web(ThemePalette.defaultAccent(target))));
        HBox row = new HBox(8, picker, reset);
        HBox.setHgrow(picker, Priority.ALWAYS);
        return row;
    }

    private void bindEvents() {
        theme.valueProperty().addListener((obs, old, value) -> preview());
        zoom.valueProperty().addListener((obs, old, value) -> preview());
        light.valueProperty().addListener((obs, old, value) -> preview());
        dark.valueProperty().addListener((obs, old, value) -> preview());
    }

    private void preview() {
        if (loading) return;
        AppearanceSettings next = value();
        themes.applyAppearance(next);
        previewZoom.accept(next.zoomPercent());
        onPreview.run();
    }

    AppearanceSettings value() {
        AppTheme selectedTheme = theme.getValue() == null ? AppTheme.LIGHT : theme.getValue();
        int selectedZoom = zoom.getValue() == null ? AppearanceSettings.DEFAULT_ZOOM : zoom.getValue();
        return new AppearanceSettings(selectedTheme, selectedZoom, override(light, AppTheme.LIGHT), override(dark, AppTheme.DARK));
    }

    /** 界面只暴露可读错误；颜色格式由 ColorPicker 保证，这里验证实际对比度。 */
    String validationError() {
        AppearanceSettings current = value();
        for (AppTheme target : AppTheme.values()) {
            String error = ThemePalette.validateAccent(target, current.accentOverride(target));
            if (error != null) return error;
        }
        return null;
    }

    private static String override(ColorPicker picker, AppTheme target) {
        Color value = picker.getValue();
        if (value == null) return null;
        String hex = String.format(java.util.Locale.ROOT, "#%02X%02X%02X",
                channel(value.getRed()), channel(value.getGreen()), channel(value.getBlue()));
        return hex.equals(ThemePalette.defaultAccent(target)) ? null : hex;
    }

    private static int channel(double value) {
        return (int) Math.round(value * 255);
    }
}
