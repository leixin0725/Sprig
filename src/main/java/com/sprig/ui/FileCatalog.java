package com.sprig.ui;

import com.sprig.application.WorkspaceFileService.WorkspaceFileEntry;
import java.util.List;

final class FileCatalog {
    private final MainWindow w;
    private List<WorkspaceFileEntry> entries = List.of();
    private int generation;

    FileCatalog(MainWindow w) { this.w = w; }

    List<WorkspaceFileEntry> entries() { return entries; }

    WorkspaceFileEntry find(String path) {
        return entries.stream().filter(f -> f.relativePath().equals(path)).findFirst().orElse(null);
    }

    void reset() {
        entries = List.of();
        w.filesPanel.display(entries);
        refresh();
    }

    void refresh() {
        int revision = ++generation;
        String ws = w.workspace();
        if (ws == null) return;
        w.tasks.run(() -> {
            var list = w.files.listFiles(ws, null, false);
            w.rememberFiles(ws, list);
            return list;
        }, list -> {
            if (revision != generation || !ws.equals(w.workspace())) return;
            entries = List.copyOf(list);
            w.filesPanel.display(entries.stream().filter(f -> f.relativePath().startsWith("files/")).toList());
            for (var page : w.bench.pages()) {
                if (page instanceof ChatView chat) {
                    chat.refreshSummary();
                    chat.refreshSourceState();
                }
            }
        });
    }
}
