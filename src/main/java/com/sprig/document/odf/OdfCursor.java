package com.sprig.document.odf;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sprig.application.SprigException;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/** 适配器私有续读游标：JSON 字段经 Base64URL 编码，外部只需原样回传。 */
final class OdfCursor {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private OdfCursor() {
    }

    static String encode(String prefix, Object... keyValues) {
        if (keyValues.length % 2 != 0) {
            throw new IllegalArgumentException("游标字段必须成对出现");
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            fields.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        try {
            byte[] json = MAPPER.writeValueAsBytes(fields);
            return prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(json);
        } catch (Exception ex) {
            throw new IllegalStateException("无法生成续读游标", ex);
        }
    }

    static JsonNode decode(String prefix, String cursor, String what) {
        if (cursor == null || !cursor.startsWith(prefix)) {
            throw new SprigException(what + "续读游标无效或已损坏，请重新发起读取");
        }
        try {
            byte[] json = Base64.getUrlDecoder().decode(cursor.substring(prefix.length()).getBytes(StandardCharsets.US_ASCII));
            JsonNode node = MAPPER.readTree(json);
            if (node == null || !node.isObject()) {
                throw new SprigException(what + "续读游标无效或已损坏，请重新发起读取");
            }
            return node;
        } catch (SprigException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new SprigException(what + "续读游标无效或已损坏，请重新发起读取", ex);
        }
    }

    static int intField(JsonNode node, String field, String what) {
        JsonNode value = node.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 0) {
            throw new SprigException(what + "续读游标字段缺失或非法，请重新发起读取");
        }
        return value.intValue();
    }

    static String textField(JsonNode node, String field, String what) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual()) {
            throw new SprigException(what + "续读游标字段缺失或非法，请重新发起读取");
        }
        return value.textValue();
    }
}
