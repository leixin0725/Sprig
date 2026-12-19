package com.sprig.application;

import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentFragment;
import com.sprig.domain.document.DocumentSearchHit;
import com.sprig.domain.document.DocumentVersion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 单进程、按文件版本失效的提取片段缓存；只保存文字，不缓存整本或任何位图，也不落盘。
 * 常规工作区检索只查这里已有的片段，不因搜索未解析文件而触发整份文档解析。
 */
final class DocumentExtractionCache {

    private static final int MAX_ENTRIES = 48;
    private static final int MAX_TOTAL_CHARS = 300_000;

    private record Fragment(String location, String body, String extraction) {
    }

    private record Entry(DocumentFormat format, long modifiedMillis, long sizeBytes, List<Fragment> fragments,
                         Path file) {
    }

    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);
    private int totalChars;

    synchronized void rememberRead(String workspaceId, String path, Path file, DocumentVersion version,
                                   DocumentFormat format, List<DocumentFragment> fragments) {
        List<Fragment> stored = new ArrayList<>();
        int chars = 0;
        for (DocumentFragment fragment : fragments) {
            if (fragment.body().isBlank()) continue;
            String body = fragment.body();
            if (chars + body.length() > MAX_TOTAL_CHARS) {
                int room = MAX_TOTAL_CHARS - chars;
                if (room < 200) break;
                body = body.substring(0, room);
            }
            stored.add(new Fragment(fragment.location(), body, fragment.extraction()));
            chars += body.length();
        }
        put(workspaceId, path, file, version, format, stored, chars);
    }

    synchronized void rememberHit(String workspaceId, String path, Path file, DocumentVersion version,
                                  DocumentFormat format, DocumentSearchHit hit) {
        Fragment fragment = new Fragment(hit.location(), hit.excerpt(), hit.kind());
        put(workspaceId, path, file, version, format, List.of(fragment), hit.excerpt().length());
    }

    private void put(String workspaceId, String path, Path file, DocumentVersion version, DocumentFormat format,
                     List<Fragment> fragments, int chars) {
        String key = key(workspaceId, path);
        Entry old = entries.remove(key);
        if (old != null) {
            totalChars -= old.fragments().stream().mapToInt(fragment -> fragment.body().length()).sum();
        }
        totalChars = Math.max(0, totalChars);
        if (chars > MAX_TOTAL_CHARS || fragments.isEmpty()) {
            return;
        }
        entries.put(key, new Entry(format, version.modifiedMillis(), version.sizeBytes(), List.copyOf(fragments), file));
        totalChars += chars;
        while (entries.size() > MAX_ENTRIES || totalChars > MAX_TOTAL_CHARS) {
            var iterator = entries.entrySet().iterator();
            if (!iterator.hasNext()) break;
            Entry removed = iterator.next().getValue();
            totalChars -= removed.fragments().stream().mapToInt(fragment -> fragment.body().length()).sum();
            iterator.remove();
        }
        totalChars = Math.max(0, totalChars);
    }

    /** 只返回仍与当前文件大小、修改时间匹配的缓存片段；内容是否变化由版本比对负责。 */
    synchronized List<DocumentSearchHit> search(String workspaceId, String path, String keyword, int maxHits) {
        if (keyword == null || keyword.isBlank()) return List.of();
        Entry entry = entries.get(key(workspaceId, path));
        if (entry == null || !stillSameStat(entry.file(), entry)) return List.of();
        String needle = keyword.toLowerCase(Locale.ROOT);
        List<DocumentSearchHit> hits = new ArrayList<>();
        for (Fragment fragment : entry.fragments()) {
            String body = fragment.body();
            int index = body.toLowerCase(Locale.ROOT).indexOf(needle);
            if (index < 0) continue;
            hits.add(new DocumentSearchHit(fragment.location(), fragment.location(),
                    snippet(body, index, keyword.length()), fragment.extraction()));
            if (hits.size() >= maxHits) break;
        }
        return hits;
    }

    synchronized boolean hasFreshEntry(String workspaceId, String path) {
        Entry entry = entries.get(key(workspaceId, path));
        return entry != null && stillSameStat(entry.file(), entry);
    }

    synchronized void invalidate(String workspaceId, String path) {
        Entry removed = entries.remove(key(workspaceId, path));
        if (removed != null) {
            totalChars -= removed.fragments().stream().mapToInt(fragment -> fragment.body().length()).sum();
            totalChars = Math.max(0, totalChars);
        }
    }

    synchronized void clear() {
        entries.clear();
        totalChars = 0;
    }

    synchronized void clearWorkspace(String workspaceId) {
        String prefix = workspaceId + "|";
        var iterator = entries.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (entry.getKey().startsWith(prefix)) {
                totalChars -= entry.getValue().fragments().stream().mapToInt(fragment -> fragment.body().length()).sum();
                iterator.remove();
            }
        }
        totalChars = Math.max(0, totalChars);
    }

    private static boolean stillSameStat(Path file, Entry entry) {
        try {
            return Files.size(file) == entry.sizeBytes()
                    && Files.getLastModifiedTime(file).toMillis() == entry.modifiedMillis();
        } catch (IOException | RuntimeException ex) {
            return false;
        }
    }

    private static String snippet(String body, int index, int matchLen) {
        int start = Math.max(0, index - 32);
        int end = Math.min(body.length(), index + matchLen + 72);
        String raw = body.substring(start, end).replace('\n', ' ').replace('\r', ' ').trim();
        return (start > 0 ? "..." : "") + raw + (end < body.length() ? "..." : "");
    }

    private static String key(String workspaceId, String path) {
        return workspaceId + "|" + path;
    }
}
