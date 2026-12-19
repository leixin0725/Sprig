package com.sprig.ui;

import com.sprig.application.SourceReferenceService;
import com.sprig.application.SourceReferenceService.SourceView;
import com.sprig.application.WorkspaceFileService.WorkspaceFileEntry;
import javafx.geometry.Bounds;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.*;
import javafx.stage.Popup;
import java.util.*;

final class NodeFilesPopover {
    private static final int PREVIEW = 3;
    final Button button = Icons.button("list-todo", "节点摘要", this::toggle);
    private final MainWindow w;
    private final ContentKey key;
    private final Popup popup = new Popup();
    private final VBox body = new VBox(5);
    private final ScrollPane scroll = new ScrollPane(body);
    private final Set<String> expanded = new HashSet<>();
    private int generation;

    NodeFilesPopover(MainWindow w, ContentKey key) {
        this.w = w;
        this.key = key;
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.getStyleClass().add("summary-scroll");
        // 阴影只合成背景，避免将文字一起绘制到离屏纹理。
        var background = new Region();
        background.getStyleClass().add("summary-background");
        background.setMouseTransparent(true);
        var content = new StackPane(scroll);
        content.getStyleClass().add("summary-content");
        var card = new StackPane(background, content);
        card.getStyleClass().addAll("root", "file-summary");
        popup.getScene().getRoot().getStyleClass().add("summary-popup");
        popup.getContent().add(card);
        popup.setAutoHide(true);
        popup.setHideOnEscape(true);
        popup.setAutoFix(true);
        popup.setAnchorLocation(Popup.AnchorLocation.CONTENT_TOP_RIGHT);
        popup.setOnHidden(e -> {
            generation++;
            expanded.clear();
            scroll.setVvalue(0);
        });
        button.visibleProperty().addListener((o, old, visible) -> { if (!visible) hide(); });
        button.sceneProperty().addListener((o, old, scene) -> hide());
        button.localToSceneTransformProperty().addListener(o -> position());
    }

    void hide() { popup.hide(); }

    private void toggle() {
        if (popup.isShowing()) {
            hide();
            return;
        }
        var scene = button.getScene();
        var bounds = button.localToScreen(button.getBoundsInLocal());
        if (bounds == null) return;
        popup.getScene().getStylesheets().setAll(scene.getStylesheets());
        w.themeManager.stylePopupRoot(popup.getScene().getRoot());
        scroll.setPrefViewportWidth(Math.min(306, Math.max(120, scene.getWidth() - 60)));
        scroll.setMaxHeight(Math.max(100, Math.min(460, scene.getHeight() - 120)));
        body.getChildren().setAll(new Label("正在读取…"));
        popup.show(button, anchorX(bounds), anchorY(bounds));
        refresh();
    }

    private double anchorX(Bounds bounds) {
        double scale = button.getScene().getWindow().getOutputScaleX();
        return Math.round(bounds.getMaxX() * scale) / scale;
    }

    private double anchorY(Bounds bounds) {
        double scale = button.getScene().getWindow().getOutputScaleY();
        return Math.round((bounds.getMaxY() + 6) * scale) / scale;
    }

    private void position() {
        if (!popup.isShowing()) return;
        var bounds = button.localToScreen(button.getBoundsInLocal());
        if (bounds == null) hide();
        else {
            popup.setAnchorX(anchorX(bounds));
            popup.setAnchorY(anchorY(bounds));
        }
    }

    void refresh() {
        if (!popup.isShowing()) return;
        int revision = ++generation;
        w.tasks.run(this::loadSources, sources -> {
            if (revision == generation && popup.isShowing()) render(sources);
        });
    }

    private List<SourceView> loadSources() {
        if (w.sourceReferences != null) return w.sourceReferences.nodeSources(key.workspace(), key.id());
        return w.chat.fileSources(key.id()).stream().map(FilePresentation::legacySource).toList();
    }

    private void render(List<SourceView> sources) {
        var topic = w.nodes.get(key.id());
        if (topic == null) { hide(); return; }
        String dir = topic.dirRelativePath() + "/";
        String cognition = dir + "cognition.md";
        List<String> output = w.catalog.entries().stream()
                .filter(f -> f.relativePath().startsWith(dir) && !f.relativePath().equals(cognition))
                .sorted(Comparator.comparing(WorkspaceFileEntry::lastModified).reversed())
                .map(WorkspaceFileEntry::relativePath).toList();
        body.getChildren().clear();
        groupPaths("节点认知", List.of(cognition));
        groupPaths("输出内容", output);
        groupSources("来源", sources);
    }

    private void groupPaths(String title, List<String> paths) {
        int count = paths.size();
        if (!heading(title, count)) return;
        boolean full = expanded.contains(title);
        paths.stream().limit(full ? count : PREVIEW).forEach(path -> body.getChildren().add(pathRow(path)));
        more(title, full, count);
    }

    private void groupSources(String title, List<SourceView> sources) {
        int count = sources.size();
        if (!heading(title, count)) return;
        boolean full = expanded.contains(title);
        sources.stream().limit(full ? count : PREVIEW).forEach(view -> body.getChildren().add(sourceRow(view)));
        more(title, full, count);
    }

    private boolean heading(String title, int count) {
        if (!body.getChildren().isEmpty()) body.getChildren().add(new Separator());
        var heading = new Label(title);
        heading.getStyleClass().add("summary-heading");
        body.getChildren().add(heading);
        if (count > 0) return true;
        Label empty = new Label("暂无" + title);
        empty.setOpacity(.5);
        body.getChildren().add(empty);
        return false;
    }

    private void more(String title, boolean full, int count) {
        if (count <= PREVIEW) return;
        var link = new Hyperlink(full ? "收起" : "查看全部 (" + count + ")");
        link.setOnAction(event -> {
            if (full) expanded.remove(title);
            else expanded.add(title);
            refresh();
        });
        body.getChildren().add(link);
    }

    private Label row(String text) {
        var row = new Label(text);
        row.setMaxWidth(Double.MAX_VALUE);
        row.setMinWidth(0);
        row.setAlignment(Pos.CENTER_LEFT);
        row.getStyleClass().add("summary-file");
        return row;
    }

    private Label pathRow(String path) {
        var file = w.catalog.find(path);
        if (file == null) {
            var missing = row("不可用 · " + path);
            missing.setTooltip(new Tooltip(path));
            missing.setOpacity(.5);
            return missing;
        }
        var row = row(file.name());
        row.setTooltip(new Tooltip(FilePresentation.tooltip(file)));
        row.setGraphic(Icons.glyph(file.cognitionFile() ? "brain" : FilePresentation.icon(path)));
        row.setContextMenu(w.filesPanel.fileMenu(file, false));
        row.setOnMouseClicked(event -> {
            if (event.getButton() == MouseButton.PRIMARY && event.isStillSincePress()) {
                hide();
                w.openPath(path, true);
            }
        });
        FileTransfer.source(w, row, () -> file);
        row.setOnDragDone(e -> hide());
        return row;
    }

    private Label sourceRow(SourceView view) {
        boolean blocked = view.missing() || !view.openable();
        String text = view.formattedLabel();
        if (view.stale()) text += " · " + FilePresentation.STALE_LABEL;
        else if (view.missing()) text += " · " + FilePresentation.MISSING_LABEL;
        var row = row(text);
        row.setTooltip(new Tooltip(FilePresentation.sourceTooltip(view)));
        row.setGraphic(Icons.glyph(FilePresentation.icon(view.path())));
        row.getStyleClass().add(view.missing() ? "source-missing" : view.stale() ? "source-stale" : "source-fresh");
        row.setContextMenu(sourceMenu(view));
        if (blocked) {
            row.setOpacity(.5);
        } else {
            row.setOnMouseClicked(event -> {
                if (event.getButton() == MouseButton.PRIMARY && event.isStillSincePress()) {
                    hide();
                    w.openExternal(view.path());
                }
            });
        }
        var file = w.catalog.find(view.path());
        if (file != null) {
            FileTransfer.source(w, row, () -> file);
            row.setOnDragDone(e -> hide());
        }
        return row;
    }

    private ContextMenu sourceMenu(SourceView view) {
        MenuItem open = Workbench.item("打开（默认应用）", () -> {
            hide();
            w.openExternal(view.path());
        });
        open.setDisable(!view.openable());
        return new ContextMenu(open,
                Workbench.item("复制路径", () -> MainWindow.copyText(view.path())),
                Workbench.item("复制位置", () -> MainWindow.copyText(
                        FilePresentation.sourceLocation(view.path(), view.location()))));
    }
}
