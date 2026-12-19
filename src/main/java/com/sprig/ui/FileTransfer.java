package com.sprig.ui;

import com.sprig.application.WorkspaceFileService;
import com.sprig.application.WorkspaceFileService.WorkspaceFileEntry;
import javafx.css.PseudoClass;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.input.*;
import javafx.scene.layout.Pane;
import javafx.stage.FileChooser;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

final class FileTransfer {
    private static final DataFormat FILE = new DataFormat("application/x-sprig-workspace-file");
    private static final PseudoClass OVER = PseudoClass.getPseudoClass("file-over");

    private FileTransfer() {}

    static void source(MainWindow w, Node row, Supplier<WorkspaceFileEntry> item) {
        row.setOnDragDetected(event -> {
            var entry = item.get();
            if (entry == null) return;
            var content = new ClipboardContent();
            content.put(FILE, w.workspace() + "\n" + entry.relativePath());
            row.startDragAndDrop(TransferMode.COPY).setContent(content);
            event.consume();
        });
    }

    static void install(MainWindow w, Pane area, Consumer<WorkspaceFileEntry> reference,
                        Consumer<WorkspaceFileEntry> uploaded) {
        var hint = new Label();
        hint.getStyleClass().add("file-hint");
        hint.setMouseTransparent(true);
        hint.setManaged(false);
        hint.setVisible(false);
        area.getChildren().add(hint);
        area.addEventFilter(DragEvent.DRAG_OVER, event -> {
            var board = event.getDragboard();
            boolean external = board.hasFiles();
            if (!external && (reference == null || internal(w, board) == null)) return;
            event.acceptTransferModes(TransferMode.COPY);
            area.pseudoClassStateChanged(OVER, true);
            hint.setText(reference == null ? "松开上传" : external ? "松开上传并引用" : "松开引用");
            hint.setVisible(true);
            if (area.getChildren().getLast() != hint) hint.toFront();
            hint.autosize();
            hint.relocate(Math.max(0, (area.getWidth() - hint.getWidth()) / 2), 4);
            event.consume();
        });
        area.setOnDragExited(event -> clear(area, hint));
        area.addEventFilter(DragEvent.DRAG_DROPPED, event -> {
            clear(area, hint);
            var board = event.getDragboard();
            var entry = internal(w, board);
            if (board.hasFiles()) upload(w, List.copyOf(board.getFiles()), uploaded);
            else if (reference != null && entry != null) reference.accept(entry);
            else return;
            event.setDropCompleted(true);
            event.consume();
        });
    }

    private static WorkspaceFileEntry internal(MainWindow w, Dragboard board) {
        if (!(board.getContent(FILE) instanceof String value)) return null;
        String prefix = w.workspace() + "\n";
        return value.startsWith(prefix) ? w.catalog.find(value.substring(prefix.length())) : null;
    }

    private static void clear(Node area, Label hint) {
        area.pseudoClassStateChanged(OVER, false);
        hint.setVisible(false);
    }

    static void choose(MainWindow w, Consumer<WorkspaceFileEntry> done) {
        var files = chooseFiles(w);
        if (!files.isEmpty()) upload(w, files, done);
    }

    static List<File> chooseFiles(MainWindow w) {
        var chooser = new FileChooser();
        chooser.setTitle("上传文本文件");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("UTF-8 文本文件",
                WorkspaceFileService.SUPPORTED_EXTENSIONS.stream().map(ext -> "*" + ext).toList()));
        var files = chooser.showOpenMultipleDialog(w.getScene().getWindow());
        return files == null ? List.of() : files;
    }

    static void upload(MainWindow w, List<File> files, Consumer<WorkspaceFileEntry> done) {
        String ws = w.workspace();
        List<String> errors = new ArrayList<>();
        w.tasks.run(() -> {
            List<WorkspaceFileEntry> imported = new ArrayList<>();
            for (File file : files) {
                try {
                    imported.add(w.files.importFile(ws, "files", file.toPath()));
                } catch (RuntimeException ex) {
                    errors.add(file.getName() + " · " + ex.getMessage());
                }
            }
            return imported;
        }, imported -> {
            if (!ws.equals(w.workspace())) return;
            if (!imported.isEmpty()) w.catalog.refresh();
            imported.forEach(done);
            if (!errors.isEmpty()) w.tasks.error(new IllegalArgumentException(String.join("\n", errors)));
        });
    }
}
