package com.sprig.ui;

import com.sprig.domain.*;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ChatTimelineTest {
    private final ChatTimeline timeline = new ChatTimeline(new MarkdownRenderService()::renderToBodyHtml);
    private final ChatMessage answer = new ChatMessage("answer", "node", "request", MessageRole.ASSISTANT,
            "开头中间结尾", RequestStatus.COMPLETED, null, Instant.now());

    @Test void separatesToolsAtTextAndSuggestionsAndEscapesPreviews() {
        var suggestion = new BranchSuggestion("proposal", "ws", "node", "建议", "", "测试");
        var events = List.of(tool(1, 2), tool(2, 2), tool(3, 4),
                new ChatEvent("answer", 4, 4, null, null, suggestion, "REJECTED"), tool(5, 4));
        String html = timeline.html(List.of(answer), events, "", false);
        assertEquals(3, html.split("class='tools'", -1).length - 1);
        assertTrue(html.contains("已执行 2 次工具调用"));
        assertTrue(html.indexOf("开头") < html.indexOf("工具1"));
        assertTrue(html.indexOf("工具2") < html.indexOf("中间"));
        assertTrue(html.indexOf("中间") < html.indexOf("工具3"));
        assertTrue(html.indexOf("工具3") < html.indexOf("已拒绝"));
        assertTrue(html.indexOf("已拒绝") < html.indexOf("工具5"));
        assertTrue(html.indexOf("工具5") < html.indexOf("结尾"));
        assertFalse(html.contains("data-action='accept'"));
        assertFalse(html.contains("<script>"));
        assertFalse(html.contains("data-action='regenerate'"));
    }

    @Test void keepsRunningAndUnknownResultsVisible() {
        var call = new ChatEvent("answer", 1, 2, "工具", null, null, null);
        var interrupted = new ChatEvent("answer", 2, 2, "工具", null, null, "INTERRUPTED");
        String active = timeline.html(List.of(answer), List.of(call), "", false);
        assertTrue(active.contains("正在调用 工具"));
        assertTrue(active.contains("class='tools' open"));
        String stopped = timeline.html(List.of(answer), List.of(interrupted), "", true);
        assertTrue(stopped.contains("中断，结果未知"));
        assertFalse(stopped.contains("成功"));
        assertFalse(stopped.contains("data-action='branch'"));
    }

    private ChatEvent tool(int seq, int offset) {
        String name = "工具" + seq;
        return new ChatEvent("answer", seq, offset, name,
                new ToolCallSummary(name, "<script>", "结果", true), null, null);
    }
}
