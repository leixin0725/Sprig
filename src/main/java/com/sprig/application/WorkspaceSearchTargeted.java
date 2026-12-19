package com.sprig.application;

import com.sprig.application.WorkspaceSearchService.HitSourceType;
import com.sprig.application.WorkspaceSearchService.SearchHit;
import com.sprig.application.WorkspaceSearchService.SearchOutcome;
import com.sprig.domain.TopicNode;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentSearchHit;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentSearchResult;
import com.sprig.persistence.NioWorkspaceStorage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 单文件定向检索：文本按子串与 offset:N 游标；常用文档交给 {@link DocumentService#search} 解析，
 * 透传 location/cursor/maxHits/maxChars，并诚实报告续读与不完整范围。归档节点文件不可检索。
 */
final class WorkspaceSearchTargeted {

    private final NodeRepository nodeRepository;
    private final WorkspaceFileService fileService;
    private final DocumentService documentService;

    WorkspaceSearchTargeted(NodeRepository nodeRepository, WorkspaceFileService fileService,
                            DocumentService documentService) {
        this.nodeRepository = nodeRepository;
        this.fileService = fileService;
        this.documentService = documentService;
    }

    SearchOutcome search(String workspaceId, String keyword, String rawPath, String location,
                         int maxHits, String cursor, int maxChars) {
        Path resolved = fileService.resolveManagedPath(workspaceId, rawPath);
        String canonical = fileService.workspaceRoot(workspaceId).relativize(resolved).toString().replace('\\', '/');
        ensureActiveNodePath(workspaceId, canonical);
        if (!Files.isRegularFile(resolved)) {
            throw new SprigException("文件不存在: " + canonical);
        }
        String fileName = resolved.getFileName().toString();
        if (WorkspaceFileService.isSupportedTextFile(fileName)) {
            return searchTextTargeted(workspaceId, keyword, resolved, canonical, location, cursor, maxHits, maxChars);
        }
        if (WorkspaceFileService.isDocumentFile(fileName)) {
            return searchDocumentTargeted(workspaceId, keyword, resolved, canonical, location, cursor, maxHits, maxChars);
        }
        throw new SprigException("不支持检索该文件类型: " + canonical);
    }

    private SearchOutcome searchTextTargeted(
            String workspaceId, String keyword, Path file, String canonical, String location,
            String cursor, int maxHits, int maxChars) {
        String content = fileService.readTextFile(workspaceId, canonical);
        int length = content.length();
        int start;
        if (!cursor.isEmpty()) {
            start = parseTextOffset(cursor, "cursor");
        } else if (!location.isEmpty()) {
            start = parseTextOffset(location, "location");
        } else {
            start = 0;
        }
        if (start > length) {
            throw new IllegalArgumentException("offset 超出文本长度: " + start + "（共 " + length + " 字符）");
        }
        String fileName = file.getFileName().toString();
        String owner = WorkspaceSearchService.extractNodeId(canonical);
        HitSourceType type = cognitionSource(fileName) ? HitSourceType.COGNITION_FILE : HitSourceType.WORKSPACE_FILE;

        List<Integer> selected = new ArrayList<>();
        int total = 0;
        int nextIndex = -1;
        int snippetChars = 0;
        int matchLen = Math.max(1, keyword.length());
        int searchFrom = start;
        int idx;
        while ((idx = content.indexOf(keyword, searchFrom)) >= 0) {
            total++;
            if (selected.size() < maxHits) {
                String snippet = WorkspaceSearchService.extractSnippet(content, idx, matchLen);
                if (selected.isEmpty() || snippetChars + snippet.length() <= maxChars) {
                    selected.add(idx);
                    snippetChars += snippet.length();
                } else if (nextIndex < 0) {
                    nextIndex = idx;
                }
            } else if (nextIndex < 0) {
                nextIndex = idx;
            }
            searchFrom = idx + matchLen;
        }

        List<SearchHit> hits = new ArrayList<>();
        for (int matchIndex : selected) {
            hits.add(new SearchHit(type, owner, canonical, fileName,
                    WorkspaceSearchService.extractSnippet(content, matchIndex, matchLen), "offset:" + matchIndex));
        }
        boolean complete = nextIndex < 0;
        String continuation = complete ? null : "offset:" + nextIndex;
        List<String> gaps = new ArrayList<>();
        if (!complete) {
            gaps.add("命中未全部返回：共 " + total + " 处，本轮返回 " + selected.size()
                    + " 处（受 maxHits 或 maxChars 限制）；可按 cursor 继续");
        }
        String range = start == 0
                ? "offset:0–" + length + "（全文）"
                : "offset:" + start + "–" + length + "（自起点至文末）";
        String coverage = "定向文本（UTF-8）: " + range + "；命中 " + total + " 处，本轮返回 " + selected.size()
                + " 处；" + (complete ? "已查范围已读完" : "尚未查完，有续读 cursor");
        String version = FileVersions.sha256(file);
        return new SearchOutcome(hits, coverage, complete, continuation, gaps, version, "文本文件（UTF-8）", range);
    }

    private SearchOutcome searchDocumentTargeted(
            String workspaceId, String keyword, Path file, String canonical, String location,
            String cursor, int maxHits, int maxChars) {
        if (documentService == null) {
            throw new SprigException("文档服务尚未装配，无法定向检索文档: " + canonical);
        }
        DocumentSearchResult raw = documentService.search(workspaceId, canonical,
                new DocumentSearchRequest(keyword, location, maxHits, cursor, maxChars));
        DocumentFormat format = raw.format();
        String formatLabel = format == null ? "常用文档" : format.label();
        String fileName = file.getFileName().toString();
        String owner = WorkspaceSearchService.extractNodeId(canonical);
        HitSourceType type = cognitionSource(fileName) ? HitSourceType.COGNITION_FILE : HitSourceType.WORKSPACE_FILE;
        List<SearchHit> hits = new ArrayList<>();
        for (DocumentSearchHit hit : raw.hits()) {
            hits.add(new SearchHit(type, owner, canonical,
                    hit.title().isBlank() ? fileName : hit.title(), hit.excerpt(), hit.location()));
        }
        String continuation = raw.continuation();
        // 有 continuation 时必须视为未查完，即使适配器把本次范围标成 complete。
        boolean complete = raw.complete() && continuation == null;
        String searchedRange = raw.searchedRange();
        List<String> gaps = new ArrayList<>(raw.missing());
        if (continuation != null) {
            gaps.add("本轮尚未查完（存在续读 cursor），不能断言全文没有；请原样回传 cursor 继续");
        } else if (!raw.complete()) {
            gaps.add("适配器报告本次请求范围未完整覆盖且未给出续读 cursor；请缩小 location 后重试");
        }
        String range = searchedRange.isBlank() ? "未报告" : searchedRange;
        String coverage = "定向文档 " + formatLabel + ": 已查范围 " + range + "；命中 " + hits.size() + " 条；"
                + (complete ? "本次范围已读完" : "范围不完整，尚未查完");
        return new SearchOutcome(hits, coverage, complete, continuation, gaps,
                raw.version(), formatLabel, searchedRange);
    }

    /** 定向检索不得绕过归档：路径规范化后若属于已归档/不可访问节点的目录则拒绝。 */
    private void ensureActiveNodePath(String workspaceId, String canonical) {
        String nodeId = WorkspaceSearchService.extractNodeId(canonical);
        if (nodeId == null) {
            return;
        }
        TopicNode node = nodeRepository.findById(nodeId).orElse(null);
        if (node == null || node.archived() || !node.workspaceId().equals(workspaceId)) {
            throw new SprigException("节点已归档或不可访问，不能检索其文件: " + canonical);
        }
    }

    private static int parseTextOffset(String raw, String fieldName) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException(fieldName + " 不能为空（文本文件请使用 offset:N）");
        }
        if (!value.toLowerCase(Locale.ROOT).startsWith("offset:")) {
            throw new IllegalArgumentException(fieldName + " 仅支持 offset:N 形式（N 为非负整数）: " + raw);
        }
        String number = value.substring("offset:".length()).trim();
        try {
            int parsed = Integer.parseInt(number);
            if (parsed < 0) {
                throw new NumberFormatException("negative");
            }
            return parsed;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(fieldName + " 仅支持 offset:N 形式（N 为非负整数）: " + raw);
        }
    }

    private static boolean cognitionSource(String fileName) {
        return NioWorkspaceStorage.COGNITION_FILE_NAME.equals(fileName);
    }
}
