package com.sprig.application;

import com.sprig.domain.TopicNode;
import com.sprig.domain.document.DocumentSearchHit;
import com.sprig.persistence.DatabaseManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 工作区跨节点中文子串检索服务：自动排除已归档或已删除节点及其资源。
 *
 * <p>全局检索保持“节点标题 → 文本文件/已解析文档缓存 → 对话消息”的顺序；常用文件只在已提取缓存中检索，
 * 不因全局搜索触发整份文档解析。定向检索只查指定文件，并把覆盖范围、缺口、续读游标原样报告给调用方。</p>
 */
public final class WorkspaceSearchService {

    public static final int DEFAULT_MAX_HITS = 8;
    public static final int MAX_MAX_HITS = 20;
    public static final int DEFAULT_DOCUMENT_MAX_CHARS = 4800;
    private static final int MAX_UNRESOLVED_PATHS_IN_GAP = 5;

    public enum HitSourceType {
        NODE_TITLE,
        MESSAGE,
        COGNITION_FILE,
        WORKSPACE_FILE
    }

    public record SearchHit(
            HitSourceType sourceType,
            String nodeId,
            String relativePath,
            String title,
            String snippet,
            String location
    ) {
        /** 兼容旧调用的 5 参构造；location 可空。 */
        public SearchHit(HitSourceType sourceType, String nodeId, String relativePath, String title, String snippet) {
            this(sourceType, nodeId, relativePath, title, snippet, null);
        }
    }

    /**
     * 详细检索结果。coverage 说明已查范围；complete 仅在已查范围全部查完且无未覆盖内容时为真；
     * continuation 非空时 complete 必为 false；version/formatLabel/searchedRange 用于定向文件检索的续读与回传。
     */
    public record SearchOutcome(
            List<SearchHit> hits,
            String coverage,
            boolean complete,
            String continuation,
            List<String> gaps,
            String version,
            String formatLabel,
            String searchedRange
    ) {
        public SearchOutcome {
            hits = hits == null ? List.of() : List.copyOf(hits);
            coverage = coverage == null ? "" : coverage;
            continuation = continuation == null || continuation.isBlank() ? null : continuation;
            gaps = gaps == null ? List.of() : List.copyOf(gaps);
            version = version == null ? "" : version;
            formatLabel = formatLabel == null ? "" : formatLabel;
            searchedRange = searchedRange == null ? "" : searchedRange;
        }

        public boolean hasContinuation() {
            return continuation != null;
        }
    }

    private final DatabaseManager databaseManager;
    private final NodeRepository nodeRepository;
    private final WorkspaceFileService fileService;
    private final DocumentService documentService;
    private final WorkspaceSearchTargeted targetedSearch;

    public WorkspaceSearchService(
            DatabaseManager databaseManager,
            NodeRepository nodeRepository,
            WorkspaceFileService fileService) {
        this(databaseManager, nodeRepository, fileService, null);
    }

    public WorkspaceSearchService(
            DatabaseManager databaseManager,
            NodeRepository nodeRepository,
            WorkspaceFileService fileService,
            DocumentService documentService) {
        this.databaseManager = Objects.requireNonNull(databaseManager);
        this.nodeRepository = Objects.requireNonNull(nodeRepository);
        this.fileService = Objects.requireNonNull(fileService);
        this.documentService = documentService;
        this.targetedSearch = new WorkspaceSearchTargeted(this.nodeRepository, this.fileService, documentService);
    }

    /** 供 Agent 工具装配使用；未装配文档服务时为空。 */
    public Optional<DocumentService> documentService() {
        return Optional.ofNullable(documentService);
    }

    /**
     * 旧调用入口：等价于全局详细检索，仅返回命中列表；不解析文档，只看已提取缓存与文件名。
     */
    public List<SearchHit> search(String workspaceId, String rawKeyword, int maxHits) {
        Objects.requireNonNull(workspaceId, "workspaceId must not be null");
        String keyword = rawKeyword == null ? "" : rawKeyword.trim();
        if (keyword.isEmpty() || maxHits <= 0) {
            return List.of();
        }
        return searchDetailed(workspaceId, keyword, null, null,
                Math.min(MAX_MAX_HITS, maxHits), null, DEFAULT_DOCUMENT_MAX_CHARS).hits();
    }

    /**
     * 全局或单文件定向检索。
     *
     * @param path     为空时全局检索；非空时仅检索该文件（文本或常用文档）
     * @param location 定向检索的位置限定；文本文件为 offset:N，文档按适配器约定（如 page:12、sheet:数据!C8）
     * @param cursor   续读游标；旧调用可为空
     * @param maxChars 定向文档检索的正文/摘要字符预算，未指定时取 4800
     */
    public SearchOutcome searchDetailed(
            String workspaceId,
            String rawKeyword,
            String path,
            String location,
            int maxHits,
            String cursor,
            int maxChars) {
        Objects.requireNonNull(workspaceId, "workspaceId must not be null");
        String keyword = rawKeyword == null ? "" : rawKeyword.trim();
        if (keyword.isEmpty()) {
            throw new IllegalArgumentException("检索关键词不能为空");
        }
        int effectiveMaxHits = maxHits <= 0 ? DEFAULT_MAX_HITS : Math.min(MAX_MAX_HITS, maxHits);
        int effectiveMaxChars = maxChars <= 0
                ? DEFAULT_DOCUMENT_MAX_CHARS
                : Math.max(500, Math.min(6000, maxChars));
        String targetPath = path == null ? "" : path.trim();
        if (targetPath.isEmpty()) {
            return searchGlobal(workspaceId, keyword, effectiveMaxHits);
        }
        return targetedSearch.search(workspaceId, keyword, targetPath,
                location == null ? "" : location.trim(),
                effectiveMaxHits,
                cursor == null ? "" : cursor.trim(),
                effectiveMaxChars);
    }

    private SearchOutcome searchGlobal(String workspaceId, String keyword, int maxHits) {
        List<SearchHit> hits = new ArrayList<>();
        List<String> gaps = new ArrayList<>();
        List<TopicNode> activeNodes = nodeRepository.findActiveByWorkspaceId(workspaceId);
        List<WorkspaceFileService.WorkspaceFileEntry> files = fileService.listFiles(workspaceId, null, false);
        UnresolvedDocs unresolved = classifyUnresolvedDocuments(workspaceId, files);
        GlobalScan scan = new GlobalScan();

        // 1. 有效节点标题优先。
        scanNodes(keyword, activeNodes, maxHits, hits, scan);
        // 2. 文本文件读正文；文档查缓存片段与文件名。
        if (!scan.budgetExhausted) {
            scanFiles(workspaceId, keyword, files, hits, gaps, unresolved.paths(), maxHits, scan);
        }
        if (scan.budgetExhausted) {
            scan.skipped += Math.max(0, files.size() - scan.fileIndex);
        }
        // 3. 有效节点原始对话（SQLite instr 中文短词匹配，严格排除 archived = 1）。
        if (!scan.budgetExhausted) {
            int before = hits.size();
            boolean moreMessages = searchActiveMessages(workspaceId, keyword, maxHits - hits.size(), hits);
            scan.messagesReturned = hits.size() - before;
            if (moreMessages) {
                scan.budgetExhausted = true;
            }
        }

        boolean complete = unresolved.count() == 0 && scan.skipped == 0 && !scan.budgetExhausted;
        appendGlobalGaps(gaps, unresolved, maxHits, scan.budgetExhausted);
        String coverage = "全局（已排除归档节点）已检索: 话题标题 " + scan.titlesScanned + "/" + activeNodes.size()
                + " 个、文本文件 " + scan.textScanned + " 个、已解析文档缓存 " + scan.parsedDocsSearched + " 个、对话消息 "
                + scan.messagesReturned + " 条；未解析文档 " + unresolved.count() + " 个；跳过 " + scan.skipped + " 个";
        return new SearchOutcome(hits, coverage, complete, null, gaps, "", "工作区全局",
                "工作区全局（顺序: 标题→文本/已解析文档缓存→对话；归档已排除）");
    }

    /** 全局检索的计数与进度状态；拆出小步骤后仍保持原有提前结束与跳过计数语义。 */
    private static final class GlobalScan {
        int nodeIndex;
        int fileIndex;
        int titlesScanned;
        int textScanned;
        int parsedDocsSearched;
        int messagesReturned;
        int skipped;
        boolean budgetExhausted;
    }

    private record UnresolvedDocs(int count, List<String> sample, Set<String> paths) {
    }

    /** 先判定哪些文档已有新鲜提取缓存：全局检索只看缓存，不触发解析。 */
    private UnresolvedDocs classifyUnresolvedDocuments(
            String workspaceId, List<WorkspaceFileService.WorkspaceFileEntry> files) {
        int count = 0;
        List<String> sample = new ArrayList<>();
        Set<String> paths = new LinkedHashSet<>();
        for (WorkspaceFileService.WorkspaceFileEntry entry : files) {
            if (entry.editableText()) {
                continue;
            }
            boolean fresh = false;
            if (documentService != null) {
                try {
                    fresh = documentService.hasCachedExtraction(workspaceId, entry.relativePath());
                } catch (RuntimeException ex) {
                    fresh = false;
                }
            }
            if (!fresh) {
                count++;
                paths.add(entry.relativePath());
                if (sample.size() < MAX_UNRESOLVED_PATHS_IN_GAP) {
                    sample.add(entry.relativePath());
                }
            }
        }
        return new UnresolvedDocs(count, List.copyOf(sample), paths);
    }

    private void scanNodes(String keyword, List<TopicNode> activeNodes, int maxHits,
                           List<SearchHit> hits, GlobalScan scan) {
        for (; scan.nodeIndex < activeNodes.size(); scan.nodeIndex++) {
            if (hits.size() >= maxHits) {
                scan.budgetExhausted = true;
                break;
            }
            TopicNode node = activeNodes.get(scan.nodeIndex);
            scan.titlesScanned++;
            if (node.title().contains(keyword)) {
                hits.add(new SearchHit(HitSourceType.NODE_TITLE, node.id(), node.dirRelativePath(),
                        node.title(), node.title()));
            }
        }
    }

    private void scanFiles(String workspaceId, String keyword,
                           List<WorkspaceFileService.WorkspaceFileEntry> files,
                           List<SearchHit> hits, List<String> gaps, Set<String> unresolvedPaths,
                           int maxHits, GlobalScan scan) {
        for (; scan.fileIndex < files.size(); scan.fileIndex++) {
            if (hits.size() >= maxHits) {
                scan.budgetExhausted = true;
                break;
            }
            WorkspaceFileService.WorkspaceFileEntry entry = files.get(scan.fileIndex);
            if (entry.editableText()) {
                scanTextFile(workspaceId, keyword, entry, hits, gaps);
                scan.textScanned++;
                continue;
            }
            int cut = scanDocumentEntry(workspaceId, keyword, entry, hits, gaps, unresolvedPaths, maxHits);
            if (cut == DOC_SCANNED || cut == DOC_BUDGET_CUT) {
                scan.parsedDocsSearched++;
            }
            if (cut == DOC_BUDGET_CUT) {
                scan.budgetExhausted = true;
                break;
            }
        }
    }

    private void appendGlobalGaps(List<String> gaps, UnresolvedDocs unresolved, int maxHits, boolean budgetExhausted) {
        if (unresolved.count() > 0) {
            StringBuilder gap = new StringBuilder("未解析文档 ").append(unresolved.count())
                    .append(" 个：未触发解析，仅匹配文件名、未检索正文；可用 search_workspace(path=...) 定向检索正文: ")
                    .append(String.join("、", unresolved.sample()));
            if (unresolved.count() > unresolved.sample().size()) {
                gap.append(" 等");
            }
            gaps.add(gap.toString());
        }
        if (budgetExhausted) {
            gaps.add("命中或扫描达到本轮上限（maxHits=" + maxHits
                    + "），仍有内容未扫描或未返回；可提高 maxHits 或按 path/location 缩小范围");
        }
    }

    private static final int DOC_SCANNED = 0;
    private static final int DOC_SKIPPED_NOT_DOC = 1;
    private static final int DOC_BUDGET_CUT = 2;

    /**
     * 只在缓存与文件名中检索一个文档条目。返回 DOC_SCANNED 表示已检索缓存（或按文件名匹配），
     * DOC_BUDGET_CUT 表示缓存命中已填满预算且仍有未返回内容。
     */
    private int scanDocumentEntry(
            String workspaceId,
            String keyword,
            WorkspaceFileService.WorkspaceFileEntry entry,
            List<SearchHit> hits,
            List<String> gaps,
            Set<String> unresolvedPaths,
            int maxHits) {
        String rel = entry.relativePath();
        String owner = extractNodeId(rel);
        HitSourceType type = entry.cognitionFile() ? HitSourceType.COGNITION_FILE : HitSourceType.WORKSPACE_FILE;
        boolean fresh = !unresolvedPaths.contains(rel);
        List<DocumentSearchHit> cached = List.of();
        if (fresh && documentService != null) {
            try {
                cached = documentService.searchCached(workspaceId, rel, keyword, maxHits - hits.size());
            } catch (RuntimeException ex) {
                cached = List.of();
                gaps.add("文档缓存检索失败，已跳过: " + rel);
            }
        }
        boolean added = false;
        for (DocumentSearchHit hit : cached) {
            if (hits.size() >= maxHits) {
                return DOC_BUDGET_CUT;
            }
            added = true;
            hits.add(new SearchHit(type, owner, rel,
                    hit.title().isBlank() ? entry.name() : hit.title(), hit.excerpt(), hit.location()));
        }
        if (!added && entry.name().contains(keyword)) {
            hits.add(new SearchHit(type, owner, rel, entry.name(),
                    "仅文件名匹配（文档尚未解析，未检索正文）；可用 search_workspace(path=" + rel
                            + ", keyword=" + keyword + ") 定向检索正文",
                    "name-only"));
        }
        return fresh ? DOC_SCANNED : DOC_SKIPPED_NOT_DOC;
    }

    private void scanTextFile(
            String workspaceId,
            String keyword,
            WorkspaceFileService.WorkspaceFileEntry entry,
            List<SearchHit> hits,
            List<String> gaps) {
        String content;
        try {
            content = fileService.readTextFile(workspaceId, entry.relativePath());
        } catch (RuntimeException ex) {
            gaps.add("文本文件读取失败，已跳过: " + entry.relativePath());
            return;
        }
        int idx = content.indexOf(keyword);
        if (idx >= 0) {
            HitSourceType type = entry.cognitionFile() ? HitSourceType.COGNITION_FILE : HitSourceType.WORKSPACE_FILE;
            hits.add(new SearchHit(type, extractNodeId(entry.relativePath()), entry.relativePath(),
                    entry.name(), extractSnippet(content, idx, keyword.length())));
        }
    }

    /**
     * 查询有效节点对话；remaining 为剩余可返回条数。返回 true 表示仍有更多匹配未返回。
     */
    private boolean searchActiveMessages(String workspaceId, String keyword, int remaining, List<SearchHit> out) {
        int limit = Math.max(0, remaining) + 1;
        String sql = """
                SELECT m.node_id, n.title, m.content
                FROM chat_messages m
                JOIN nodes n ON m.node_id = n.id
                WHERE n.workspace_id = ? AND n.archived = 0 AND instr(m.content, ?) > 0
                ORDER BY m.created_at DESC
                LIMIT ?
                """;
        int before = out.size();
        try (Connection conn = databaseManager.openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, workspaceId);
            stmt.setString(2, keyword);
            stmt.setInt(3, limit);
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    if (out.size() - before >= remaining) {
                        return true;
                    }
                    String content = rs.getString("content");
                    int idx = content.indexOf(keyword);
                    out.add(new SearchHit(
                            HitSourceType.MESSAGE,
                            rs.getString("node_id"),
                            null,
                            rs.getString("title"),
                            extractSnippet(content, Math.max(0, idx), keyword.length())));
                }
            }
        } catch (SQLException ex) {
            throw new SprigException("检索对话记录失败: " + ex.getMessage(), ex);
        }
        return false;
    }

    /** 从规范化相对路径提取节点 ID（供定向检索处理器复用）。 */
    static String extractNodeId(String relativePath) {
        if (relativePath != null && relativePath.startsWith("nodes/")) {
            String[] parts = relativePath.split("/", 3);
            if (parts.length >= 2) {
                return parts[1];
            }
        }
        return null;
    }

    /** 生成命中摘要（供定向检索处理器复用）。 */
    static String extractSnippet(String content, int matchIndex, int matchLen) {
        int start = Math.max(0, matchIndex - 30);
        int end = Math.min(content.length(), matchIndex + matchLen + 60);
        String raw = content.substring(start, end).replace('\n', ' ').trim();
        return (start > 0 ? "..." : "") + raw + (end < content.length() ? "..." : "");
    }
}
