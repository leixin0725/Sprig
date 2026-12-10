package com.sprig.ui;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sprig.application.SprigException;
import com.sprig.application.WorkbenchRepository;
import com.sprig.domain.ContextReference;
import com.sprig.domain.ReferenceScope;
import com.sprig.domain.ReferenceTargetType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 工作台只恢复界面和输入，快照中不包含请求、模型设置或可执行指令。 */
final class WorkbenchState {
    private static final Logger LOG = LoggerFactory.getLogger(WorkbenchState.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int VERSION = 1;
    private static final Window DEFAULT_WINDOW = new Window(1240, 760, null);

    record Snapshot(WorkbenchLayout.Pane root, ContentKey focus, boolean shown, double sidebarWidth) { }

    static final class Draft {
        String text = "";
        List<ContextReference> refs = new ArrayList<>();
    }

    private record Window(double width, double height, String workspace) { }
    private record Layout(int version, Snapshot snapshot) { }
    private record SavedDraft(String text, List<SavedReference> refs) { }
    private record SavedReference(String id, ReferenceTargetType type, String target, String label, String createdAt) {
        static SavedReference of(ContextReference ref) {
            return new SavedReference(ref.id(), ref.targetType(), ref.targetRef(), ref.displayLabel(),
                    ref.createdAt().toString());
        }

        ContextReference restore(String nodeId) {
            return new ContextReference(id, nodeId, type, target, label, ReferenceScope.TEMPORARY,
                    Instant.parse(createdAt));
        }
    }

    private final WorkbenchRepository repo;
    private volatile Window window;

    WorkbenchState(WorkbenchRepository repo) {
        this.repo = repo;
        Window saved = decode(repo.loadWindow(), Window.class);
        window = saved != null && validSize(saved.width()) && validSize(saved.height()) ? saved : DEFAULT_WINDOW;
    }

    String lastWorkspace() {
        return window.workspace();
    }

    double width() {
        return window.width();
    }

    double height() {
        return window.height();
    }

    void window(double width, double height, String workspaceId) {
        if (!validSize(width) || !validSize(height)) return;
        Window next = new Window(width, height, workspaceId);
        repo.saveWindow(encode(next));
        window = next;
    }

    private static boolean validSize(double value) {
        return Double.isFinite(value) && value > 0;
    }

    Snapshot load(String ws) {
        Layout layout = decode(repo.loadLayout(ws), Layout.class);
        if (layout == null || layout.version() != VERSION) return null;
        Snapshot snapshot = layout.snapshot();
        if (snapshot == null || !validSize(snapshot.sidebarWidth()) || snapshot.root() == null) return null;
        return snapshot;
    }

    void save(String ws, Snapshot snapshot) {
        repo.saveLayout(ws, encode(new Layout(VERSION, snapshot)));
    }

    Map<String, Draft> drafts(String ws) {
        Map<String, Draft> drafts = new HashMap<>();
        repo.loadDrafts(ws).forEach((nodeId, value) -> {
            SavedDraft saved = decode(value, SavedDraft.class);
            if (saved == null) return;
            Draft draft = new Draft();
            draft.text = saved.text() == null ? "" : saved.text();
            if (saved.refs() != null) {
                for (SavedReference ref : saved.refs()) {
                    try {
                        draft.refs.add(ref.restore(nodeId));
                    } catch (DateTimeParseException | NullPointerException ex) {
                        LOG.warn("已跳过损坏的临时引用，保留输入正文 nodeId={}", nodeId);
                    }
                }
            }
            drafts.put(nodeId, draft);
        });
        return drafts;
    }

    void saveDrafts(String ws, Map<String, Draft> drafts) {
        repo.saveDrafts(ws, freeze(drafts));
    }

    // 在 FX 线程截取不可变数据，队列中不再访问可变的分屏树和输入控件。
    Runnable capture(String ws, Snapshot snapshot, Map<String, Draft> drafts) {
        String layout = encode(new Layout(VERSION, snapshot));
        Map<String, String> inputs = freeze(drafts);
        return () -> {
            repo.saveDrafts(ws, inputs);
            repo.saveLayout(ws, layout);
        };
    }

    private static Map<String, String> freeze(Map<String, Draft> drafts) {
        Map<String, String> values = new HashMap<>();
        drafts.forEach((nodeId, draft) -> {
            List<SavedReference> refs = draft.refs.stream()
                    .filter(ref -> ref.scope() == ReferenceScope.TEMPORARY && nodeId.equals(ref.nodeId()))
                    .map(SavedReference::of)
                    .toList();
            if (!draft.text.isEmpty() || !refs.isEmpty()) {
                values.put(nodeId, encode(new SavedDraft(draft.text, refs)));
            }
        });
        return Map.copyOf(values);
    }

    private static String encode(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new SprigException("无法保存工作现场", ex);
        }
    }

    private static <T> T decode(String json, Class<T> type) {
        if (json == null) return null;
        try {
            return JSON.readValue(json, type);
        } catch (JsonProcessingException ex) {
            LOG.warn("无法恢复 {}，已跳过该项", type.getSimpleName());
            return null;
        }
    }
}
