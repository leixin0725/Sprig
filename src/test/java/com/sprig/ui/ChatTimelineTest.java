package com.sprig.ui;

import com.sprig.application.SourceReferenceService.SourceView;
import com.sprig.domain.*;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ChatTimelineTest {
    private final ChatTimeline timeline = new ChatTimeline(new MarkdownRenderService()::renderToBodyHtml);
    private final ChatMessage answer = new ChatMessage("answer", "node", "request", MessageRole.ASSISTANT,
            "开头中间结尾", RequestStatus.COMPLETED, null, Instant.now());
    private final ChatMessage question = new ChatMessage("question", "node", "request", MessageRole.USER,
            "请分析附件", RequestStatus.COMPLETED, null, Instant.now());

    @Test void showsEscapedTruncationReason() {
        var truncated = new ChatMessage("answer", "node", "request", MessageRole.ASSISTANT,
                "", RequestStatus.TRUNCATED, "已达到工具调用上限（8 轮）<script>", Instant.now());
        String html = timeline.html(List.of(truncated), List.of(), "", false);
        assertTrue(html.contains("回复已截断 · 已达到工具调用上限（8 轮）&lt;script&gt;"));
    }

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

    @Test
    void rendersSourceChipsUnderMatchingUserMessageAndKeepsLegacyOverload() {
        var fresh = source("question", "files/实验.xlsx", "实验.xlsx", "数据!A1:D11",
                "销售额与增长率", SourceStatus.FRESH, true);
        String html = timeline.html(List.of(question, answer), List.of(), "", false, List.of(fresh));
        assertTrue(html.contains("class='sources'"));
        assertTrue(html.contains("<span class='source-label'>实验.xlsx · 数据!A1:D11</span>"));
        assertTrue(html.contains("data-action='open-source'"));
        assertTrue(html.contains("data-id='files/实验.xlsx\n实验.xlsx · 数据!A1:D11'"));
        assertTrue(html.contains("data-action='copy-location'"));
        assertFalse(html.contains("source-badge"));
        int sources = html.indexOf("class='sources'");
        int userEnd = html.indexOf("</article>");
        assertTrue(html.indexOf("请分析附件") < sources);
        assertTrue(sources < html.indexOf("class='actions'", sources));
        assertTrue(html.indexOf("class='actions'", sources) < userEnd);
        assertTrue(html.indexOf("开头") > userEnd, "来源区不得写入助手正文");
        String legacy = timeline.html(List.of(question, answer), List.of(), "", false);
        assertFalse(legacy.contains("class='sources'"));
        assertFalse(legacy.contains("open-source"));
        String other = timeline.html(List.of(question), List.of(), "", false, List.of(
                source("another-message", "files/实验.xlsx", "实验.xlsx", "数据!A1:D11",
                        "销售额与增长率", SourceStatus.FRESH, true)));
        assertFalse(other.contains("class='sources'"));
    }

    @Test
    void marksStaleAndMissingSourcesAndKeepsMissingUnopenable() {
        var stale = source("question", "files/实验.xlsx", "实验.xlsx", "数据!A1:D11",
                "销售额与增长率", SourceStatus.STALE, true);
        String staleHtml = timeline.html(List.of(question), List.of(), "", false, List.of(stale));
        assertTrue(staleHtml.contains("source-chip stale"));
        assertTrue(staleHtml.contains("<span class='source-badge'>版本已变化</span>"));
        assertTrue(staleHtml.contains("data-action='open-source'"));
        var missing = source("question", "files/实验.xlsx", "实验.xlsx", "数据!A1:D11",
                "销售额与增长率", SourceStatus.MISSING, false);
        String missingHtml = timeline.html(List.of(question), List.of(), "", false, List.of(missing));
        assertTrue(missingHtml.contains("source-chip missing"));
        assertTrue(missingHtml.contains("<span class='source-badge'>不可用</span>"));
        assertTrue(missingHtml.contains("aria-disabled='true'"));
        assertFalse(missingHtml.contains("data-action='open-source'"));
        assertTrue(missingHtml.contains("data-action='copy-location'"));
        var old = source("question", "files/旧稿.md", "旧稿.md", "", "", SourceStatus.UNKNOWN, true);
        String unknownHtml = timeline.html(List.of(question), List.of(), "", false, List.of(old));
        assertTrue(unknownHtml.contains("data-action='open-source'"));
        assertFalse(unknownHtml.contains("source-badge"));
    }

    @Test
    void escapesSourceTextAttributesAndExcerpts() {
        String name = "a'b<x>&\"q\".xlsx";
        String path = "files/" + name;
        var tricky = source("question", path, name, "数据!A1",
                "摘录 <script>alert('x')</script> & 后续", SourceStatus.STALE, true);
        String html = timeline.html(List.of(question), List.of(), "", false, List.of(tricky));
        assertFalse(html.contains("<script>"));
        assertTrue(html.contains("&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt;"));
        String escapedName = "a&#39;b&lt;x&gt;&amp;&quot;q&quot;.xlsx";
        assertTrue(html.contains("data-id='files/" + escapedName + "\n" + escapedName + " · 数据!A1'"));
        assertTrue(html.contains("<span class='source-label'>" + escapedName + " · 数据!A1</span>"));
        assertTrue(html.contains("title='files/" + escapedName + "\n位置：数据!A1\n格式：Excel 工作簿 (XLSX)"));
    }

    private static SourceView source(String messageId, String path, String name, String location, String excerpt,
                                     SourceStatus status, boolean openable) {
        return new SourceView(messageId, path, name, location, excerpt, "Excel 工作簿 (XLSX)", false, status, openable);
    }
}
