package com.sprig.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.sprig.application.WorkspaceFileService;
import com.sprig.application.WorkspaceSearchService;
import com.sprig.application.WorkspaceSearchService.SearchOutcome;

import java.util.List;
import java.util.Objects;

import static com.sprig.tools.ToolArguments.optionalInt;
import static com.sprig.tools.ToolArguments.optionalText;
import static com.sprig.tools.ToolArguments.renderItems;
import static com.sprig.tools.ToolArguments.requireText;
import static com.sprig.tools.ToolArguments.shorten;
import static com.sprig.tools.ToolArguments.trimmedOrEmpty;
import static com.sprig.tools.ToolArguments.validateFields;

/**
 * {@code search_workspace} 处理与结果渲染：输出每条命中的来源/位置/摘要，
 * 末尾明确覆盖范围、完整性与缺口；续读时原样给出 cursor，并声明本轮尚未查完。
 */
final class WorkspaceSearchToolHandler {

    private static final List<String> FIELDS_SEARCH = List.of("keyword", "maxHits", "path", "location", "cursor");
    private static final int SEARCH_DOCUMENT_BUDGET = 3600;

    private final WorkspaceSearchService searchService;

    WorkspaceSearchToolHandler(WorkspaceSearchService searchService) {
        this.searchService = Objects.requireNonNull(searchService);
    }

    String search(String workspaceId, JsonNode args) {
        validateFields(args, FIELDS_SEARCH);
        String keyword = requireText(args, "keyword");
        Integer maxHitsArg = optionalInt(args, "maxHits");
        int maxHits = maxHitsArg == null ? 8 : maxHitsArg;
        if (maxHits < 1 || maxHits > 20) {
            throw new IllegalArgumentException("maxHits 必须在 1..20 之间: " + maxHits);
        }
        String path = trimmedOrEmpty(optionalText(args, "path"));
        String location = trimmedOrEmpty(optionalText(args, "location"));
        String cursor = trimmedOrEmpty(optionalText(args, "cursor"));
        boolean targeted = !path.isEmpty();
        if (!targeted && (!location.isEmpty() || !cursor.isEmpty())) {
            throw new IllegalArgumentException("location/cursor 仅用于指定 path 的定向检索；全局检索请只提供 keyword 与 maxHits");
        }
        boolean targetIsDocument = targeted && WorkspaceFileService.isDocumentFile(path);
        int docBudget = SEARCH_DOCUMENT_BUDGET;
        SearchOutcome outcome;
        String rendered;
        int retries = 0;
        while (true) {
            outcome = searchService.searchDetailed(workspaceId, keyword, targeted ? path : null,
                    targeted ? location : "", maxHits, targeted ? cursor : "", docBudget);
            rendered = renderSearchOutcome(keyword, targeted ? path : null, location, cursor, outcome, 0, false);
            if (rendered.length() <= ToolArguments.MAX_RESULT_CHARS
                    || !targetIsDocument || docBudget <= 500 || retries >= 2) {
                break;
            }
            int overflow = rendered.length() - ToolArguments.MAX_RESULT_CHARS;
            int nextBudget = Math.max(500, docBudget - overflow - 120);
            if (nextBudget >= docBudget) {
                break;
            }
            docBudget = nextBudget;
            retries++;
        }
        if (rendered.length() > ToolArguments.MAX_RESULT_CHARS) {
            rendered = fitSearchRendering(keyword, targeted ? path : null, location, cursor, outcome);
        }
        if (rendered.length() > ToolArguments.MAX_RESULT_CHARS) {
            throw new IllegalArgumentException("检索结果超过 6000 字符预算且无法在不丢失命中与续读语义的前提下压缩；"
                    + "请降低 maxHits 或使用 path/location 缩小范围");
        }
        return rendered;
    }

    private static String fitSearchRendering(
            String keyword, String targetPath, String location, String cursor, SearchOutcome outcome) {
        int[] limits = {400, 240, 160, 100, 60, 40, 24, 16, 10};
        String best = "";
        for (int limit : limits) {
            String candidate = renderSearchOutcome(keyword, targetPath, location, cursor, outcome, limit, true);
            best = candidate;
            if (candidate.length() <= ToolArguments.MAX_RESULT_CHARS) {
                return candidate;
            }
        }
        return best;
    }

    /**
     * 渲染检索结果。snippetLimit=0 表示不缩短片段摘要；压缩模式只缩短摘要/缺口展示，
     * 命中位置、覆盖范围与续读 cursor 始终保留原值，不会丢掉任何命中。
     */
    private static String renderSearchOutcome(
            String keyword, String targetPath, String location, String cursor,
            SearchOutcome outcome, int snippetLimit, boolean compact) {
        boolean targeted = targetPath != null && !targetPath.isBlank();
        boolean hasContinuation = outcome.continuation() != null;
        boolean complete = outcome.complete() && !hasContinuation;
        StringBuilder sb = new StringBuilder();
        sb.append("检索关键词: 「").append(keyword).append("」\n");
        if (targeted) {
            sb.append("检索范围: 定向 path=").append(targetPath)
                    .append(" | 格式=").append(outcome.formatLabel().isBlank() ? "未知" : outcome.formatLabel())
                    .append(" | version=").append(outcome.version().isBlank() ? "（未提供）" : outcome.version());
            if (!location.isEmpty()) {
                sb.append(" | 请求 location=").append(shorten(location, compact ? 80 : 160));
            }
            if (!cursor.isEmpty()) {
                sb.append(" | 请求 cursor=").append(shorten(cursor, 100));
            }
            if (!outcome.searchedRange().isBlank()) {
                sb.append(" | 已查范围=").append(shorten(outcome.searchedRange(), compact ? 160 : 300));
            }
            sb.append('\n');
        } else {
            sb.append("检索范围: 工作区全局（顺序: 话题标题 → 文本文件/已解析文档缓存 → 对话消息；已排除归档节点）\n");
        }

        List<WorkspaceSearchService.SearchHit> hits = outcome.hits();
        boolean snippetShortened = false;
        if (hits.isEmpty()) {
            String coverage = outcome.coverage().isBlank() ? "未报告" : outcome.coverage();
            sb.append("在已查范围（").append(coverage).append("）内未找到关键词「").append(keyword).append("」");
            if (complete) {
                sb.append("；本轮已查范围已查完，未发现匹配。\n");
            } else {
                sb.append("，但本轮尚未查完，不能断言全文没有；请根据下方缺口或续读继续核对。\n");
            }
        } else {
            sb.append("命中 ").append(hits.size()).append(" 条:\n");
            for (int i = 0; i < hits.size(); i++) {
                WorkspaceSearchService.SearchHit hit = hits.get(i);
                String snippet = hit.snippet() == null ? "" : hit.snippet().replace('\n', ' ').replace('\r', ' ');
                if (snippetLimit > 0 && snippet.length() > snippetLimit) {
                    snippet = snippet.substring(0, snippetLimit) + "…";
                    snippetShortened = true;
                }
                sb.append(i + 1).append(". sourceType=").append(hit.sourceType())
                        .append("（").append(sourceTypeLabel(hit.sourceType())).append("）");
                if (hit.nodeId() != null) {
                    sb.append(" | nodeId=").append(hit.nodeId());
                }
                sb.append(" | relativePath=").append(hit.relativePath() == null ? "-" : hit.relativePath())
                        .append(" | location=").append(hit.location() == null || hit.location().isBlank() ? "-" : hit.location())
                        .append(" | title=").append(shorten(hit.title(), compact ? 80 : 160))
                        .append(" | snippet=").append(snippet.isBlank() ? "（无摘要）" : snippet.replace("|", "｜"))
                        .append('\n');
            }
        }
        if (snippetShortened) {
            sb.append("说明: 部分片段摘要因 6000 字符预算已缩短；命中位置、覆盖范围与续读 cursor 保持原样，"
                    + "可按 location 用 read_workspace_file 读取正文。\n");
        }
        String coverage = outcome.coverage().isBlank() ? "未报告" : outcome.coverage();
        sb.append("覆盖范围: ").append(shorten(coverage, compact ? 320 : 1200)).append('\n');
        sb.append("完整性: ").append(complete ? "完整" : "不完整").append('\n');
        String gaps = outcome.gaps().isEmpty()
                ? (complete ? "无" : "未提供具体缺口")
                : renderItems(outcome.gaps(), compact ? 4 : 8, compact ? 120 : 180);
        sb.append("缺口: ").append(gaps).append('\n');
        if (hasContinuation) {
            String range = outcome.searchedRange().isBlank() ? coverage : outcome.searchedRange();
            sb.append("续读: 本轮仅查了 ").append(shorten(range, compact ? 150 : 240))
                    .append("，尚未查完，不能断言全文没有；请原样回传 cursor=").append(outcome.continuation())
                    .append(" 继续：search_workspace(path=").append(targetPath == null ? "" : targetPath)
                    .append(", keyword=").append(keyword);
            if (!location.isEmpty()) {
                sb.append(", location=").append(location);
            }
            sb.append(", cursor=").append(outcome.continuation()).append(")\n");
        } else if (!complete) {
            sb.append("说明: 本轮覆盖范围不完整且没有续读 cursor；命中或未命中都不代表全文已核对，"
                    + "请缩小范围或用 read_workspace_file 继续读取。\n");
        }
        return sb.toString();
    }

    private static String sourceTypeLabel(WorkspaceSearchService.HitSourceType type) {
        return switch (type) {
            case NODE_TITLE -> "话题标题";
            case MESSAGE -> "对话消息";
            case COGNITION_FILE -> "节点认知文件";
            case WORKSPACE_FILE -> "工作区文件";
        };
    }
}
