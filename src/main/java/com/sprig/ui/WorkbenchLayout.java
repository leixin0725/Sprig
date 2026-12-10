package com.sprig.ui;

import java.util.*;
import java.util.function.Predicate;

/** 树只记录用户安排的分屏，话题的父子关系不参与布局。 */
final class WorkbenchLayout {
    enum Edge { LEFT, RIGHT, TOP, BOTTOM }

    static final class Pane {
        public boolean vertical;
        public double ratio = .5;
        public Pane first, second;
        public List<ContentKey> tabs = new ArrayList<>();
        public ContentKey selected, preview;

        boolean leaf() { return first == null; }

        void remove(ContentKey key) {
            int index = tabs.indexOf(key);
            if (index < 0) return;
            tabs.remove(index);
            if (key.equals(preview)) preview = null;
            if (key.equals(selected)) selected = tabs.isEmpty() ? null : tabs.get(Math.min(index, tabs.size() - 1));
        }
    }

    Pane root = new Pane();
    Pane active = root;
    private final LinkedHashSet<ContentKey> recent = new LinkedHashSet<>();

    List<Pane> groups() {
        List<Pane> result = new ArrayList<>();
        collect(root, result);
        return result;
    }

    private void collect(Pane pane, List<Pane> out) {
        if (pane.leaf()) out.add(pane);
        else {
            collect(pane.first, out);
            collect(pane.second, out);
        }
    }

    Pane owner(ContentKey key) {
        return groups().stream().filter(p -> p.tabs.contains(key)).findFirst().orElse(null);
    }

    void select(ContentKey key) {
        Pane group = owner(key);
        if (group == null) return;
        active = group;
        group.selected = key;
        recent.addFirst(key);
    }

    ContentKey previous() {
        return recent.stream().filter(k -> !k.equals(active.selected)).findFirst().orElse(null);
    }

    void pin(ContentKey key) {
        Pane group = owner(key);
        if (group != null && key.equals(group.preview)) group.preview = null;
    }

    void open(ContentKey key, boolean permanent) {
        if (owner(key) == null) {
            if (!permanent && active.preview != null) {
                int index = active.tabs.indexOf(active.preview);
                recent.remove(active.tabs.set(index, key));
            } else active.tabs.add(key);
            if (!permanent) active.preview = key;
        }
        if (permanent) pin(key);
        select(key);
    }

    void close(ContentKey key) {
        Pane group = owner(key);
        if (group == null) return;
        group.remove(key);
        recent.remove(key);
        collapse();
    }

    private void collapse() {
        root = compact(root);
        if (root == null) root = new Pane();
        if (!groups().contains(active)) active = groups().getFirst();
        if (active.selected != null) recent.addFirst(active.selected);
    }

    private Pane compact(Pane p) {
        if (p.leaf()) return p.tabs.isEmpty() ? null : p;
        p.first = compact(p.first);
        p.second = compact(p.second);
        if (p.first == null) return p.second;
        return p.second == null ? p.first : p;
    }

    void move(ContentKey key, Pane target, int index, Edge edge) {
        Pane source = owner(key);
        if (source == null || !groups().contains(target)) return;
        if (edge != null && source == target && source.tabs.size() == 1) return;
        boolean temporary = key.equals(source.preview);
        if (source == target && source.tabs.indexOf(key) < index) index--;
        source.remove(key);
        if (edge != null) {
            Pane added = new Pane();
            Pane pair = new Pane();
            pair.vertical = edge == Edge.TOP || edge == Edge.BOTTOM;
            boolean before = edge == Edge.TOP || edge == Edge.LEFT;
            pair.first = before ? added : target;
            pair.second = before ? target : added;
            root = replace(root, target, pair);
            target = added;
        }
        target.tabs.add(Math.clamp(index, 0, target.tabs.size()), key);
        if (temporary && target.preview == null) target.preview = key;
        select(key);
        collapse();
    }

    private Pane replace(Pane p, Pane target, Pane pair) {
        if (p == target) return pair;
        if (!p.leaf()) {
            p.first = replace(p.first, target, pair);
            p.second = replace(p.second, target, pair);
        }
        return p;
    }

    void restore(Pane saved, ContentKey focus, Predicate<ContentKey> available) {
        recent.clear();
        root = Objects.requireNonNullElseGet(valid(saved, available, 0), Pane::new);
        collapse();
        if (focus != null) select(focus);
    }

    private Pane valid(Pane p, Predicate<ContentKey> available, int depth) {
        if (p == null || depth > 64) return null;
        if (p.first != null || p.second != null) {
            p.first = valid(p.first, available, depth + 1);
            p.second = valid(p.second, available, depth + 1);
            if (p.first == null) return p.second;
            if (p.second == null) return p.first;
            if (!(p.ratio > 0 && p.ratio < 1)) p.ratio = .5;
            p.tabs = new ArrayList<>();
            p.selected = p.preview = null;
            return p;
        }
        if (p.tabs == null) return null;
        p.tabs.removeIf(k -> k == null || !available.test(k) || !recent.add(k));
        if (p.tabs.isEmpty()) return null;
        if (!p.tabs.contains(p.selected)) p.selected = p.tabs.getFirst();
        if (!p.tabs.contains(p.preview)) p.preview = null;
        return p;
    }
}
