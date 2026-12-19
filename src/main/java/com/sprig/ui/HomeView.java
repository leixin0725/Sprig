package com.sprig.ui;

import com.sprig.application.SprigException;
import com.sprig.application.WorkspaceService;
import com.sprig.domain.AppSettings;
import com.sprig.domain.WorkspacePreview;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.*;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 主页仅保留本次运行的输入。创建成功后，重试只能打开已创建的工作区。 */
final class HomeView extends ScrollPane {
    private static final int RECENT_LIMIT = 5;
    private final MainWindow window;
    private final WorkspaceService workspaces;
    private final MessageInput editor;
    private final Label pdfNotice = FilePresentation.pdfNotice();
    private final Set<Path> attachments = new LinkedHashSet<>();
    private final VBox rows = new VBox(4);
    private final Button retry = new Button("重新打开");
    private final Hyperlink expand = new Hyperlink();
    private Pending pending;
    private boolean expanded;

    record Pending(WorkspaceService.FirstMessage result, String text, AppSettings settings) {
        WorkbenchState.Draft draft() {
            var draft = new WorkbenchState.Draft();
            draft.text = text;
            draft.refs.addAll(result.references());
            return draft;
        }
    }

    HomeView(MainWindow window, WorkspaceService workspaces) {
        this.window = window;
        this.workspaces = workspaces;
        editor = new MessageInput(window, null, "输入消息，Ctrl+Enter 发送", this::submit,
                Icons.button("paperclip", "添加文件", this::chooseFiles));
        FileTransfer.installAttachments(editor, files -> files.forEach(file -> attach(file.toPath())));
        Label title = new Label("今天想聊点什么？");
        title.getStyleClass().add("home-title");
        Label recent = new Label("最近工作区");
        recent.getStyleClass().add("home-heading");
        HBox heading = new HBox(recent, spacer(), expand);
        heading.setAlignment(Pos.CENTER_LEFT);
        VBox column = new VBox(12, title, editor, retry, heading, rows);
        VBox.setMargin(heading, new Insets(20, 0, 0, 0));
        column.setMaxWidth(900);
        column.setMinWidth(0);
        StackPane frame = new StackPane(column);
        frame.setPadding(new Insets(42, 24, 24, 24));
        frame.setMinWidth(0);
        setContent(frame);
        setFitToWidth(true);
        setHbarPolicy(ScrollBarPolicy.NEVER);
        getStyleClass().add("home");
        retry.managedProperty().bind(retry.visibleProperty());
        retry.setVisible(false);
        retry.setOnAction(event -> openPending());
        expand.setVisible(false);
        expand.setOnAction(event -> refresh(!expanded));
    }

    void refresh(boolean all) {
        rows.getChildren().clear();
        expand.setDisable(true);
        window.tasks.run(() -> workspaces.recentWorkspaces(all), items -> {
            expanded = all;
            if (items.isEmpty()) rows.getChildren().add(new Label("发送第一条消息，创建工作区"));
            items.stream().limit(all ? items.size() : RECENT_LIMIT).forEach(item -> rows.getChildren().add(row(item)));
            expand.setVisible(items.size() > RECENT_LIMIT);
            expand.setText(all ? "收起" : "全部工作区");
            expand.setDisable(false);
            if (!all) setVvalue(0);
        }, error -> {
            expand.setDisable(false);
            window.tasks.error(error);
        });
    }

    private Button row(WorkspacePreview item) {
        Label name = new Label(item.name());
        name.getStyleClass().add("home-heading");
        name.setMinWidth(0);
        Label time = new Label(relativeTime(item.time()));
        time.setMinWidth(USE_PREF_SIZE);
        Label summary = new Label(item.summary());
        summary.setWrapText(true);
        summary.setMinSize(0, 0);
        summary.getStyleClass().add("home-summary");
        VBox details = new VBox(3, new HBox(8, name, spacer(), time), summary);
        details.setMinWidth(0);
        HBox.setHgrow(details, Priority.ALWAYS);
        HBox content = new HBox(12, Icons.glyph("layers"), details);
        content.setMinWidth(0);
        Button button = new Button("", content);
        button.setAccessibleText(item.name());
        button.getStyleClass().add("home-row");
        button.setMaxWidth(Double.MAX_VALUE);
        button.setMinWidth(0);
        content.prefWidthProperty().bind(rows.widthProperty().subtract(32));
        button.setOnAction(event -> window.openFromHome(item.id(), null));
        button.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ENTER) {
                event.consume();
                button.fire();
            }
        });
        return button;
    }

    private static Region spacer() {
        Region space = new Region();
        HBox.setHgrow(space, Priority.ALWAYS);
        return space;
    }

    private static String relativeTime(Instant time) {
        Duration elapsed = Duration.between(time, Instant.now());
        if (elapsed.toMinutes() < 1) return "刚刚";
        if (elapsed.toHours() < 1) return elapsed.toMinutes() + " 分钟前";
        if (elapsed.toDays() < 1) return elapsed.toHours() + " 小时前";
        return elapsed.toDays() + " 天前";
    }

    private void chooseFiles() {
        FileTransfer.chooseFiles(window).forEach(file -> attach(file.toPath()));
    }

    void attach(Path file) {
        Path path = file.toAbsolutePath().normalize();
        if (!attachments.add(path)) return;
        Label name = new Label(path.getFileName().toString());
        name.setMaxWidth(230);
        name.setTooltip(new Tooltip(path.toString()));
        HBox chip = new HBox(4, name);
        chip.setAlignment(Pos.CENTER_LEFT);
        chip.getStyleClass().add("chip");
        chip.getChildren().add(Icons.button("x", "移除附件", () -> {
            attachments.remove(path);
            editor.chips.getChildren().remove(chip);
            refreshPdfNotice();
        }));
        editor.chips.getChildren().add(chip);
        refreshPdfNotice();
    }

    private void refreshPdfNotice() {
        editor.chips.getChildren().remove(pdfNotice);
        if (attachments.stream().anyMatch(p -> p.toString().toLowerCase(java.util.Locale.ROOT).endsWith(".pdf"))) {
            editor.chips.getChildren().add(pdfNotice);
        }
    }

    private void submit(String text) {
        if (window.isDisabled() || pending != null) return;
        if (text.isBlank()) {
            window.tasks.error(new SprigException("请先输入消息正文。"));
            return;
        }
        window.setDisable(true);
        var settings = window.settingsService.effective(null);
        List<Path> paths = List.copyOf(attachments);
        window.tasks.run(() -> workspaces.prepareFirstMessage(paths, window.files), result -> {
            pending = new Pending(result, text, settings);
            openPending();
        }, error -> {
            window.setDisable(false);
            window.tasks.error(error);
        });
    }

    private void openPending() {
        window.openFromHome(pending.result().workspace().id(), pending);
    }

    void openFailed(Throwable error, boolean missing) {
        if (missing) pending = null;
        retry.setVisible(pending != null);
        editor.setDisable(pending != null);
        rows.setDisable(pending != null);
        if (pending == null) refresh(false);
        window.loadFailed(error);
    }

    void submitFirst(Pending first) {
        if (!first.result().failures().isEmpty()) {
            handedOff();
            window.tasks.error(new SprigException("以下附件导入失败，请检查根话题草稿后手动发送。\n"
                    + String.join("\n", first.result().failures())));
            return;
        }
        window.setDisable(true);
        ((ChatView) window.bench.current()).send(first.text(), first.settings(), this::handedOff);
    }

    private void handedOff() {
        pending = null;
        editor.input.clear();
        attachments.clear();
        editor.chips.getChildren().clear();
        retry.setVisible(false);
        editor.setDisable(false);
        rows.setDisable(false);
        window.setDisable(false);
    }

    void dispose() { editor.dispose(); }
}
