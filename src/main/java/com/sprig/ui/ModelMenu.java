package com.sprig.ui;

import com.sprig.domain.ModelCatalog;
import com.sprig.domain.ModelCatalog.Profile;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;

import java.util.Objects;

/** 按真实选择打勾，按钮始终显示实际生效的配置。 */
final class ModelMenu extends MenuButton {
    private final MainWindow window;
    private final String workspaceId;

    ModelMenu(MainWindow window, String workspaceId) {
        this.window = window;
        this.workspaceId = workspaceId;
        setMinWidth(40);
        setMaxWidth(240);
        setMnemonicParsing(false);
        refresh();
    }

    void refresh() {
        ModelCatalog catalog = window.settingsService.catalog();
        String selection = catalog.selection(workspaceId);
        String name = catalog.effective(workspaceId).name();
        String scope = workspaceId == null ? "全局默认" : "仅当前工作区";
        setText(name);
        setTooltip(new Tooltip(scope + " · " + name));
        MenuItem title = new MenuItem(scope);
        title.setDisable(true);
        getItems().setAll(title);
        ToggleGroup group = new ToggleGroup();
        if (workspaceId != null) {
            boolean invalid = selection != null && !selection.equals(catalog.effective(workspaceId).id());
            if (invalid) {
                MenuItem warning = new MenuItem("原配置已失效，已回退全局默认");
                warning.setDisable(true);
                getItems().add(warning);
            }
            addChoice(group, "跟随全局默认（" + catalog.effective(null).name() + "）", null, selection == null || invalid);
        }
        for (Profile profile : catalog.profiles()) {
            addChoice(group, profile.name(), profile.id(), Objects.equals(selection, profile.id()));
        }
        MenuItem manage = new MenuItem("管理模型…");
        manage.setOnAction(event -> window.openSettingsDialog());
        getItems().addAll(new SeparatorMenuItem(), manage);
    }

    private void addChoice(ToggleGroup group, String name, String id, boolean selected) {
        RadioMenuItem item = new RadioMenuItem(name);
        item.setMnemonicParsing(false);
        item.setToggleGroup(group);
        item.setSelected(selected);
        item.setOnAction(event -> choose(id));
        getItems().add(item);
    }

    private void choose(String id) {
        window.setDisable(true);
        window.tasks.run(() -> {
            window.settingsService.select(workspaceId, id);
            return true;
        }, ignored -> window.setDisable(false), error -> {
            window.setDisable(false);
            refresh();
            window.tasks.error(error);
        });
    }
}
