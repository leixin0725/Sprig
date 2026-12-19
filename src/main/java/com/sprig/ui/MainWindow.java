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
    final SettingsService settingsService;
    final DocumentService documents;
    final ExternalOpenService externalOpen;
    final SourceReferenceService sourceReferences;
    final ExternalOpenSupport externalOpenSupport;
    final WorkspaceDialogs dialogs;
    private final HomeView home;
    private final HBox navigation = new HBox(4);
    private final WorkspaceService workspaces;
    private final WorkbenchState state;
    final WindowSettings settings;
    private final Region titleDragArea = new Region();
    private Button settingsButton;
    private final TopicTreePanel tree = new TopicTreePanel(this::navigate);
    private final ComboBox<Workspace> selector = new ComboBox<>();
    private final PauseTransition autosave = new PauseTransition(Duration.millis(450));
    private Map<String, WorkbenchState.Draft> drafts = new HashMap<>();
    private final Map<ContentKey, Runnable> running = new HashMap<>();
    private Workspace current;
    private boolean loading;
    private final WindowSize windowSize;
    private final ScaledWorkbench scaledView;

    MainWindow(WorkspaceService workspaces, TopicTreeService topics, WorkspaceFileService files,
               ReferenceService references, ChatService chat, SettingsService settingsService,
               ThemeManager themes, String modeLabel, WorkbenchState state) {
        this(workspaces, topics, files, references, chat, settingsService, themes, modeLabel, state,
                null, null, null);
    }

    MainWindow(WorkspaceService workspaces, TopicTreeService topics, WorkspaceFileService files,
               ReferenceService references, ChatService chat, SettingsService settingsService,
               ThemeManager themes, String modeLabel, WorkbenchState state,
               DocumentService documents, ExternalOpenService externalOpen,
               SourceReferenceService sourceReferences) {
        this.workspaces = workspaces;
        this.topics = topics;
        this.files = files;
        this.references = references;
        this.chat = chat;
        this.settingsService = settingsService;
        this.documents = documents;
        this.externalOpen = externalOpen;
        this.sourceReferences = sourceReferences;
        this.externalOpenSupport = new ExternalOpenSupport(this, ExternalBridge.of(externalOpen));
        this.themeManager = themes;
        this.state = state;
        windowSize = new WindowSize(state.width(), state.height());
        tasks = new UiTasks(themes);
        bench = new Workbench(this::page, this::title, this::locate, this::changed);
        dialogs = new WorkspaceDialogs(this);
        filesPanel = new WorkspaceFilesPanel(this);
        filesPanel.setCanDelete(path -> bench.pages().stream()
                .filter(p -> p instanceof DocumentView d && d.path().equals(path)).allMatch(Workbench.Page::canClose));
        sidebar = new Sidebar(tree, filesPanel, bench);
        scaledView = new ScaledWorkbench(this, themes);
        scaledView.setZoom(settingsService.appearance().zoomPercent());
        settings = new WindowSettings(this, scaledView, modeLabel);
        home = new HomeView(this, workspaces);
        initLayout();
        bindEvents();
        showHome();
    }

    private void initLayout() {
        selector.setConverter(new StringConverter<>() {
            public String toString(Workspace ws) { return ws == null ? "" : ws.name(); }
            public Workspace fromString(String s) { return null; }
        });
        selector.getStyleClass().add("workspace-selector");
        HBox.setHgrow(titleDragArea, Priority.ALWAYS);
        navigation.setAlignment(Pos.CENTER_LEFT);
        navigation.getStyleClass().add("top-nav");
        StackPane homeSlot = new StackPane(Icons.button("house", "主页", this::goHome));
        homeSlot.getStyleClass().add("home-slot");
        HBox actions = new HBox(8, selector,
                Icons.button("plus", "新建工作区", this::newWorkspace),
                Icons.button("pencil", "编辑工作区（重命名）", this::renameWorkspace),
                Icons.button("trash-2", "删除工作区", this::deleteWorkspace),
                Icons.button("search", "快速打开 (Ctrl+P)", () -> WorkspaceKeys.quickOpen(this)));
        actions.setAlignment(Pos.CENTER_LEFT);
        actions.getStyleClass().add("workspace-actions");
        navigation.getChildren().addAll(homeSlot, actions);
        settingsButton = Icons.button("settings", "模型及主题设置", () -> {
            BubbleTooltip.hideAll();
            settings.open();
        });
        HBox header = new HBox(0, navigation, titleDragArea);
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("top-bar");
        setTop(header);
        setBottom(settings.badge);
    }

    private void bindEvents() {
        selector.setOnAction(e -> {
            if (!loading && selector.getValue() != null && !selector.getValue().equals(current)) {
                switchTo(selector.getValue());
            }
        });
        tree.setOnCreateChild(dialogs::createChild);
        tree.setOnDeleteNode(this::delete);
        tree.setOnToggleArchive(this::archive);
        autosave.setOnFinished(e -> save());
        sidebar.addEventHandler(javafx.scene.input.MouseEvent.MOUSE_RELEASED, e -> changed());
        WorkspaceKeys.install(this);
    }

    private void goHome() {
        if (loading || current == null || !bench.canLeave()) return;
        save();
        showHome();
    }

    private void showHome() {
        loading = true;
        bench.clear();
        nodes.clear();
        current = null;
        filesPanel.showWorkspace(null);
        selector.setValue(null);
        showPage(true);
        home.refresh(false);
        loading = false;
        setDisable(false);
    }

    private void showPage(boolean atHome) {
        navigation.setVisible(!atHome);
        navigation.setManaged(!atHome);
        setCenter(atHome ? home : sidebar);
        settings.refreshBadge();
    }

    void openFromHome(String id, HomeView.Pending pending) {
        if (loading || current != null) return;
        beginLoading();
        tasks.run(() -> {
            List<Workspace> all = workspaces.listWorkspaces();
            Workspace target = all.stream().filter(ws -> ws.id().equals(id)).findFirst().orElse(null);
            if (target == null) return () -> home.openFailed(new SprigException("工作区已删除"), true);
            SceneData data = load(target);
            if (pending != null) data.drafts().put(data.root().id(), pending.draft());
            return () -> {
                selector.getItems().setAll(all);
                try {
                    display(target, data);
                } catch (RuntimeException failure) {
                    showHome();
                    home.openFailed(failure, false);
                    return;
                }
                if (pending != null) home.submitFirst(pending);
            };
        }, Runnable::run, error -> home.openFailed(error, false));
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
        if (running.keySet().stream().anyMatch(key -> key.workspace().equals(workspace()))) {
            tasks.error(new SprigException("请等待当前请求结束后再移动文件"));
            return;
        }
        if (!bench.canLeave()) return;
        Workspace ws = current;
        save();
        beginLoading();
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
        beginLoading();
        tasks.run(() -> load(ws), data -> display(ws, data), this::loadFailed);
    }

    private void beginLoading() {
        loading = true;
        setDisable(true);
    }

    void loadFailed(Throwable error) {
        selector.setValue(current);
        loading = false;
        setDisable(false);
        tasks.error(error);
    }

    private void display(Workspace ws, SceneData data) {
        bench.clear();
        current = ws;
        showPage(false);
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

    String workspace() { return current == null ? null : current.id(); }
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
        for (var page : bench.pages()) {
            if (page instanceof DocumentView doc) doc.refresh();
            else if (page instanceof ChatView chatView) chatView.refreshSourceState();
        }
    }

    void rememberFiles(String ws, List<WorkspaceFileService.WorkspaceFileEntry> entries) {
        state.rememberFiles(ws, files.identities(ws, entries));
    }

    void openFile(String path, boolean permanent) { bench.open(file(path), permanent, false); }

    void openPath(String path, boolean permanent) {
        if (loading || current == null || path == null || path.isBlank()) return;
        externalOpenSupport.openPath(path, permanent);
    }

    void openExternal(String path) {
        if (loading || current == null || path == null || path.isBlank()) return;
        externalOpenSupport.open(path);
    }

    String absoluteFilePath(String path) { return externalOpenSupport.absoluteFilePath(path); }

    static void copyText(String text) { ExternalOpenSupport.copyText(text); }

    void editFile(String path) { externalOpenSupport.editFile(path); }

    private void navigate(String action, TopicNode node) {
        switch (action) {
            case "rename" -> dialogs.prompt("重命名话题", node.title()).ifPresent(name ->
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
        String next = selector.getItems().size() == 1 ? "删除后将返回空主页。" : "";
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                "将永久删除全部话题、对话、草稿、认知文件和工作区目录，无法撤销。" + next);
        alert.setHeaderText("删除工作区「" + target.name() + "」？");
        Button confirm = (Button) alert.getDialogPane().lookupButton(ButtonType.OK);
        confirm.setText("永久删除");
        confirm.setDefaultButton(false);
        ((Button) alert.getDialogPane().lookupButton(ButtonType.CANCEL)).setDefaultButton(true);
        themeManager.styleDialog(alert);
        if (alert.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK || !bench.canLeave()) return;
        beginLoading();
        tasks.run(() -> {
            // 先验证接替的工作区可打开，避免删除后仍展示已失效的页面。
            Workspace replacement = workspaces.replacementFor(target.id());
            SceneData data = replacement == null ? null : load(replacement);
            var remaining = workspaces.listWorkspaces().stream().filter(ws -> !ws.id().equals(target.id())).toList();
            boolean cleaned = workspaces.deleteWorkspace(target.id());
            return () -> {
                selector.getItems().setAll(remaining);
                if (replacement == null) showHome();
                else display(replacement, data);
                tasks.run(() -> { settingsService.refresh(); return true; }, ignored -> {});
                if (!cleaned) tasks.error(new SprigException("工作区记录已删除，请关闭占用文件的程序并手动清理目录 "
                        + target.rootRelativePath()));
            };
        }, Runnable::run, this::loadFailed);
    }

    private void renameWorkspace() {
        Workspace target = current;
        dialogs.prompt("重命名工作区", target.name()).ifPresent(name -> {
            beginLoading();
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
        dialogs.prompt("新建工作区", "").ifPresent(name -> tasks.run(() -> workspaces.createWorkspace(name), ws -> {
            selector.getItems().add(0, ws);
            switchTo(ws);
        }));
    }

    record Created(TopicNode node, String prompt) {}

    void refreshNodes(String ws, Runnable after) {
        tasks.run(() -> topics.listAllNodes(ws), all -> {
            if (!ws.equals(workspace())) return;
            setNodes(all);
            refreshFiles();
            after.run();
        });
    }

    private void modify(TopicNode node, Runnable action) {
        tasks.run(() -> { action.run(); return topics.listAllNodes(node.workspaceId()); }, all -> {
            if (!node.workspaceId().equals(workspace())) return;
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
        if (loading) return;
        autosave.stop();
        String ws = workspace();
        var layout = bench.layout;
        Runnable persist = ws == null ? () -> {} : state.capture(ws,
                new WorkbenchState.Snapshot(layout.root, layout.active.selected, sidebar.shown(), sidebar.savedWidth()), drafts);
        double width = windowSize.width();
        double height = windowSize.height();
        tasks.run(() -> { persist.run(); state.window(width, height, ws); return true; }, ignored -> {});
    }

    boolean canClose() { return !isDisabled() && bench.canLeave(); }

    void stop() {
        settings.dispose();
        home.dispose();
        save();
        loading = true;
        running.values().forEach(Runnable::run);
        running.clear();
        bench.clear();
        tasks.close();
    }

    Region scaledView() { return scaledView; }

    void installWindowBar(javafx.stage.Stage stage, javafx.scene.Scene scene) {
        new WindowBar(stage, scene, (HBox) getTop(), titleDragArea, settingsButton, themeManager, windowSize);
    }

}
