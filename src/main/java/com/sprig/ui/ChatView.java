package com.sprig.ui;

import com.sprig.application.ChatStreamListener;
import com.sprig.application.SourceReferenceService;
import com.sprig.application.VisualAccessRequest;
import com.sprig.domain.*;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.*;
import javafx.util.Duration;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/** 标签只订阅所属节点；请求和未发送内容的生命周期均独立于标签。 */
final class ChatView extends BorderPane implements Workbench.Page {
    private final MainWindow w;
    private final ContentKey key;
    private final WorkbenchState.Draft draft;
    private final ReadingView reader;
    private final ChatTimeline timeline;
    private final Composer composer;
    private final Label status = new Label();
    private final Button inspect;
    private final Runnable unsubscribe;
    private final Runnable unsubscribeUsage;
    private final UsageBar usageBar;
    private final Runnable modelChanged = () -> Platform.runLater(this::refreshCapacity);
    private long usageRevision;
    private final PauseTransition frame = new PauseTransition(Duration.millis(55));
    private final AtomicBoolean queued = new AtomicBoolean();
    private List<ChatMessage> messages = List.of();
    private List<ChatEvent> events = List.of();
    private final NodeFilesPopover summary;
    private boolean disposed, refreshing, dirty, forceBottom;
    private final Set<String> deciding = new HashSet<>();
    private final Set<CompletableFuture<Boolean>> visualDecisions = ConcurrentHashMap.newKeySet();
    private final Map<CompletableFuture<Boolean>, Alert> visualAlerts = new ConcurrentHashMap<>();

    ChatView(MainWindow w, ContentKey key, WorkbenchState.Draft draft) {
        this.w = w;
        this.key = key;
        this.draft = draft;
        setMinSize(0, 0);
        reader = new ReadingView(w.renderer, w.files, key.workspace(), null, w.themeManager, this::action);
        usageBar = new UsageBar(w.themeManager);
        timeline = new ChatTimeline(reader::markdown);
        composer = new Composer(w, key, draft, this::send);
        summary = new NodeFilesPopover(w, key);
        visibleProperty().addListener((o, old, visible) -> { if (!visible) summary.hide(); });
        inspect = Icons.button("info", "请求与用量检查", this::openInspectionDialog);
        setCenter(reader);
        setBottom(new VBox(composer, usageBar));
        unsubscribeUsage = w.chat.subscribeUsage(key.workspace(), () -> Platform.runLater(this::refreshUsage));
        w.settingsService.addListener(modelChanged);
        refreshCapacity();
        refreshUsage();
        frame.setOnFinished(e -> refresh());
        unsubscribe = w.chat.subscribe(key.id(), this::schedule);
        updateTopic();
    }

    @Override public Node view() { return this; }
    @Override public void find(String text) { reader.find(text); }
    @Override public void focus() { composer.focus(); }

    @Override public void dispose() {
        summary.hide();
        disposed = true;
        for (var decision : visualDecisions) decision.complete(false);
        visualDecisions.clear();
        for (var alert : visualAlerts.values()) {
            if (Platform.isFxApplicationThread()) alert.close();
            else Platform.runLater(alert::close);
        }
        visualAlerts.clear();
        frame.stop();
        unsubscribe.run();
        unsubscribeUsage.run();
        w.settingsService.removeListener(modelChanged);
        reader.dispose();
        composer.dispose();
    }

    private void refreshCapacity() {
        if (!disposed) usageBar.capacity(w.settingsService.effective(key.workspace()).contextWindowTokens());
    }

    private void refreshUsage() {
        if (disposed) return;
        long revision = ++usageRevision;
        w.tasks.run(() -> w.chat.usage(key.workspace(), key.id()), data -> {
            if (!disposed && revision == usageRevision && data != null) usageBar.update(data);
        });
    }

    void hideInactiveSummary() {
        var owner = w.bench.layout.owner(key);
        if (owner == null || !key.equals(owner.selected)) summary.hide();
    }

    void refreshSummary() { summary.refresh(); }

    void updateTopic() {
        TopicNode topic = w.nodes.get(key.id());
        if (topic == null || disposed) return;
        HBox path = new HBox(3);
        path.setAlignment(Pos.CENTER_LEFT);
        for (TopicNode node = topic; node != null; node = w.nodes.get(node.parentId())) {
            String id = node.id();
            Hyperlink link = new Hyperlink(node.title());
            link.setMinWidth(30);
            link.setOnAction(e -> w.bench.open(w.topic(id), true, false));
            if (!path.getChildren().isEmpty()) path.getChildren().addFirst(Icons.glyph("chevron-right"));
            path.getChildren().addFirst(link);
        }
        HBox.setHgrow(path, Priority.ALWAYS);
        path.setMaxWidth(Double.MAX_VALUE);
        path.setMinWidth(0);
        Button branch = Icons.button("git-branch-plus", "创建子话题", () -> w.dialogs.createChild(topic));
        branch.setDisable(topic.archived());
        HBox header = new HBox(3, path, status, branch, inspect, summary.button);
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("chat-header");
        setTop(header);
        composer.state(topic.archived(), w.chat.isNodeBusy(key.id()));
        refresh();
    }

    private void schedule() {
        if (queued.compareAndSet(false, true)) Platform.runLater(() -> {
            queued.set(false);
            if (!disposed && frame.getStatus() != javafx.animation.Animation.Status.RUNNING) frame.playFromStart();
        });
    }

    private record Content(List<ChatMessage> messages, List<ChatEvent> events, String html, boolean busy) {}

    private void refresh() {
        if (disposed) return;
        if (refreshing) { dirty = true; return; }
        refreshing = true;
        boolean archived = w.nodes.get(key.id()).archived();
        w.tasks.run(() -> {
            var history = w.chat.loadMessages(key.id());
            var calls = w.chat.events(key.id());
            boolean busy = w.chat.isNodeBusy(key.id());
            var sources = w.sourceReferences == null ? List.<SourceReferenceService.SourceView>of()
                    : w.sourceReferences.messageSources(key.workspace(), key.id());
            String html = timeline.html(history, calls, w.chat.liveText(key.id()), archived, sources);
            return new Content(history, calls, html, busy);
        }, this::display, error -> {
            refreshing = false;
            if (!disposed) w.tasks.error(error);
        });
    }

    /** 文件新增/更改/移动后重读消息来源快照与当前文件状态，再重绘时间线。 */
    void refreshSourceState() {
        refresh();
        composer.refreshSourceState();
    }

    private void display(Content content) {
        if (disposed) return;
        refreshing = false;
        messages = content.messages();
        events = content.events();
        reader.showHtml(content.html(), forceBottom);
        forceBottom = false;
        inspect.setDisable(w.chat.getLastInspection(key.id()) == null);
        String error = w.chat.persistenceError(key.id());
        status.setText(error != null ? "保存失败" : content.busy() ? "生成中…" : "");
        status.setTooltip(error == null ? null : new Tooltip(error));
        composer.state(w.nodes.get(key.id()).archived(), content.busy());
        if (dirty) { dirty = false; schedule(); }
    }

    void send(String text) {
        send(text, w.settingsService.effective(key.workspace()), () -> {});
    }

    void send(String text, AppSettings settings, Runnable finished) {
        if (disposed || text.isBlank() || w.chat.isNodeBusy(key.id())) {
            finished.run();
            return;
        }
        composer.prepare(text);
        var refs = List.copyOf(draft.refs);
        composer.pending(true);
        w.bench.pin(key);
        w.tasks.run(() -> w.chat.sendMessage(key.workspace(), key.id(), text, refs, requestListener(), settings), id -> {
            finished.run();
            if (!disposed) w.track(key);
            draft.refs.removeAll(refs);
            if (!disposed) summary.refresh();
            if (draft.text.equals(text)) draft.text = "";
            if (key.workspace().equals(w.workspace())) w.changed();
            if (disposed) {
                for (var page : w.bench.pages()) {
                    if (page instanceof ChatView view && view.key.equals(key) && view.draft == draft) {
                        view.composer.sent();
                    }
                }
                return;
            }
            composer.pending(false);
            composer.sent();
            forceBottom = true;
            refresh();
        }, error -> {
            finished.run();
            if (!disposed) composer.pending(false);
            w.tasks.error(error);
        });
    }

    void reference(TopicNode node) {
        if (!node.id().equals(key.id())) composer.add(ReferenceTargetType.NODE, node.id(), node.title(), false);
    }

    Composer composer() {
        return composer;
    }

    private void action(String action, String id) {
        if (disposed) return;
        if (action.equals("open-source")) {
            String path = sourceIdParts(id)[0];
            if (!path.isBlank()) w.openExternal(path);
            return;
        }
        if (action.equals("copy-location")) {
            String[] parts = sourceIdParts(id);
            String text = parts[1].isBlank() ? parts[0] : parts[1];
            if (!text.isBlank()) MainWindow.copyText(text);
            return;
        }
        ChatMessage msg = messages.stream().filter(m -> m.id().equals(id)).findFirst().orElse(null);
        if (action.equals("copy") && msg != null) {
            ClipboardContent clipboard = new ClipboardContent();
            clipboard.putString(msg.content());
            Clipboard.getSystemClipboard().setContent(clipboard);
            return;
        }
        if (w.nodes.get(key.id()).archived()) return;
        if (msg == null) { decide(action, id); return; }
        if (action.equals("retry") && msg.status().isRetryable() && msg.requestId() != null) {
            if (!w.chat.isNodeBusy(key.id())) {
                w.bench.pin(key);
                AppSettings settings = w.settingsService.effective(key.workspace());
                w.tasks.run(() -> w.chat.retryRequest(key.workspace(), key.id(), msg.requestId(),
                        requestListener(), settings), ignored -> {
                    if (!disposed) { w.track(key); refresh(); }
                });
            }
            return;
        }
        if (msg.status() != RequestStatus.COMPLETED) return;
        switch (action) {
            case "quote" -> composer.add(ReferenceTargetType.MESSAGE, id,
                    msg.content().lines().findFirst().orElse("消息引用"), false);
            case "branch" -> w.dialogs.branchDialog("从此消息建枝", "消息分支", (title, side) ->
                    w.dialogs.branch(key.workspace(), key, side, () -> new MainWindow.Created(
                            w.topics.branchFromMessage(key.workspace(), key.id(), id, title), null)));
            case "edit" -> {
                if (msg.role() == MessageRole.USER) reader.edit(id, msg.content(), text -> edit(id, text));
            }
            case "regenerate" -> regenerate(id);
        }
    }

    private static String[] sourceIdParts(String id) {
        if (id == null) return new String[]{"", ""};
        int split = id.indexOf('\n');
        return split < 0 ? new String[]{id, ""} : new String[]{id.substring(0, split), id.substring(split + 1)};
    }

    /** 状态仍由 chat subscription 驱动；该监听器只承接视觉识别前的人工许可。 */
    ChatStreamListener requestListener() {
        return new ChatStreamListener() {
            @Override public void onDelta(String workspaceId, String nodeId, String requestId, String delta) { }

            @Override public void onTerminal(String workspaceId, String nodeId, String requestId,
                                             RequestStatus status, String finalText, String errorMessage) { }

            @Override public void onPersistenceFailure(String workspaceId, String nodeId, String requestId,
                                                       Throwable error) { }

            @Override public boolean onVisualPermission(VisualAccessRequest request) {
                return askVisualPermission(request);
            }
        };
    }

    /** 模型线程等待许可；超时、中断、视图销毁或主窗口关闭都按不发送处理，不取消整个请求。 */
    private boolean askVisualPermission(VisualAccessRequest request) {
        if (request == null || disposed) return false;
        CompletableFuture<Boolean> decision = new CompletableFuture<>();
        visualDecisions.add(decision);
        Platform.runLater(() -> showVisualPermission(request, decision));
        try {
            return Boolean.TRUE.equals(decision.get(VisualPermissionPrompt.TIMEOUT_SECONDS, TimeUnit.SECONDS));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        } catch (TimeoutException | ExecutionException ex) {
            return false;
        } finally {
            visualDecisions.remove(decision);
            Alert alert = visualAlerts.remove(decision);
            if (alert != null) {
                if (Platform.isFxApplicationThread()) alert.close();
                else Platform.runLater(alert::close);
            }
            if (!decision.isDone()) decision.complete(false);
        }
    }

    private void showVisualPermission(VisualAccessRequest request, CompletableFuture<Boolean> decision) {
        if (disposed || decision.isDone()) {
            decision.complete(false);
            return;
        }
        var window = w.getScene() == null ? null : w.getScene().getWindow();
        if (window == null || !window.isShowing()) {
            decision.complete(false);
            return;
        }
        Alert alert;
        try {
            alert = VisualPermissionPrompt.build(request, w.themeManager);
            alert.initOwner(window);
        } catch (RuntimeException ex) {
            decision.complete(false);
            return;
        }
        visualAlerts.put(decision, alert);
        if (disposed || decision.isDone()) {
            visualAlerts.remove(decision);
            decision.complete(false);
            return;
        }
        try {
            var result = alert.showAndWait();
            decision.complete(result.isPresent() && result.get() == ButtonType.OK);
        } catch (RuntimeException ex) {
            decision.complete(false);
        }
    }

    private void edit(String id, String text) {
        if (text.isBlank() || disposed) return;
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("编辑并创建分支");
        TextField title = new TextField("改写分支");
        TextField intent = new TextField();
        intent.setPromptText("分叉意图（可选）");
        CheckBox side = new CheckBox("在右侧分屏打开");
        dialog.getDialogPane().setContent(new VBox(8, title, intent, side));
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        w.themeManager.styleDialog(dialog);
        if (dialog.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;
        String name = title.getText(), reason = intent.getText();
        w.dialogs.branch(key.workspace(), key, side.isSelected(), () -> new MainWindow.Created(
                w.topics.forkFromUserMessage(key.workspace(), key.id(), id, name, reason), text));
    }

    private void regenerate(String id) {
        w.dialogs.branch(key.workspace(), key, false, () -> {
            var result = w.topics.regenerate(key.workspace(), key.id(), id, "重新生成");
            return new MainWindow.Created(result.node(), result.prompt());
        });
    }

    private void decide(String action, String id) {
        var target = events.stream().filter(e -> e.suggestion() != null && id.equals(e.suggestion().id())
                && "PENDING".equals(e.decision())).findFirst().orElse(null);
        if (target == null || !deciding.add(id)) return;
        var pending = events.stream().filter(e -> e.messageId().equals(target.messageId()) && e.suggestion() != null
                && "PENDING".equals(e.decision())).map(ChatEvent::suggestion).toList();
        var group = w.bench.layout.owner(key);
        boolean batch = action.equals("batch");
        if (!Set.of("accept", "accept-side", "reject", "batch").contains(action)) return;
        if (!action.equals("reject")) w.bench.pin(key);
        w.tasks.run(() -> {
            if (action.equals("reject")) w.chat.rejectSuggestion(id);
            else if (batch) pending.forEach(w.topics::acceptSuggestion);
            else return w.topics.acceptSuggestion(target.suggestion());
            return (TopicNode) null;
        }, node -> {
            deciding.remove(id);
            w.refreshNodes(key.workspace(), () -> {
                if (node == null) return;
                if (w.bench.layout.groups().contains(group)) w.bench.layout.active = group;
                w.bench.open(w.topic(node.id()), true, action.equals("accept-side"));
            });
        }, error -> {
            deciding.remove(id);
            w.refreshNodes(key.workspace(), () -> {});
            w.tasks.error(error);
        });
    }

    private void openInspectionDialog() {
        if (disposed) {
            return;
        }
        RequestInspection ins = w.chat.getLastInspection(key.id());
        if (ins == null) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("请求 ID: ").append(ins.requestId()).append("\n");
        sb.append("上下文字符占用: ").append(ins.totalChars()).append(" / ").append(ins.budgetChars()).append("\n");
        sb.append("模型调用次数: ").append(ins.modelCalls())
                .append(" | Token (入/出): ").append(ins.inputTokens()).append(" / ").append(ins.outputTokens())
                .append(" | 延迟: ").append(ins.latencyMs()).append(" ms\n\n");
        sb.append("== 上下文来源明细 ==\n");
        for (ContextSourceReport src : ins.sources()) {
            sb.append("- [").append(src.loadMode()).append("] ").append(src.label())
                    .append(" (").append(src.charsUsed()).append(" chars) - ").append(src.note()).append("\n");
        }
        sb.append("\n== 工具调用记录 ==\n");
        if (ins.toolCalls().isEmpty()) {
            sb.append("（本轮未调用工具）\n");
        } else {
            for (ToolCallSummary tc : ins.toolCalls()) {
                sb.append("- ").append(tc.toolName()).append(tc.success() ? " [成功] " : " [失败] ")
                        .append("参数: ").append(tc.argumentsPreview()).append("\n");
            }
        }

        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("请求与用量检查");
        dialog.setHeaderText("最近一次请求上下文来源与工具调用记录");
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        w.themeManager.styleDialog(dialog);
        TextArea area = new TextArea(sb.toString());
        area.setEditable(false);
        area.setWrapText(true);
        area.setPrefRowCount(18);
        area.setPrefColumnCount(62);
        dialog.getDialogPane().setContent(area);
        dialog.showAndWait();
    }

}
