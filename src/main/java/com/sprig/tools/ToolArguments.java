package com.sprig.tools;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Iterator;
import java.util.List;

/**
 * Agent 工具共享参数辅助：JSON 解析、未知/缺失/类型校验、结果长度控制与列表渲染。
 * 各工具的允许字段与必填约束由对应处理器与 {@link ToolSpecifications} 同步声明。
 */
final class ToolArguments {

    static final ObjectMapper MAPPER = new ObjectMapper();
    static final int MAX_RESULT_CHARS = 6000;

    private ToolArguments() {
    }

    static JsonNode parse(String argumentsJson) {
        if (argumentsJson == null || argumentsJson.isBlank()) {
            return MAPPER.createObjectNode();
        }
        try {
            JsonNode args = MAPPER.readTree(argumentsJson);
            if (args == null || !args.isObject()) {
                throw new IllegalArgumentException("工具参数必须是 JSON 对象");
            }
            return args;
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("工具参数不是合法 JSON: " + ex.getOriginalMessage());
        }
    }

    static void validateFields(JsonNode args, List<String> allowed) {
        Iterator<String> names = args.fieldNames();
        while (names.hasNext()) {
            String name = names.next();
            if (!allowed.contains(name)) {
                throw new IllegalArgumentException("未知参数: " + name + "（支持: " + String.join(", ", allowed) + "）");
            }
        }
    }

    static String requireText(JsonNode args, String field) {
        JsonNode node = args.get(field);
        if (node == null || node.isNull()) {
            throw new IllegalArgumentException("缺少必填参数: " + field);
        }
        if (!node.isTextual()) {
            throw new IllegalArgumentException("参数 " + field + " 必须是字符串");
        }
        String value = node.asText();
        if (value.isBlank()) {
            throw new IllegalArgumentException("缺少必填参数: " + field);
        }
        return value;
    }

    static String optionalText(JsonNode args, String field) {
        JsonNode node = args.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw new IllegalArgumentException("参数 " + field + " 必须是字符串");
        }
        return node.asText();
    }

    static Integer optionalInt(JsonNode args, String field) {
        JsonNode node = args.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isIntegralNumber() || !node.canConvertToInt()) {
            throw new IllegalArgumentException("参数 " + field + " 必须是整数");
        }
        return node.intValue();
    }

    static Boolean optionalBoolean(JsonNode args, String field) {
        JsonNode node = args.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isBoolean()) {
            throw new IllegalArgumentException("参数 " + field + " 必须是布尔值");
        }
        return node.booleanValue();
    }

    static String trimmedOrEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    static String shorten(String text, int maxChars) {
        if (text == null) {
            return "";
        }
        String oneLine = text.replace('\n', ' ').replace('\r', ' ');
        if (oneLine.length() <= maxChars) {
            return oneLine;
        }
        if (maxChars <= 1) {
            return "…";
        }
        return oneLine.substring(0, maxChars - 1) + "…";
    }

    static String renderItems(List<String> items, int maxItems, int maxCharsPerItem) {
        if (items == null || items.isEmpty()) {
            return "无";
        }
        StringBuilder sb = new StringBuilder();
        int shown = Math.min(items.size(), maxItems);
        for (int i = 0; i < shown; i++) {
            if (i > 0) {
                sb.append("；");
            }
            sb.append(shorten(items.get(i), maxCharsPerItem));
        }
        if (items.size() > shown) {
            sb.append("；…（其余 ").append(items.size() - shown).append(" 项未展示）");
        }
        return sb.toString();
    }

    /** 截断普通结果并保证最终字符串（含提示）不超过 6000 字符。 */
    static String truncate(String text) {
        if (text == null) {
            return "";
        }
        if (text.length() <= MAX_RESULT_CHARS) {
            return text;
        }
        String suffix = "\n...[已截断，原文共 " + text.length() + " 字符]";
        int cut = Math.max(0, MAX_RESULT_CHARS - suffix.length());
        return text.substring(0, cut) + suffix;
    }
}
