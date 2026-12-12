package com.sprig.ui;

import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import com.sprig.ui.WorkbenchLayout.Edge;
import com.sprig.ui.WorkbenchLayout.Pane;

import java.util.*;
import java.util.function.*;

/** 所有导航和拖放走同一布局模型，重新挂载时保留页面实例。 */
final class Workbench extends BorderPane {
    interface Page {
        Node view();
        default boolean canClose() { return true; }
        default void dispose() {}
        default void find(String text) {}
        default void focus() { view().requestFocus(); }
    }

    final WorkbenchLayout layout = new WorkbenchLayout();
    private final Map<ContentKey, Page> pages = new HashMap<>();
    private final Map<Pane, TabPane> groups = new LinkedHashMap<>();
    private final Map<ContentKey, Tab> tabs = new HashMap<>();
    private final Function<ContentKey, Page> factory;
    private final Function<ContentKey, String> title;
    private final Consumer<ContentKey> selected;
    private final Runnable changed;
    private final Set<ContentKey> running = new HashSet<>();
    private ContentKey dragging;
    private boolean rebuilding;
    private static final PseudoClass ACTIVE = PseudoClass.getPseudoClass("active");

    Workbench(Function<ContentKey, Page> factory, Function<ContentKey, String> title,
              Consumer<ContentKey> selected, Runnable changed) {
        this.factory = factory;
        this.title = title;
        this.selected = selected;
        this.changed = changed;
        setMinSize(0, 0);
        sceneProperty().addListener((o, old, scene) -> {
            if (scene != null) scene.focusOwnerProperty().addListener((p, from, to) -> focusOwner(to));
        });
    }

    private void focusOwner(Node node) {
        if (rebuilding) return;
        for (Node n = node; n != null; n = n.getParent()) {
            if (n instanceof TabPane pane && pane.getUserData() instanceof Pane group && groups.containsKey(group)) {
                activate(group.selected);
                return;
            }
        }
    }

    Page current() { return pages.get(layout.active.selected); }
    Collection<Page> pages() { return List.copyOf(pages.values()); }

    void open(ContentKey key, boolean permanent, boolean side) {
        if (key == null) return;
        Pane target = layout.active;
        boolean split = side && !target.tabs.isEmpty() && layout.owner(key) == null;
        if (layout.owner(key) != null) {
            if (permanent || side) pin(key);
            focus(key);
            return;
        }
        layout.open(key, permanent || side);
        if (split) layout.move(key, target, 0, Edge.RIGHT);
        rebuild();
        if (permanent && current() != null) current().focus();
    }

    void pin(ContentKey key) {
        layout.pin(key);
        if (tabs.containsKey(key)) tabs.get(key).getStyleClass().remove("preview");
        changed.run();
    }

    void focus(ContentKey key) {
        Pane group = layout.owner(key);
        if (group == null) return;
        groups.get(group).getSelectionModel().select(tabs.get(key));
        activate(key);
        if (current() != null) current().focus();
    }

    private void activate(ContentKey key) {
        if (rebuilding || key == null || layout.owner(key) == null) return;
        layout.select(key);
        groups.forEach((g, pane) -> pane.pseudoClassStateChanged(ACTIVE, g == layout.active));
        selected.accept(key);
        changed.run();
    }

    void close(ContentKey key) {
        if (key == null || layout.owner(key) == null) return;
        Page page = pages.get(key);
        if (page != null && !page.canClose()) return;
        layout.close(key);
        rebuild();
    }

    void closeWhere(Predicate<ContentKey> test) {
        for (ContentKey key : List.copyOf(tabs.keySet())) {
            if (test.test(key)) close(key);
        }
    }

    boolean canLeave() {
        return pages().stream().allMatch(Page::canClose);
    }

    void clear() {
        pages.values().forEach(Page::dispose);
        pages.clear();
        layout.restore(null, null, k -> false);
        rebuild();
    }

    void split(ContentKey key, Edge edge) {
        if (key == null) return;
        layout.move(key, layout.owner(key), 0, edge);
        rebuild();
    }

    void running(ContentKey key, boolean busy) {
        if (busy) running.add(key);
        else running.remove(key);
        Tab tab = tabs.get(key);
        if (tab != null) ((Label) tab.getUserData()).setGraphic(symbol(key));
    }

    private Node symbol(ContentKey key) {
        if (!running.contains(key)) return Icons.glyph(key.file() ? "file-text" : "message-square");
        ProgressIndicator indicator = new ProgressIndicator();
        indicator.setPrefSize(14, 14);
        indicator.setMaxSize(14, 14);
        return indicator;
    }

    void refreshTitles() {
        tabs.forEach((key, tab) -> {
            ((Label) tab.getUserData()).setText(title.apply(key));
            tab.getTooltip().setText(key.file() ? key.id() : title.apply(key));
        });
    }

    void rebuild() {
        rebuilding = true;
        try {
            tabs.values().forEach(tab -> tab.setContent(null));
            groups.clear();
            tabs.clear();
            pages.entrySet().removeIf(entry -> {
                if (layout.owner(entry.getKey()) != null) return false;
                entry.getValue().dispose();
                return true;
            });
            setCenter(layout.root.leaf() && layout.root.tabs.isEmpty()
                    ? new Label("从侧栏打开话题或文件，或按 Ctrl+P") : render(layout.root));
        } finally {
            rebuilding = false;
        }
        activate(layout.active.selected);
        if (layout.active.selected == null) { selected.accept(null); changed.run(); }
    }

    private Node render(Pane node) {
        if (node.leaf()) return group(node);
        SplitPane split = new SplitPane(render(node.first), render(node.second));
        split.setMinSize(0, 0);
        split.setOrientation(node.vertical ? Orientation.VERTICAL : Orientation.HORIZONTAL);
        split.setDividerPosition(0, node.ratio);
        split.getDividers().getFirst().positionProperty().addListener((o, old, value) -> {
            if (split.getScene() != null && !rebuilding) {
                node.ratio = value.doubleValue();
                changed.run();
            }
        });
        return split;
    }

    private TabPane group(Pane group) {
        TabPane pane = new TabPane();
        pane.setUserData(group);
        groups.put(group, pane);
        pane.setMinSize(0, 0);
        pane.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        pane.getStyleClass().add("workbench-tabs");
        for (ContentKey key : group.tabs) pane.getTabs().add(tab(key, group));
        pane.getSelectionModel().select(tabs.get(group.selected));
        showPage(group.selected);
        pane.getSelectionModel().selectedItemProperty().addListener((o, old, tab) -> {
            if (rebuilding || tab == null) return;
            ContentKey key = (ContentKey) tab.getProperties().get("content");
            showPage(key);
            activate(key);
        });
        pane.addEventFilter(MouseEvent.MOUSE_PRESSED, e -> activate(group.selected));
        installDrop(pane, group);
        return pane;
    }

    private void showPage(ContentKey key) {
        if (key == null) return;
        Page page = pages.computeIfAbsent(key, factory);
        tabs.get(key).setContent(page.view());
    }

    private Tab tab(ContentKey key, Pane group) {
        Tab tab = new Tab();
        tabs.put(key, tab);
        tab.getProperties().put("content", key);
        Label label = new Label(title.apply(key), symbol(key));
        label.getStyleClass().add("tab-title");
        label.setMinWidth(0);
        label.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(label, javafx.scene.layout.Priority.ALWAYS);
        tab.setUserData(label);
        HBox header = new HBox(4, label, Icons.button("x", "关闭", () -> close(key)));
        header.getStyleClass().add("tab-caption");
        header.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        tab.setGraphic(header);
        tab.setTooltip(new Tooltip(key.file() ? key.id() : title.apply(key)));
        if (key.equals(group.preview)) tab.getStyleClass().add("preview");
        header.setOnMouseClicked(e -> {
            if (e.getButton() == MouseButton.MIDDLE) close(key);
            else if (e.getClickCount() == 2) pin(key);
        });
        tab.setContextMenu(new ContextMenu(
                item("向右拆分", () -> split(key, Edge.RIGHT)), item("向下拆分", () -> split(key, Edge.BOTTOM)),
                item("转为正式标签", () -> pin(key)), new SeparatorMenuItem(),
                item("关闭", () -> close(key)), item("关闭其他", () -> closeWhere(k -> !k.equals(key))),
                item("关闭全部", () -> closeWhere(k -> true))));
        header.setOnDragDetected(e -> {
            dragging = key;
            ClipboardContent payload = new ClipboardContent();
            payload.putString("sprig-tab");
            header.startDragAndDrop(TransferMode.MOVE).setContent(payload);
            e.consume();
        });
        header.setOnDragDone(e -> dragging = null);
        return tab;
    }

    static MenuItem item(String name, Runnable action) {
        MenuItem item = new MenuItem(name);
        item.setOnAction(e -> action.run());
        return item;
    }

    private void installDrop(TabPane pane, Pane group) {
        pane.addEventFilter(DragEvent.DRAG_OVER, e -> {
            if (dragging == null) return;
            e.acceptTransferModes(TransferMode.MOVE);
            Edge edge = edge(pane, e);
            pane.setId(edge == null ? "drop-center" : "drop-" + edge.name().toLowerCase(Locale.ROOT));
            e.consume();
        });
        pane.setOnDragExited(e -> pane.setId(null));
        pane.addEventFilter(DragEvent.DRAG_DROPPED, e -> {
            if (dragging == null) return;
            int index = group.tabs.size();
            for (ContentKey key : group.tabs) {
                Node head = tabs.get(key).getGraphic();
                var bounds = head.localToScene(head.getBoundsInLocal());
                if (e.getSceneY() <= bounds.getMaxY() + 6 && e.getSceneX() < bounds.getCenterX()) {
                    index = group.tabs.indexOf(key);
                    break;
                }
            }
            layout.move(dragging, group, index, edge(pane, e));
            dragging = null;
            e.setDropCompleted(true);
            e.consume();
            Platform.runLater(this::rebuild);
        });
    }

    private Edge edge(TabPane pane, DragEvent e) {
        var p = pane.sceneToLocal(e.getSceneX(), e.getSceneY());
        if (p.getY() < 34) return null;
        if (p.getX() < pane.getWidth() * .18) return Edge.LEFT;
        if (p.getX() > pane.getWidth() * .82) return Edge.RIGHT;
        if (p.getY() < 34 + (pane.getHeight() - 34) * .18) return Edge.TOP;
        if (p.getY() > pane.getHeight() * .82) return Edge.BOTTOM;
        return null;
    }
}
