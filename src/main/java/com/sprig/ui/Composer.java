package com.sprig.ui;

import com.sprig.domain.*;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.input.KeyEvent;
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
    private boolean pending;
    private boolean archived;

    Composer(MainWindow w, ContentKey key, WorkbenchState.Draft draft, Consumer<String> send) {
        super(w, key.workspace(), "输入消息，@ 引用话题或文件", send);
        this.w = w;
        this.key = key;
        this.draft = draft;
        input.setText(draft.text);
        bar.getChildren().addAll(0, List.of(Icons.button("at-sign", "引用", this::choose),
                Icons.button("paperclip", "导入并引用文本文件", this::attach)));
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
        FileTransfer.install(w, this, this::referenceFile, this::referenceFile);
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

    void add(ReferenceTargetType type, String target, String label, boolean fixed) {
        if (archived || disposed) return;
        if (fixed) {
            w.tasks.run(() -> w.references.pinReference(key.id(), type, target, label), r -> refreshPinned());
        } else if (draft.refs.stream().noneMatch(r -> r.targetType() == type && r.targetRef().equals(target))) {
            draft.refs.add(new ContextReference("tmp-" + UUID.randomUUID(), key.id(), type, target, label,
                    ReferenceScope.TEMPORARY, Instant.now()));
            redraw();
            w.changed();
        }
        if (w.bench.layout.active.selected != null && key.equals(w.bench.layout.active.selected)) focus();
    }

    private void redraw() {
        chips.getChildren().clear();
        pinned.forEach(this::chip);
        draft.refs.forEach(this::chip);
        chips.setManaged(!chips.getChildren().isEmpty());
    }

    private void chip(ContextReference ref) {
        boolean fixed = ref.scope() == ReferenceScope.PINNED;
        Label label = new Label(ref.displayLabel(), Icons.glyph(fixed ? "pin" : "link"));
        label.setMaxWidth(160);
        label.setTooltip(new Tooltip(ref.displayLabel()));
        HBox chip = new HBox(2, label, Icons.button("x", fixed ? "解除固定引用" : "移除本次引用", () -> {
            if (fixed) w.tasks.run(() -> { w.references.unpinReference(ref.id()); return true; }, done -> refreshPinned());
            else { draft.refs.remove(ref); redraw(); w.changed(); }
        }));
        chip.getStyleClass().add("chip");
        chip.setAlignment(Pos.CENTER_LEFT);
        chips.getChildren().add(chip);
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
        if (k != null) add(k.file() ? FILE : NODE, k.id(), k.file() ? k.id() : w.title(k), fixed.isSelected());
    }

    private void attach() {
        FileTransfer.choose(w, this::referenceFile);
    }

    private void referenceFile(com.sprig.application.WorkspaceFileService.WorkspaceFileEntry file) {
        if (!key.workspace().equals(w.workspace())) return;
        add(FILE, file.relativePath(), file.name(), false);
    }
}
