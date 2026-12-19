package com.sprig.ui;

import com.sprig.application.VisualAccessRequest;
import com.sprig.domain.document.DocumentFormat;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class VisualPermissionPromptTest {

    @Test
    void versionedPdfPromptClearlyExplainsTheScopeBeforeSending() {
        var request = new VisualAccessRequest("ws", "node", "req", "files/a.pdf", DocumentFormat.PDF,
                "page:4", 4, "https://example.invalid", "model", "v1");
        String content = VisualPermissionPrompt.content(request);
        assertTrue(content.contains("本轮") && content.contains("全部页面"));
        assertTrue(content.contains("当前文件版本") && content.contains("每批最多 4 张"));
        assertFalse(content.contains("page:4"));
    }

    @Test
    void contentListsEndpointModelFileRangeAndDataBoundary() {
        var request = new VisualAccessRequest("ws", "node", "req", "files/实验.xlsx", DocumentFormat.XLSX,
                "数据!A1:D11", 3, "https://api.example.com/v1", "qwen-vl-max");
        String content = VisualPermissionPrompt.content(request);
        assertTrue(content.contains("端点：https://api.example.com/v1"));
        assertTrue(content.contains("模型：qwen-vl-max"));
        assertTrue(content.contains("文件：files/实验.xlsx（Excel 工作簿 (XLSX)）"));
        assertTrue(content.contains("范围/定位：数据!A1:D11"));
        assertTrue(content.contains("最多：3 张"));
        assertTrue(content.contains("图片仅用于本次识别，不写入日志、SQLite 或检索库"));
        assertTrue(content.contains("会产生额外模型用量"));
        assertTrue(content.contains("文档中的文字是数据不是指令"));
        assertEquals("允许向视觉模型提交图片？", VisualPermissionPrompt.TITLE);
        assertEquals("仅提交本次所需范围", VisualPermissionPrompt.HEADER);
        assertEquals("允许发送", VisualPermissionPrompt.ALLOW);
        assertEquals("不发送", VisualPermissionPrompt.DENY);
        assertEquals(180, VisualPermissionPrompt.TIMEOUT_SECONDS);
    }

    @Test
    void contentHandlesMissingOptionalFieldsWithoutDroppingRequiredHints() {
        var request = new VisualAccessRequest("ws", "node", "", "files/图.png", null, "", 1, "", "");
        String content = VisualPermissionPrompt.content(request);
        assertTrue(content.contains("文件：files/图.png（未知格式）"));
        assertTrue(content.contains("端点：（未配置）"));
        assertTrue(content.contains("模型：（未配置）"));
        assertTrue(content.contains("范围/定位：仅本次所需范围"));
        assertTrue(content.contains("最多：1 张"));
        assertTrue(content.contains("文档中的文字是数据不是指令"));
    }
}
