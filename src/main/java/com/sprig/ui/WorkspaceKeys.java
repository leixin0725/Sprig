package com.sprig.ui;

import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.VBox;
import java.util.*;
import static com.sprig.ui.WorkbenchLayout.Edge.RIGHT;

/** 工作台只处理明确分配给它的组合键，输入和对话框各自处理提交。 */
final class WorkspaceKeys {
    private WorkspaceKeys() {}

    static void install(MainWindow window) {
        window.addEventFilter(KeyEvent.KEY_PRESSED, event -> handle(window, event));
    }

    private static void handle(MainWindow w, KeyEvent event) {
        if (w.workspace() == null || !event.isControlDown() || event.isAltDown() || event.isShiftDown() || event.isMetaDown()) return;
        Workbench bench = w.bench;
        var layout = bench.layout;
        KeyCode key = event.getCode();
        switch (key) {
            case B -> w.sidebar.toggle();
            case P -> quickOpen(w);
            case TAB -> bench.focus(layout.previous());
            case W -> bench.close(layout.active.selected);
            case BACK_SLASH -> bench.split(layout.active.selected, RIGHT);
            case F -> {
                var page = bench.current();
                if (page != null) w.dialogs.prompt("在当前内容中查找", "").ifPresent(page::find);
            }
            default -> {
                int index = key.getCode() - KeyCode.DIGIT1.getCode();
                if (index < 0 || index > 8) return;
                var groups = layout.groups();
                if (index < groups.size()) bench.focus(groups.get(index).selected);
            }
        }
        event.consume();
        w.changed();
    }

    static void quickOpen(MainWindow w) {
        Map<ContentKey, String> items = new LinkedHashMap<>();
        w.nodes.values().stream().filter(n -> !n.archived()).forEach(n ->
                items.put(w.topic(n.id()), "话题    " + path(w, n.id())));
        w.catalog.entries().forEach(e -> items.put(w.file(e.relativePath()), "文件    " + e.relativePath()));
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("快速打开");
        w.themeManager.styleDialog(dialog);
        TextField query = new TextField();
        query.setPromptText("搜索话题或文件路径");
        ListView<ContentKey> list = new ListView<>();
        list.setPrefSize(500, 300);
        list.setCellFactory(v -> new ListCell<>() {
            @Override protected void updateItem(ContentKey key, boolean empty) {
                super.updateItem(key, empty);
                setText(empty ? null : items.get(key));
            }
        });
        query.textProperty().addListener((o, old, value) -> {
            list.getItems().setAll(items.keySet().stream().filter(k -> items.get(k)
                    .toLowerCase(Locale.ROOT).contains(value.toLowerCase(Locale.ROOT))).toList());
            list.getSelectionModel().selectFirst();
        });
        query.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.DOWN || e.getCode() == KeyCode.UP) {
                if (e.getCode() == KeyCode.DOWN) list.getSelectionModel().selectNext();
                else list.getSelectionModel().selectPrevious();
                list.scrollTo(list.getSelectionModel().getSelectedIndex());
                e.consume();
            }
        });
        list.getItems().setAll(items.keySet());
        list.getSelectionModel().selectFirst();
        list.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) dialog.setResult(ButtonType.OK);
        });
        dialog.getDialogPane().setContent(new VBox(6, query, list));
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        dialog.setOnShown(e -> query.requestFocus());
        if (dialog.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;
        ContentKey selected = list.getSelectionModel().getSelectedItem();
        if (selected == null) return;
        if (selected.file()) w.openPath(selected.id(), true);
        else w.bench.open(selected, true, false);
    }

    private static String path(MainWindow w, String id) {
        Deque<String> parts = new ArrayDeque<>();
        for (var node = w.nodes.get(id); node != null; node = w.nodes.get(node.parentId())) {
            parts.addFirst(node.title());
        }
        return String.join(" / ", parts);
    }
}
