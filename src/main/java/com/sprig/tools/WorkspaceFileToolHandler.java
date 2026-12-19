package com.sprig.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.sprig.application.WorkspaceFileService;
import com.sprig.domain.document.DocumentFormat;

import java.util.List;
import java.util.Objects;

import static com.sprig.tools.ToolArguments.optionalText;
import static com.sprig.tools.ToolArguments.requireText;
import static com.sprig.tools.ToolArguments.validateFields;

/**
 * 工作区通用文本文件工具处理：列出文件（含常用文件边界）、写入文本、删除文本。
 * 二进制/常用文件不可经这些工具写入或删除，须走 {@code mutate_workspace_document} 或界面。
 */
final class WorkspaceFileToolHandler {

    private static final List<String> FIELDS_LIST = List.of("dir");
    private static final List<String> FIELDS_WRITE = List.of("path", "content");
    private static final List<String> FIELDS_DELETE = List.of("path");

    private final WorkspaceFileService fileService;

    WorkspaceFileToolHandler(WorkspaceFileService fileService) {
        this.fileService = Objects.requireNonNull(fileService);
    }

    String listFiles(String workspaceId, JsonNode args) {
        validateFields(args, FIELDS_LIST);
        String dir = optionalText(args, "dir");
        var entries = fileService.listFiles(workspaceId, dir, false);
        if (entries.isEmpty()) {
            return "当前范围下暂无文本文件或常用文件（已排除归档节点）。";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("工作区文件（").append(dir == null || dir.isBlank() ? "全部" : "目录=" + dir.trim())
                .append("；共 ").append(entries.size()).append(" 项；归档节点及其文件已排除）:\n");
        int shown = 0;
        for (var entry : entries) {
            String line = formatListEntry(entry);
            if (sb.length() + line.length() + 80 > ToolArguments.MAX_RESULT_CHARS) {
                break;
            }
            sb.append(line);
            shown++;
        }
        if (shown < entries.size()) {
            sb.append("……其余 ").append(entries.size() - shown)
                    .append(" 项因 6000 字符预算未列出；可用 dir 缩小范围。\n");
        }
        return sb.toString();
    }

    private static String formatListEntry(WorkspaceFileService.WorkspaceFileEntry entry) {
        StringBuilder sb = new StringBuilder("- ").append(entry.relativePath()).append(" | ");
        if (entry.editableText()) {
            sb.append("格式=文本（UTF-8） | 大小=").append(entry.sizeBytes()).append(" bytes")
                    .append(" | 可读=是 | 可写=是 | 边界=支持 UTF-8 文本编辑（write_workspace_file）");
        } else {
            DocumentFormat format = entry.documentFormat().orElse(null);
            if (format == null) {
                sb.append("格式=未知 | 大小=").append(entry.sizeBytes())
                        .append(" bytes | 可读=未知 | 可写=未知 | 边界=未知");
            } else {
                String writable;
                if (!format.writable()) {
                    writable = "否（只读）";
                } else if (format == DocumentFormat.GIF || format == DocumentFormat.BMP
                        || format == DocumentFormat.WEBP) {
                    writable = "受限（不承诺同格式写回）";
                } else {
                    writable = "是";
                }
                sb.append("格式=").append(format.label())
                        .append(" | 大小=").append(entry.sizeBytes()).append(" bytes")
                        .append(" | 可读=是 | 可写=").append(writable)
                        .append(" | 边界=").append(format.writeBoundary())
                        .append(" | 视觉识别=").append(format.visual() ? "支持（需用户许可）" : "不支持");
            }
        }
        if (entry.cognitionFile()) {
            sb.append(" | 认知文件");
        }
        sb.append('\n');
        return sb.toString();
    }

    String writeFile(String workspaceId, JsonNode args) {
        validateFields(args, FIELDS_WRITE);
        String path = requireText(args, "path");
        String content = requireText(args, "content");
        if (WorkspaceFileService.isDocumentFile(path)) {
            throw new IllegalArgumentException("write_workspace_file 仅允许文本文件；常用/二进制文档请使用 "
                    + "mutate_workspace_document 在格式校验下修改: " + path);
        }
        if (!WorkspaceFileService.isSupportedTextFile(path)) {
            throw new IllegalArgumentException("write_workspace_file 仅允许文本文件，不支持该扩展名: " + path);
        }
        var entry = fileService.writeTextFile(workspaceId, path, content, null);
        return "已写入文件: " + entry.relativePath() + " (" + entry.sizeBytes() + " bytes)";
    }

    String deleteFile(String workspaceId, JsonNode args) {
        validateFields(args, FIELDS_DELETE);
        String path = requireText(args, "path");
        if (WorkspaceFileService.isDocumentFile(path)) {
            throw new IllegalArgumentException("二进制/常用文件不能通过通用文本删除工具绕过保护；"
                    + "delete_workspace_file 仅允许删除普通文本文件: " + path);
        }
        fileService.deleteTextFile(workspaceId, path);
        return "已删除文件: " + path;
    }
}
