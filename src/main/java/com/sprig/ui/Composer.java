package com.sprig.ui;

import com.sprig.application.SourceReferenceService.SourceView;
import com.sprig.application.WorkspaceFileService;
import com.sprig.domain.*;
import com.sprig.domain.document.SourceDetail;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.control.*;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.*;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;

import static com.sprig.domain.ReferenceTargetType.*;

/** 未发送内容归属于话题；页面关闭只解除控件绑定。 */
final class Composer extends MessageInput {
    private final MainWindow w;
    private final ContentKey key;
    private final WorkbenchState.Draft draft;
    private List<ContextReference> pinned = List.of();
    private Map<String, SourceView> sourceStates = Map.of();
    private int sourceRevision;
    private boolean pending;
    private boolean archived;

    Composer(MainWindow w, ContentKey key, WorkbenchState.Draft draft, Consumer<String> send) {
        super(w, key.workspace(), "输入消息，@ 引用话题或文件", send);
        this.w = w;
        this.key = key;
        this.draft = draft;
        input.setText(draft.text);
        bar.getChildren().addAll(0, List.of(Icons.button("at-sign", "引用", this::choose),
                Icons.button("paperclip", "上传并引用文件", this::attach)));
        submit.addEventFilter(javafx.event.ActionEvent.ACTION, this::stopIfBusy);
        input.textProperty().addListener((o, old, value) -> {
            draft.text = value;
            update();
            w.changed();
        });
        input.addEventFilter(KeyEvent.KEY_TYPED, e -> {
            if ("@".equals(e.getCharacter()) && !e.isControlDown()
                    && (input.getCaretPosition() == 0 || Character.isWhitespace(input.getText().charAt(input.getCaretPosition() - 1)))) {
                e.consume();
                Platform.runLater(this::choose);
            }
        });
        FileTransfer.install(w, this, file -> referenceFile(file, false), file -> referenceFile(file, true));
        refreshPinned();
        redraw();
        update();
    }

    private void stopIfBusy(javafx.event.ActionEvent event) {
        if (!busy) return;
        event.consume();
        w.tasks.run(() -> { w.chat.cancelRequest(key.id()); return true; }, unused -> {});
    }

    void state(boolean archived, boolean busy) {
        this.archived = archived;
        this.busy = busy;
        update();
    }

    void pending(boolean value) { pending = value; update(); }

    private void update() {
        setDisable(archived);
        input.setDisable(pending);
        submit.setDisable(pending || !busy && draft.text.isBlank());
        String title = busy ? "停止" : "发送 (Ctrl+Enter)";
        if (!title.equals(submit.getAccessibleText())) {
            submit.setAccessibleText(title);
            submit.getTooltip().setText(title);
            submit.setGraphic(Icons.glyph(busy ? "square" : "arrow-up"));
        }
    }

    void prepare(String text) {
        if (!input.getText().equals(text)) input.setText(text);
    }

    void focus() { input.requestFocus(); }

    void sent() {
        input.setText(draft.text);
        redraw();
        if (w.bench.layout.active.selected != null && w.bench.layout.active.selected.equals(key)) focus();
    }

    private void refreshPinned() {
        w.tasks.run(() -> w.references.listPinnedReferences(key.id()), result -> {
            if (!disposed) { pinned = result; redraw(); }
        });
    }

    /** 文件变化、移动或删除后重读固定引用并重算来源状态，避免 chip 保留旧路径或旧状态。 */
    void refreshSourceState() {
        if (!disposed) refreshPinned();
    }

    void add(ReferenceTargetType type, String target, String label, boolean fixed) {
        add(type, target, label, fixed, null);
    }

    void add(ReferenceTargetType type, String target, String label, boolean fixed, SourceDetail detail) {
        add(type, target, label, fixed, detail, false);
    }

    private void add(ReferenceTargetType type, String target, String label, boolean fixed, SourceDetail detail,
                     boolean uploaded) {
        if (archived || disposed) return;
        if (fixed) {
            w.tasks.run(() -> w.references.pinReference(key.id(), type, target, label, detail), r -> refreshPinned());
        } else if (draft.refs.stream().noneMatch(r -> r.targetType() == type && r.targetRef().equals(target))) {
            var ref = temporaryReference("tmp-" + UUID.randomUUID(), key.id(), type, target, label, Instant.now(), detail);
            draft.refs.add(uploaded ? ref.asUpload(key.workspace()) : ref);
            redraw();
            w.changed();
        }
        if (w.bench.layout.active.selected != null && key.equals(w.bench.layout.active.selected)) focus();
    }

    /** 临时文件引用连同来源快照一起构造；无快照（文本或读取失败）时保持旧引用语义。 */
    static ContextReference temporaryReference(String id, String nodeId, ReferenceTargetType type, String target,
                                               String label, Instant now, SourceDetail detail) {
        if (detail == null) {
            return new ContextReference(id, nodeId, type, target, label, ReferenceScope.TEMPORARY, now);
        }
        return new ContextReference(id, nodeId, type, target, label, ReferenceScope.TEMPORARY, now,
                detail.location(), detail.excerpt(), detail.version().sha256(),
                detail.version().modifiedMillis(), detail.version().sizeBytes());
    }

    private void redraw() {
        renderChips();
        refreshSourceStates();
    }

    private void renderChips() {
        chips.getChildren().clear();
        pinned.forEach(this::chip);
        draft.refs.forEach(this::chip);
        if (draft.refs.stream().anyMatch(ContextReference::uploadedPdf)) {
            chips.getChildren().add(FilePresentation.pdfNotice());
        }
        chips.setManaged(!chips.getChildren().isEmpty());
    }

    /** 来源状态在后台批量计算；迟到的结果按 revision 丢弃，避免旧工作区状态写回 chip。 */
    private void refreshSourceStates() {
        if (disposed) return;
        List<ContextReference> refs = new ArrayList<>();
        pinned.stream().filter(ref -> ref.targetType() == FILE).forEach(refs::add);
        draft.refs.stream().filter(ref -> ref.targetType() == FILE).forEach(refs::add);
        int revision = ++sourceRevision;
        if (refs.isEmpty() || w.sourceReferences == null) {
            if (!sourceStates.isEmpty()) {
                sourceStates = Map.of();
                renderChips();
            }
            return;
        }
        String ws = key.workspace();
        w.tasks.run(() -> loadSourceStates(ws, refs), states -> {
            if (disposed || revision != sourceRevision) return;
            sourceStates = states;
            renderChips();
        });
    }

    private Map<String, SourceView> loadSourceStates(String ws, List<ContextReference> refs) {
        Map<String, SourceView> states = new HashMap<>();
        for (ContextReference ref : refs) {
            try {
                SourceView view = ref.scope() == ReferenceScope.PINNED
                        ? w.sourceReferences.pinned(ws, ref)
                        : w.sourceReferences.view(ws, "", ref.targetRef(), ref.sourceLocation(), ref.excerpt(),
                                ref.versionSha256(), ref.versionModifiedMillis(), ref.versionSizeBytes());
                if (view != null) states.put(ref.id(), view);
            } catch (RuntimeException ignored) {
                // 来源状态只是展示增强；单项读取失败时按未加载状态显示，不阻塞输入。
            }
        }
        return states;
    }

    private void chip(ContextReference ref) {
        boolean fixed = ref.scope() == ReferenceScope.PINNED;
        boolean file = ref.targetType() == FILE;
        SourceView view = file ? sourceStates.get(ref.id()) : null;
        // 状态视图含重命名后的最新文件名；尚未算完时回退到引用自身保存的标签与定位。
        String text = file ? (view != null ? view.formattedLabel() : ref.displayWithLocation()) : ref.displayLabel();
        String tooltip = file ? FilePresentation.referenceTooltip(ref, view) : ref.displayLabel();
        Label label = new Label(text, Icons.glyph(fixed ? "pin" : "link"));
        label.setMaxWidth(file ? 220 : 160);
        label.setTooltip(new Tooltip(tooltip));
        boolean stale = view != null && view.stale();
        boolean missing = view != null && view.missing();
        HBox chip = new HBox(2, label);
        chip.getStyleClass().add("chip");
        chip.setAlignment(Pos.CENTER_LEFT);
        if (file) {
            chip.getStyleClass().add("source-chip");
            label.getStyleClass().add("source-open");
            if (stale) chip.getStyleClass().addAll("source-stale", "stale");
            if (missing) chip.getStyleClass().addAll("source-missing", "missing");
            if (!missing && (view == null || view.openable()) && !archived) {
                label.setCursor(Cursor.HAND);
                label.setOnMouseClicked(event -> {
                    if (event.getButton() == MouseButton.PRIMARY && event.isStillSincePress()) openSource(ref, view);
                });
            }
            String badge = FilePresentation.statusBadge(view == null ? null : view.status());
            if (!badge.isEmpty()) {
                Label state = new Label(badge);
                state.getStyleClass().addAll("source-status", stale ? "source-stale" : "source-missing");
                if (missing) state.getStyleClass().add("muted-label");
                state.setTooltip(new Tooltip(tooltip));
                chip.getChildren().add(state);
            }
            Button copy = Icons.button("copy", "复制位置",
                    () -> MainWindow.copyText(FilePresentation.referenceLocation(ref, view)));
            copy.getStyleClass().add("source-copy");
            chip.getChildren().add(copy);
        }
        chip.getChildren().add(Icons.button("x", fixed ? "解除固定引用" : "移除本次引用", () -> {
            if (fixed) w.tasks.run(() -> { w.references.unpinReference(ref.id()); return true; }, done -> refreshPinned());
            else { draft.refs.remove(ref); redraw(); w.changed(); }
        }));
        chips.getChildren().add(chip);
    }

    private void openSource(ContextReference ref, SourceView view) {
        if (disposed || archived || ref.targetType() != FILE) return;
        if (view != null && !view.openable()) return;
        w.openExternal(ref.targetRef());
    }

    private void choose() {
        if (disposed || archived) return;
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("添加引用");
        w.themeManager.styleDialog(dialog);
        ComboBox<ContentKey> choices = new ComboBox<>();
        choices.setPrefWidth(360);
        choices.setConverter(new javafx.util.StringConverter<>() {
            public String toString(ContentKey k) {
                return k == null ? "" : k.file() ? "文件 · " + k.id() : "话题 · " + w.title(k);
            }
            public ContentKey fromString(String text) { return null; }
        });
        w.nodes.values().stream().filter(n -> !n.archived() && !n.id().equals(key.id()))
                .forEach(n -> choices.getItems().add(w.topic(n.id())));
        w.catalog.entries().forEach(f -> choices.getItems().add(w.file(f.relativePath())));
        choices.getSelectionModel().selectFirst();
        CheckBox fixed = new CheckBox("固定引用，直至解除");
        dialog.getDialogPane().setContent(new VBox(10, choices, fixed));
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        if (dialog.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;
        ContentKey k = choices.getValue();
        if (k == null) return;
        if (k.file()) addFileReference(k.id(), fileName(k.id()), fixed.isSelected());
        else add(NODE, k.id(), w.title(k), fixed.isSelected());
    }

    private void attach() {
        FileTransfer.choose(w, file -> referenceFile(file, true));
    }

    private void referenceFile(WorkspaceFileService.WorkspaceFileEntry file, boolean uploaded) {
        if (!key.workspace().equals(w.workspace())) return;
        addFileReference(file.relativePath(), file.name(), false, uploaded);
    }

    /** 常用文件先取来源快照再落引用；读取失败不阻止添加，仅退化为无快照旧引用。 */
    void addFileReference(String path, String label, boolean fixed) {
        addFileReference(path, label, fixed, false);
    }

    private void addFileReference(String path, String label, boolean fixed, boolean uploaded) {
        if (archived || disposed || !key.workspace().equals(w.workspace())) return;
        if (WorkspaceFileService.isSupportedTextFile(path) || w.documents == null) {
            add(FILE, path, label, fixed, null);
            return;
        }
        String ws = key.workspace();
        w.tasks.run(() -> sourceDetail(ws, path), detail -> {
            if (disposed || !ws.equals(w.workspace()) || !ws.equals(key.workspace())) return;
            add(FILE, path, label, fixed, detail, uploaded);
        });
    }

    private SourceDetail sourceDetail(String ws, String path) {
        try {
            return w.documents.sourceDetail(ws, path);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String fileName(String path) {
        return path.contains("/") ? path.substring(path.lastIndexOf('/') + 1) : path;
    }
}
