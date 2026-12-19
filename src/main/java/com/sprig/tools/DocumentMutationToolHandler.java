package com.sprig.tools;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.sprig.application.DocumentService;
import com.sprig.domain.document.BackupMode;
import com.sprig.domain.document.DocumentMutationRequest;
import com.sprig.domain.document.DocumentMutationResult;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.sprig.tools.ToolArguments.optionalBoolean;
import static com.sprig.tools.ToolArguments.optionalText;
import static com.sprig.tools.ToolArguments.requireText;
import static com.sprig.tools.ToolArguments.shorten;
import static com.sprig.tools.ToolArguments.validateFields;

/**
 * {@code mutate_workspace_document} 处理：双端校验参数、映射为 {@link DocumentMutationRequest}、
 * 调用 {@link DocumentService#mutate} 并把结果压缩为不超过 6000 字符的结构化中文报告。
 * 版本冲突、缺失版本/旧值、只读与适配器校验错误原样透传，不吞异常。
 */
final class DocumentMutationToolHandler {

    private static final List<String> FIELDS_MUTATE = List.of(
            "path", "operation", "expectedVersion", "location", "expectedOldValue", "newValue",
            "values", "pages", "rowValues", "sourcePaths", "targetPath", "backupMode", "overwrite");

    private final DocumentService documentService;

    DocumentMutationToolHandler(DocumentService documentService) {
        this.documentService = documentService;
    }

    String mutate(String workspaceId, JsonNode args) {
        validateFields(args, FIELDS_MUTATE);
        String path = requireText(args, "path");
        String rawOperation = requireText(args, "operation");
        String operation = rawOperation.trim().toLowerCase(Locale.ROOT);
        if (!ToolSpecifications.MUTATION_OPERATION_SET.contains(operation)) {
            throw new IllegalArgumentException("不支持的文档变更操作 operation: " + rawOperation
                    + "（可选: " + String.join("/", ToolSpecifications.MUTATION_OPERATIONS) + "）");
        }
        String expectedVersion = optionalText(args, "expectedVersion");
        String location = optionalText(args, "location");
        String expectedOldValue = optionalText(args, "expectedOldValue");
        String newValue = optionalText(args, "newValue");
        Map<String, String> values = parseValues(args.get("values"));
        List<String> pages = parseStringArray(args, "pages");
        List<String> rowValues = parseStringArray(args, "rowValues");
        List<String> sourcePaths = parseStringArray(args, "sourcePaths");
        String targetPath = optionalText(args, "targetPath");
        String backupModeRaw = optionalText(args, "backupMode");
        BackupMode backupMode = BackupMode.parse(backupModeRaw);
        Boolean overwriteArg = optionalBoolean(args, "overwrite");
        boolean overwrite = overwriteArg != null && overwriteArg;

        DocumentService documents = requireDocuments();
        DocumentMutationRequest request = new DocumentMutationRequest(
                path,
                operation,
                expectedVersion == null ? "" : expectedVersion,
                location == null ? "" : location,
                expectedOldValue,
                newValue,
                values,
                pages,
                sourcePaths,
                rowValues,
                targetPath == null ? "" : targetPath,
                backupMode,
                overwrite);
        DocumentMutationResult result = documents.mutate(workspaceId, request);
        return renderMutationResult(path, result, overwrite);
    }

    private static Map<String, String> parseValues(JsonNode node) {
        if (node == null || node.isNull()) {
            return Map.of();
        }
        if (!node.isObject()) {
            throw new IllegalArgumentException("参数 values 必须是 JSON 对象（键为字段/参数名，值可为标量、对象或数组）");
        }
        Map<String, String> values = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            JsonNode value = entry.getValue();
            String text;
            if (value == null || value.isNull()) {
                text = "";
            } else if (value.isTextual() || value.isNumber() || value.isBoolean()) {
                text = value.asText();
            } else if (value.isObject() || value.isArray()) {
                try {
                    text = ToolArguments.MAPPER.writeValueAsString(value);
                } catch (JsonProcessingException ex) {
                    throw new IllegalArgumentException("参数 values." + entry.getKey() + " 无法序列化为 JSON: "
                            + ex.getOriginalMessage());
                }
            } else {
                text = value.asText();
            }
            values.put(entry.getKey(), text);
        }
        return values;
    }

    private static List<String> parseStringArray(JsonNode args, String field) {
        JsonNode node = args.get(field);
        if (node == null || node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            throw new IllegalArgumentException("参数 " + field + " 必须是字符串数组");
        }
        List<String> values = new ArrayList<>();
        for (int i = 0; i < node.size(); i++) {
            JsonNode item = node.get(i);
            if (item == null || !item.isTextual()) {
                throw new IllegalArgumentException("参数 " + field + "[" + i + "] 必须是字符串");
            }
            values.add(item.asText());
        }
        return values;
    }

    private static String renderMutationResult(String requestedPath, DocumentMutationResult result, boolean overwrite) {
        int totalInvariants = result.invariants().size();
        int totalWarnings = result.warnings().size();
        int maxInvariants = totalInvariants;
        int maxWarnings = totalWarnings;
        int itemChars = 320;
        String text = buildMutationResult(requestedPath, result, overwrite, maxInvariants, maxWarnings, itemChars);
        int guard = 0;
        while (text.length() > ToolArguments.MAX_RESULT_CHARS && guard++ < 14) {
            if (itemChars > 100) {
                itemChars = Math.max(100, itemChars / 2);
            } else if (maxInvariants > 2) {
                maxInvariants = Math.max(2, maxInvariants / 2);
            } else if (maxWarnings > 2) {
                maxWarnings = Math.max(2, maxWarnings / 2);
            } else if (maxInvariants > 0) {
                maxInvariants--;
            } else if (maxWarnings > 0) {
                maxWarnings--;
            } else {
                break;
            }
            text = buildMutationResult(requestedPath, result, overwrite, maxInvariants, maxWarnings, itemChars);
        }
        if (text.length() > ToolArguments.MAX_RESULT_CHARS) {
            text = buildMutationResult(requestedPath, result, overwrite, 0, 0, 80);
        }
        return text;
    }

    private static String buildMutationResult(
            String requestedPath, DocumentMutationResult result, boolean overwrite,
            int maxInvariants, int maxWarnings, int itemChars) {
        StringBuilder sb = new StringBuilder();
        sb.append("已完成: ").append(shorten(result.summary().isBlank() ? "（适配器未提供文字摘要）" : result.summary(), 1000))
                .append('\n');
        sb.append("操作: ").append(result.operation());
        if (result.created()) {
            sb.append(" | 类型: 新建（新文件）");
        } else if (result.savedAs()) {
            sb.append(" | 类型: 另存（原文件保留: ").append(shorten(requestedPath, 200)).append("）");
        } else {
            sb.append(" | 类型: 原地修改");
        }
        if (overwrite) {
            sb.append(" | overwrite=true");
        }
        sb.append('\n');
        sb.append("文件: ").append(shorten(result.path(), 300))
                .append(" | 格式: ").append(result.format().label()).append('\n');
        String oldVersion = result.previousVersion() == null ? "无" : result.previousVersion().shortHash();
        String newVersion = result.version().sha256();
        sb.append("版本: ").append(oldVersion).append(" → ").append(newVersion).append('\n');
        sb.append("后续修改请使用新 expectedVersion=").append(newVersion)
                .append("（完整 sha256；旧版本已失效）\n");
        sb.append("备份路径: ").append(result.backupPath() == null ? "未创建备份" : shorten(result.backupPath(), 300))
                .append('\n');
        sb.append(renderMutationItems("不变量核对", result.invariants(), maxInvariants, itemChars));
        sb.append(renderMutationItems("warnings", result.warnings(), maxWarnings, itemChars));
        sb.append("其余未涉及内容请以不变量核对为准；复杂排版仍需人工复核\n");
        return sb.toString();
    }

    private static String renderMutationItems(String title, List<String> items, int maxItems, int itemChars) {
        StringBuilder sb = new StringBuilder(title).append(":\n");
        if (items.isEmpty()) {
            sb.append("- （无）\n");
            return sb.toString();
        }
        int shown = Math.min(items.size(), Math.max(0, maxItems));
        for (int i = 0; i < shown; i++) {
            sb.append("- ").append(shorten(items.get(i), itemChars)).append('\n');
        }
        if (shown < items.size()) {
            sb.append("- …其余 ").append(items.size() - shown)
                    .append(" 项因 6000 字符预算未逐项展示；请重新读取文件核对\n");
        }
        return sb.toString();
    }

    private DocumentService requireDocuments() {
        if (documentService == null) {
            throw new IllegalStateException("文档服务尚未装配，无法处理常用文件；请检查应用装配"
                    + "（WorkspaceSearchService 或 AgentToolRegistry 需注入 DocumentService）");
        }
        return documentService;
    }
}
