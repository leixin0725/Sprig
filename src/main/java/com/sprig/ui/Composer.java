package com.sprig.ui;

import com.sprig.domain.*;
import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.*;
import javafx.scene.text.Text;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;

import static com.sprig.domain.ReferenceTargetType.*;

/** 未发送内容归属于话题；页面关闭只解除控件绑定。 */
final class Composer extends VBox {
    private static final PseudoClass EXPANDED = PseudoClass.getPseudoClass("expanded");
    private final MainWindow w;
    private final ContentKey key;
    private final WorkbenchState.Draft draft;
    private final TextArea input = new TextArea();
    private final FlowPane chips = new FlowPane(4, 4);
    private final Button submit;
    private final Consumer<String> send;
    private List<ContextReference> pinned = List.of();
    private boolean busy;
    private boolean pending;
    private boolean archived;
    private boolean disposed;

    Composer(MainWindow w, ContentKey key, WorkbenchState.Draft draft, Consumer<String> send) {
        this.w = w;
        this.key = key;
        this.draft = draft;
        this.send = send;
        getStyleClass().add("composer");
        input.setPromptText("输入消息，@ 引用话题或文件");
        input.setWrapText(true);
        input.setPrefRowCount(1);
        input.setText(draft.text);
        submit = Icons.button("arrow-up", "发送 (Ctrl+Enter)", this::submit);
        submit.getStyleClass().add("primary-button");
        Region space = new Region();
        HBox.setHgrow(space, Priority.ALWAYS);
        HBox bar = new HBox(4, Icons.button("at-sign", "引用", this::choose),
                Icons.button("paperclip", "导入并引用文本文件", this::attach), space, submit);
        bar.setAlignment(Pos.CENTER_LEFT);
        getChildren().addAll(chips, input, bar);
        input.textProperty().addListener((o, old, value) -> {
            draft.text = value;
            resizeInput();
            update();
            w.changed();
        });
        input.fontProperty().addListener(o -> resizeInput());
        input.widthProperty().addListener(o -> resizeInput());
        input.addEventFilter(KeyEvent.KEY_PRESSED, this::keyPressed);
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
    }

    private void keyPressed(KeyEvent e) {
        if (e.getCode() == KeyCode.ENTER && e.isControlDown()) {
            e.consume();
            if (!busy && !submit.isDisabled()) submit();
        }
    }

    private void resizeInput() {
        Text text = new Text(input.getText() + " ");
        text.setFont(input.getFont());
        double em = input.getFont().getSize();
        text.setWrappingWidth(Math.max(3 * em, input.getWidth() - 2 * em));
        double limit = 11 * em;
        double height = Math.clamp(text.getLayoutBounds().getHeight() + 1.5 * em, 3 * em, limit);
        input.setPrefHeight(Math.ceil(height));
        input.pseudoClassStateChanged(EXPANDED, height >= limit);
    }

    private void submit() {
        if (busy) w.tasks.run(() -> { w.chat.cancelRequest(key.id()); return true; }, unused -> {});
        else send.accept(input.getText());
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
    void dispose() { disposed = true; }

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
