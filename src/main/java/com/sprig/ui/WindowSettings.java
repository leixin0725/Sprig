package com.sprig.ui;

import com.sprig.domain.AppSettings;
import com.sprig.application.SettingsSnapshot;
import javafx.application.Platform;
import javafx.scene.control.Label;

/** 同步运行模式、当前模型和窗口外观，保存失败时撤销预览。 */
final class WindowSettings {
    final Label badge = new Label();
    private final MainWindow window;
    private final ScaledWorkbench view;
    private final String mode;
    private final Runnable changed = () -> Platform.runLater(this::refreshBadge);

    WindowSettings(MainWindow window, ScaledWorkbench view, String mode) {
        this.window = window;
        this.view = view;
        this.mode = mode;
        badge.getStyleClass().add("mode-badge");
        badge.setMaxWidth(Double.MAX_VALUE);
        window.settingsService.addListener(changed);
    }

    void open() {
        var service = window.settingsService;
        var dialog = new SettingsDialog(service, window.themeManager, view::setZoom);
        dialog.showAndWait().ifPresent(updated -> {
            window.setDisable(true);
            window.tasks.run(() -> {
                service.updateSettings(updated);
                return service.snapshot();
            }, this::apply, error -> {
                apply(service.snapshot());
                window.tasks.error(error);
            });
        });
    }

    private void apply(SettingsSnapshot settings) {
        window.themeManager.applyAppearance(settings.appearance());
        view.setZoom(settings.appearance().zoomPercent());
        window.setDisable(false);
    }

    void refreshBadge() {
        AppSettings settings = window.settingsService.effective(window.workspace());
        badge.setText(mode.contains("预览") ? mode : mode + " · " + settings.provider().displayName()
                + " (" + settings.effectiveModelId() + ")");
    }

    void dispose() { window.settingsService.removeListener(changed); }
}
