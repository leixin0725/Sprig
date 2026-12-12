package com.sprig.ui;

import com.sprig.application.*;
import com.sprig.domain.*;
import javafx.animation.PauseTransition;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.util.Duration;
import javafx.util.StringConverter;

import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** 工作区切换和导航的协调入口。分支及请求规则由应用服务执行。 */
public final class MainWindow extends BorderPane {
    final TopicTreeService topics;
    final WorkspaceFileService files;
    final ReferenceService references;
    final ChatService chat;
    final ThemeManager themeManager;
    final UiTasks tasks;
    final MarkdownRenderService renderer = new MarkdownRenderService();
    final Workbench bench;
    final WorkspaceFilesPanel filesPanel;
    final FileCatalog catalog = new FileCatalog(this);
    final Sidebar sidebar;
    final Map<String, TopicNode> nodes = new LinkedHashMap<>();
    private final SettingsService settingsService;
    private final WorkspaceService workspaces;
    private final WorkbenchState state;
    private final String modeLabel;
    private final Region titleDragArea = new Region();
    private final Label lblModeBadge = new Label();
    private final TopicTreePanel tree = new TopicTreePanel(this::navigate);
    private final ComboBox<Workspace> selector = new ComboBox<>();
    private final PauseTransition autosave = new PauseTransition(Duration.millis(450));
    private Map<String, WorkbenchState.Draft> drafts = new HashMap<>();
    private final Map<ContentKey, Runnable> running = new HashMap<>();
    private Workspace current;
    private boolean loading;
    private boolean savingSettings;
    private final WindowSize windowSize;
    private final ScaledWorkbench scaledView;

    MainWindow(WorkspaceService workspaces, TopicTreeService topics, WorkspaceFileService files,
               ReferenceService references, ChatService chat, SettingsService settingsService,
               ThemeManager themes, String modeLabel, WorkbenchState state) {
        this.workspaces = workspaces;
        this.topics = topics;
        this.files = files;
        this.references = references;
        this.chat = chat;
        this.settingsService = settingsService;
        this.themeManager = themes;
        this.modeLabel = modeLabel;
        this.state = state;
        windowSize = new WindowSize(state.width(), state.height());
        tasks = new UiTasks(themes);
        bench = new Workbench(this::page, this::title, this::locate, this::changed);
        filesPanel = new WorkspaceFilesPanel(this);
        filesPanel.setCanDelete(path -> bench.pages().stream()
                .filter(p -> p instanceof DocumentView d && d.path().equals(path)).allMatch(Workbench.Page::canClose));
        sidebar = new Sidebar(tree, filesPanel, bench);
        scaledView = new ScaledWorkbench(this, themes);
        scaledView.setZoom(settingsService.getSettings().zoomPercent());
        initLayout();
        bindEvents();
        start();
    }

    private void initLayout() {
        selector.setConverter(new StringConverter<>() {
            public String toString(Workspace ws) { return ws == null ? "" : ws.name(); }
            public Workspace fromString(String s) { return null; }
        });
        selector.getStyleClass().add("workspace-selector");
        HBox.setHgrow(titleDragArea, Priority.ALWAYS);
        HBox header = new HBox(8, Icons.glyph("layers"), selector,
                Icons.button("plus", "新建工作区", this::newWorkspace),
                Icons.button("pencil", "编辑工作区（重命名）", this::renameWorkspace),
                Icons.button("trash-2", "删除工作区", this::deleteWorkspace), titleDragArea,
                Icons.button("search", "快速打开 (Ctrl+P)", () -> WorkspaceKeys.quickOpen(this)),
                Icons.button("settings", "模型及主题设置", this::openSettingsDialog));
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("top-bar");
        lblModeBadge.getStyleClass().add("mode-badge");
        lblModeBadge.setMaxWidth(Double.MAX_VALUE);
        updateModeBadge(settingsService.getSettings());
        setTop(header);
        setCenter(sidebar);
        setBottom(lblModeBadge);
    }

    private void bindEvents() {
        selector.setOnAction(e -> {
            if (!loading && selector.getValue() != null && !selector.getValue().equals(current)) {
                switchTo(selector.getValue());
            }
        });
        tree.setOnCreateChild(this::createChild);
        tree.setOnDeleteNode(this::delete);
        tree.setOnToggleArchive(this::archive);
        autosave.setOnFinished(e -> save());
        sidebar.addEventHandler(javafx.scene.input.MouseEvent.MOUSE_RELEASED, e -> changed());
        WorkspaceKeys.install(this);
    }

    private void start() {
        setDisable(true);
        tasks.run(() -> {
            workspaces.openOrCreateDefaultWorkspace();
            return workspaces.listWorkspaces();
        }, all -> {
            selector.getItems().setAll(all);
            switchTo(all.stream().filter(w -> w.id().equals(state.lastWorkspace())).findFirst().orElse(all.getFirst()));
        }, this::loadFailed);
    }

    private record SceneData(TopicNode root, List<TopicNode> nodes, Set<String> paths,
                             WorkbenchState.Snapshot snapshot, Map<String, WorkbenchState.Draft> drafts) {}

    private SceneData load(Workspace ws) {
        var root = workspaces.getOrEnsureRootNode(ws);
        var entries = files.listFiles(ws.id(), null, false);
        state.syncFiles(ws.id(), files.identities(ws.id(), entries), Map.of());
        var paths = entries.stream()
                .map(WorkspaceFileService.WorkspaceFileEntry::relativePath).collect(Collectors.toSet());
        return new SceneData(root, topics.listAllNodes(ws.id()), paths, state.load(ws.id()), state.drafts(ws.id()));
    }

    void moveFile(String from, String to) {
        if (from.equals(to) || loading) return;
        if (!running.isEmpty()) {
            tasks.error(new SprigException("请等待当前请求结束后再移动文件"));
            return;
        }
        if (!bench.canLeave()) return;
        Workspace ws = current;
        save();
        loading = true;
        setDisable(true);
        tasks.run(() -> {
            String id = ws.id();
            files.moveFile(id, from, to, () -> {
                var entries = files.listFiles(id, null, false);
                state.syncFiles(id, files.identities(id, entries), Map.of(from, to));
            });
            return load(ws);
        }, data -> display(ws, data), this::loadFailed);
    }

    private void switchTo(Workspace ws) {
        if (!bench.canLeave()) {
            selector.setValue(current);
            return;
        }
        save();
        loading = true;
        setDisable(true);
        tasks.run(() -> load(ws), data -> display(ws, data), this::loadFailed);
    }

    private void loadFailed(Throwable error) {
        selector.setValue(current);
        loading = false;
        setDisable(false);
        tasks.error(error);
    }

    private void display(Workspace ws, SceneData data) {
        bench.clear();
        current = ws;
        selector.setValue(ws);
        drafts = new HashMap<>(data.drafts());
        filesPanel.showWorkspace(ws.id());
        catalog.reset();
        setNodes(data.nodes());
        var saved = data.snapshot();
        sidebar.restore(saved == null || saved.shown(), saved == null ? 240 : saved.sidebarWidth());
        if (saved != null) {
            bench.layout.restore(saved.root(), saved.focus(), k -> ws.id().equals(k.workspace()) && k.id() != null
                    && (k.file() ? data.paths().contains(k.id()) : nodes.containsKey(k.id())));
        }
        if (saved == null || (saved.root() != null && bench.layout.root.tabs.isEmpty()
                && bench.layout.root.leaf() && saved.focus() != null)) {
            bench.layout.open(topic(data.root().id()), true);
        }
        bench.rebuild();
        loading = false;
        setDisable(false);
        changed();
    }

    private void setNodes(List<TopicNode> all) {
        nodes.clear();
        all.forEach(n -> nodes.put(n.id(), n));
        drafts.keySet().retainAll(nodes.keySet());
        tree.setNodes(all, null);
        bench.closeWhere(k -> !k.file() && !nodes.containsKey(k.id()));
        bench.closeWhere(k -> k.file() && k.id().startsWith("nodes/")
                && !nodes.containsKey(k.id().split("/", 3)[1]));
        bench.refreshTitles();
        nodes.keySet().stream().filter(chat::isNodeBusy).forEach(id -> track(topic(id)));
        bench.pages().forEach(p -> {
            if (p instanceof ChatView view) view.updateTopic();
        });
        locate(bench.layout.active.selected);
    }

    private void locate(ContentKey k) {
        for (var page : bench.pages()) {
            if (page instanceof ChatView chat) chat.hideInactiveSummary();
        }
        tree.select(k != null && !k.file() ? k.id() : null);
        filesPanel.select(k != null && k.file() ? k.id() : null);
    }

    String workspace() { return current.id(); }
    ContentKey topic(String id) { return new ContentKey(workspace(), false, id); }
    ContentKey file(String path) { return new ContentKey(workspace(), true, path); }
    String title(ContentKey key) {
        if (key.file()) return key.id().substring(key.id().lastIndexOf('/') + 1);
        TopicNode topic = nodes.get(key.id());
        return topic == null ? key.id() : topic.title();
    }

    private Workbench.Page page(ContentKey key) {
        if (key.file()) return new DocumentView(files, workspace(), key.id(), themeManager, renderer,
                () -> bench.pin(key), catalog::refresh);
        return new ChatView(this, key, drafts.computeIfAbsent(key.id(), ignored -> new WorkbenchState.Draft()));
    }

    // 标签可能在请求结束之前就已关闭，文件树仍需收到本次工作区的完成通知。
    void track(ContentKey key) {
        if (running.containsKey(key)) return;
        Runnable check = () -> {
            if (!chat.isNodeBusy(key.id())) javafx.application.Platform.runLater(() -> finished(key));
        };
        running.put(key, chat.subscribe(key.id(), check));
        bench.running(key, true);
        check.run();
    }

    private void finished(ContentKey key) {
        if (chat.isNodeBusy(key.id())) return;
        Runnable detach = running.remove(key);
        if (detach == null) return;
        detach.run();
        bench.running(key, false);
        if (current != null && workspace().equals(key.workspace())) {
            refreshFiles();
        }
    }

    void refreshFiles() {
        catalog.refresh();
        for (var page : bench.pages()) if (page instanceof DocumentView doc) doc.refresh();
    }

    void rememberFiles(String ws, List<WorkspaceFileService.WorkspaceFileEntry> entries) {
        state.rememberFiles(ws, files.identities(ws, entries));
    }

    void openFile(String path, boolean permanent) { bench.open(file(path), permanent, false); }

    void editFile(String path) {
        openFile(path, true);
        if (bench.current() instanceof DocumentView doc) doc.edit();
    }

    private void navigate(String action, TopicNode node) {
        switch (action) {
            case "rename" -> prompt("重命名话题", node.title()).ifPresent(name ->
                    modify(node, () -> topics.renameNode(node.workspaceId(), node.id(), name)));
            case "reference" -> {
                if (bench.current() instanceof ChatView chatView) chatView.reference(node);
            }
            default -> bench.open(topic(node.id()), !action.equals("preview"), action.equals("side"));
        }
    }

    private void deleteWorkspace() {
        Workspace target = current;
        if (nodes.keySet().stream().anyMatch(chat::isNodeBusy)) {
            tasks.error(new SprigException("请先停止当前工作区的对话请求，或等待请求完成。"));
            return;
        }
        String next = selector.getItems().size() == 1 ? "删除后将新建默认工作区。" : "";
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                "将永久删除全部话题、对话、草稿、认知文件和工作区目录，无法撤销。" + next);
        alert.setHeaderText("删除工作区「" + target.name() + "」？");
        Button confirm = (Button) alert.getDialogPane().lookupButton(ButtonType.OK);
        confirm.setText("永久删除");
        confirm.setDefaultButton(false);
        ((Button) alert.getDialogPane().lookupButton(ButtonType.CANCEL)).setDefaultButton(true);
        themeManager.styleDialog(alert);
        if (alert.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK || !bench.canLeave()) return;
        loading = true;
        setDisable(true);
        tasks.run(() -> {
            // 先验证接替的工作区可打开，避免删除后仍展示已失效的页面。
            Workspace replacement = workspaces.replacementFor(target.id());
            SceneData data = load(replacement);
            var remaining = workspaces.listWorkspaces().stream().filter(ws -> !ws.id().equals(target.id())).toList();
            boolean cleaned = workspaces.deleteWorkspace(target.id());
            return () -> {
                selector.getItems().setAll(remaining);
                display(replacement, data);
                if (!cleaned) tasks.error(new SprigException("工作区记录已删除，请关闭占用文件的程序并手动清理目录 "
                        + target.rootRelativePath()));
            };
        }, Runnable::run, this::loadFailed);
    }

    private void renameWorkspace() {
        Workspace target = current;
        prompt("重命名工作区", target.name()).ifPresent(name -> {
            loading = true;
            setDisable(true);
            tasks.run(() -> workspaces.renameWorkspace(target.id(), name), renamed -> {
                current = renamed;
                selector.getItems().remove(target);
                selector.getItems().addFirst(renamed);
                selector.setValue(renamed);
                loading = false;
                setDisable(false);
                changed();
            }, this::loadFailed);
        });
    }

    private void newWorkspace() {
        prompt("新建工作区", "").ifPresent(name -> tasks.run(() -> workspaces.createWorkspace(name), ws -> {
            selector.getItems().add(0, ws);
            switchTo(ws);
        }));
    }

    Optional<String> prompt(String title, String value) {
        TextInputDialog dialog = new TextInputDialog(value);
        dialog.setTitle(title);
        dialog.setHeaderText(title);
        themeManager.styleDialog(dialog);
        return dialog.showAndWait().filter(v -> !v.isBlank());
    }

    void createChild(TopicNode parent) {
        branchDialog("创建子话题", "子话题", (title, side) -> branch(parent.workspaceId(), null, side,
                () -> new Created(topics.createChildNode(parent.workspaceId(), parent.id(), title), null)));
    }

    void branchDialog(String header, String value, java.util.function.BiConsumer<String, Boolean> done) {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(header);
        TextField name = new TextField(value);
        CheckBox side = new CheckBox("在右侧分屏打开");
        dialog.getDialogPane().setContent(new VBox(8, name, side));
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        themeManager.styleDialog(dialog);
        if (dialog.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK) done.accept(name.getText(), side.isSelected());
    }

    record Created(TopicNode node, String prompt) {}

    void branch(String ws, ContentKey source, boolean side, Supplier<Created> operation) {
        if (source != null) bench.pin(source);
        var target = source == null ? bench.layout.active : bench.layout.owner(source);
        tasks.run(operation, result -> refreshNodes(ws, () -> {
            if (bench.layout.groups().contains(target)) bench.layout.active = target;
            bench.open(topic(result.node().id()), true, side);
            if (result.prompt() != null && bench.current() instanceof ChatView view) view.send(result.prompt());
        }));
    }

    void refreshNodes(String ws, Runnable after) {
        tasks.run(() -> topics.listAllNodes(ws), all -> {
            if (!workspace().equals(ws)) return;
            setNodes(all);
            refreshFiles();
            after.run();
        });
    }

    private void modify(TopicNode node, Runnable action) {
        tasks.run(() -> { action.run(); return topics.listAllNodes(node.workspaceId()); }, all -> {
            if (!workspace().equals(node.workspaceId())) return;
            setNodes(all);
            refreshFiles();
        });
    }

    private void archive(TopicNode node) {
        modify(node, () -> {
            if (node.archived()) topics.unarchiveNode(node.workspaceId(), node.id());
            else topics.archiveSubtree(node.workspaceId(), node.id());
        });
    }

    private void delete(TopicNode node) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, "将永久删除该话题及其子树、认知文件和对话历史。");
        alert.setHeaderText("删除「" + node.title() + "」及所有子话题？");
        themeManager.styleDialog(alert);
        if (alert.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;
        Set<String> removed = new HashSet<>();
        removed.add(node.id());
        ArrayDeque<String> pending = new ArrayDeque<>(removed);
        while (!pending.isEmpty()) {
            String parent = pending.removeFirst();
            for (TopicNode child : nodes.values()) {
                if (parent.equals(child.parentId()) && removed.add(child.id())) pending.add(child.id());
            }
        }
        var affected = bench.pages().stream().filter(p -> p instanceof DocumentView d &&
                removed.stream().anyMatch(id -> d.path().startsWith("nodes/" + id + "/"))).toList();
        if (!affected.stream().allMatch(Workbench.Page::canClose)) return;
        modify(node, () -> topics.deleteSubtree(node.workspaceId(), node.id()));
    }

    void changed() {
        if (!loading && current != null) autosave.playFromStart();
    }

    private void save() {
        if (loading || current == null) return;
        autosave.stop();
        String ws = workspace();
        var layout = bench.layout;
        var snapshot = new WorkbenchState.Snapshot(layout.root, layout.active.selected, sidebar.shown(), sidebar.savedWidth());
        Runnable persist = state.capture(ws, snapshot, drafts);
        if (getScene() == null || getScene().getWindow() == null) {
            tasks.run(() -> { persist.run(); return true; }, ignored -> {});
            return;
        }
        double width = windowSize.width();
        double height = windowSize.height();
        tasks.run(() -> { persist.run(); state.window(width, height, ws); return true; }, ignored -> {});
    }

    void stop() {
        save();
        loading = true;
        running.values().forEach(Runnable::run);
        running.clear();
        bench.clear();
        tasks.close();
    }

    Region scaledView() { return scaledView; }

    void installWindowBar(javafx.stage.Stage stage, javafx.scene.Scene scene) {
        new WindowBar(stage, scene, (HBox) getTop(), titleDragArea, themeManager, windowSize);
    }

    private void openSettingsDialog() {
        if (savingSettings) return;
        SettingsDialog dialog = new SettingsDialog(settingsService.getSettings(), themeManager, scaledView::setZoom);
        dialog.showAndWait().ifPresent(updated -> {
            savingSettings = true;
            tasks.run(() -> {
                settingsService.updateSettings(updated);
                return settingsService.getSettings();
            }, saved -> {
                savingSettings = false;
                themeManager.setTheme(saved.theme());
                updateModeBadge(saved);
            }, error -> {
                savingSettings = false;
                AppSettings previous = settingsService.getSettings();
                themeManager.setTheme(previous.theme());
                scaledView.setZoom(previous.zoomPercent());
                tasks.error(error);
            });
        });
    }

    private void updateModeBadge(AppSettings settings) {
        if (settings == null || modeLabel.contains("预览")) {
            lblModeBadge.setText(modeLabel);
            return;
        }
        lblModeBadge.setText(modeLabel + " · " + settings.provider().displayName()
                + " (" + settings.effectiveModelId() + ")");
    }

}
