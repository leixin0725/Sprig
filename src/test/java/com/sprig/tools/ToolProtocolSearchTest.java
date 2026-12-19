package com.sprig.tools;

import com.sprig.domain.document.DocumentReadRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ToolProtocolSearchTest {

    @TempDir
    Path tempDir;

    private static final String KEYWORD = "蓝鲸";

    @Test
    void globalSearchRendersHitsCoverageCompletenessAndUnresolvedGaps() {
        ToolTestFixture fixture = ToolTestFixture.create(tempDir, "search-global");
        fixture.writeFile("files/a-guide.md", "蓝鲸 计划正文");
        fixture.writeFile("files/report.pdf", "蓝鲸 第一页内容\f蓝鲸 第二页内容");
        fixture.sendUserMessage(fixture.root.id(), "对话里也提到 蓝鲸");
        // 让 report.pdf 进入提取缓存（全局检索只查缓存，不主动解析）
        fixture.documents.read(fixture.workspaceId(), "files/report.pdf", DocumentReadRequest.overview(4800));

        var result = fixture.execute("search_workspace", "{\"keyword\":\"蓝鲸\"}");
        assertTrue(result.success(), result.text());
        assertTrue(result.text().length() <= 6000);
        String text = result.text();
        assertTrue(text.contains("检索关键词: 「蓝鲸」"), text);
        assertTrue(text.contains("工作区全局"), text);
        assertTrue(text.contains("sourceType=WORKSPACE_FILE（工作区文件）"), text);
        assertTrue(text.contains("relativePath=files/a-guide.md"), text);
        assertTrue(text.contains("location=-"), text);
        assertTrue(text.contains("location=page:1"), text);
        assertTrue(text.contains("location=page:2"), text);
        assertTrue(text.contains("title=a-guide.md"), text);
        // 提取缓存中的片段以 location 作为 title（DocumentExtractionCache 的既有行为）
        assertTrue(text.contains("title=page:1"), text);
        assertTrue(text.contains("snippet="), text);
        assertTrue(text.contains("sourceType=MESSAGE（对话消息）"), text);
        assertTrue(text.contains("title=主话题"), text);
        assertTrue(text.contains("覆盖范围: "), text);
        assertTrue(text.contains("完整性: 完整"), text);
        assertTrue(text.contains("缺口: 无"), text);
        assertFalse(text.contains("尚未查完"), text);
        assertTrue(fixture.engine.searchRequests.isEmpty(), "全局检索不应解析文档");

        // 加入未解析文档与文件名匹配：完整性转不完整，缺口说明未解析范围
        fixture.writeFile("files/raw.pdf", "蓝鲸 未解析正文");
        fixture.writeFile("files/蓝鲸手稿.pdf", "蓝鲸 手稿正文");
        var incomplete = fixture.execute("search_workspace", "{\"keyword\":\"蓝鲸\"}");
        assertTrue(incomplete.success(), incomplete.text());
        String second = incomplete.text();
        assertTrue(second.length() <= 6000);
        assertTrue(second.contains("relativePath=files/蓝鲸手稿.pdf"), second);
        assertTrue(second.contains("location=name-only"), second);
        assertTrue(second.contains("仅文件名匹配"), second);
        assertTrue(second.contains("尚未解析"), second);
        assertTrue(second.contains("完整性: 不完整"), second);
        assertTrue(second.contains("缺口: "), second);
        assertTrue(second.contains("未解析文档 2 个"), second);
        assertTrue(second.contains("files/raw.pdf"), second);
        assertTrue(second.contains("覆盖范围不完整"), second);
        assertFalse(second.contains("完整性: 完整"), second);
        assertTrue(fixture.engine.searchRequests.isEmpty(), "全局检索不应解析文档");
    }

    @Test
    void globalNoHitWordingReflectsCompleteness() {
        ToolTestFixture fixture = ToolTestFixture.create(tempDir, "search-nohit");
        fixture.writeFile("files/only.md", "今天是晴天，没有目标");

        var complete = fixture.execute("search_workspace", "{\"keyword\":\"火星基地\"}");
        assertTrue(complete.success(), complete.text());
        String completeText = complete.text();
        assertTrue(completeText.contains("在已查范围（"), completeText);
        assertTrue(completeText.contains("内未找到关键词「火星基地」"), completeText);
        assertTrue(completeText.contains("本轮已查范围已查完，未发现匹配"), completeText);
        assertTrue(completeText.contains("完整性: 完整"), completeText);
        assertTrue(completeText.contains("缺口: 无"), completeText);
        assertFalse(completeText.contains("不能断言全文没有"), completeText);
        assertFalse(completeText.contains("完整性: 不完整"), completeText);

        fixture.writeFile("files/空白.pdf", "未解析文档");
        var incomplete = fixture.execute("search_workspace", "{\"keyword\":\"火星基地\"}");
        assertTrue(incomplete.success(), incomplete.text());
        String incompleteText = incomplete.text();
        assertTrue(incompleteText.contains("在已查范围（"), incompleteText);
        assertTrue(incompleteText.contains("内未找到关键词「火星基地」"), incompleteText);
        assertTrue(incompleteText.contains("但本轮尚未查完，不能断言全文没有"), incompleteText);
        assertTrue(incompleteText.contains("完整性: 不完整"), incompleteText);
        assertTrue(incompleteText.contains("缺口: "), incompleteText);
        assertTrue(incompleteText.contains("未解析文档 1 个"), incompleteText);
        assertFalse(incompleteText.contains("完整性: 完整"), incompleteText);
    }

    @Test
    void targetedTextSearchContinuationCursorRoundTrips() {
        ToolTestFixture fixture = ToolTestFixture.create(tempDir, "search-text");
        fixture.writeFile("files/notes.md",
                "目标词 甲 " + "填充".repeat(10) + " 目标词 乙 " + "填充".repeat(10) + " 目标词 丙 结尾");

        var first = fixture.execute("search_workspace",
                "{\"keyword\":\"目标词\",\"path\":\"files/notes.md\",\"maxHits\":1}");
        assertTrue(first.success(), first.text());
        String text = first.text();
        assertTrue(text.length() <= 6000);
        assertTrue(text.contains("检索范围: 定向 path=files/notes.md"), text);
        assertTrue(text.contains("格式=文本文件（UTF-8）"), text);
        assertTrue(text.contains("version="), text);
        assertTrue(text.matches("(?s).*version=[0-9a-f]{64}.*"), text);
        assertTrue(text.contains("已查范围=offset:0–"), text);
        assertTrue(text.contains("sourceType=WORKSPACE_FILE（工作区文件）"), text);
        assertTrue(text.contains("relativePath=files/notes.md"), text);
        assertTrue(text.contains("location=offset:"), text);
        assertTrue(text.contains("title=notes.md"), text);
        assertTrue(text.contains("覆盖范围: "), text);
        assertTrue(text.contains("完整性: 不完整"), text);
        assertTrue(text.contains("缺口: "), text);
        assertTrue(text.contains("续读: 本轮仅查了 "), text);
        assertTrue(text.contains("尚未查完，不能断言全文没有"), text);
        assertTrue(text.contains("请原样回传 cursor=offset:"), text);
        assertTrue(text.contains("search_workspace(path=files/notes.md, keyword=目标词, cursor=offset:"), text);

        String cursor = extractCursor(text, "offset");
        assertTrue(cursor != null, text);
        List<String> hitLines = new ArrayList<>();
        hitLines.add(hitLine(text));
        boolean complete = false;
        int calls = 1;
        while (!complete && calls < 6) {
            calls++;
            var next = fixture.execute("search_workspace",
                    "{\"keyword\":\"目标词\",\"path\":\"files/notes.md\",\"maxHits\":1,\"cursor\":\"" + cursor + "\"}");
            assertTrue(next.success(), next.text());
            assertTrue(next.text().length() <= 6000);
            hitLines.add(hitLine(next.text()));
            complete = next.text().contains("完整性: 完整");
            if (!complete) {
                assertTrue(next.text().contains("本轮仅查了"), next.text());
                assertTrue(next.text().contains("尚未查完，不能断言全文没有"), next.text());
                cursor = extractCursor(next.text(), "offset");
                assertTrue(cursor != null, next.text());
            }
        }
        assertTrue(complete, "续读链应最终读完");
        assertEquals(3, calls);
        assertEquals(3, hitLines.size());
        assertTrue(hitLines.get(0).contains("location=offset:0"), hitLines.get(0));
        assertFalse(hitLines.get(0).equals(hitLines.get(1)));
        assertFalse(hitLines.get(1).equals(hitLines.get(2)));

        var last = fixture.execute("search_workspace",
                "{\"keyword\":\"目标词\",\"path\":\"files/notes.md\",\"maxHits\":10}");
        assertTrue(last.success(), last.text());
        assertTrue(last.text().contains("完整性: 完整"), last.text());
        assertTrue(last.text().contains("缺口: 无"), last.text());
        assertFalse(last.text().contains("续读: 本轮仅查了"), last.text());
        assertFalse(last.text().contains("尚未查完"), last.text());
    }

    @Test
    void targetedDocumentSearchContinuationCursorRoundTrips() {
        ToolTestFixture fixture = ToolTestFixture.create(tempDir, "search-doc");
        fixture.writeFile("files/report.pdf",
                "蓝鲸 one 第一页\f蓝鲸 two 第二页\f蓝鲸 three 第三页\f没有关键词的第四页");
        String expectedVersion = fixture.documents.read(fixture.workspaceId(), "files/report.pdf",
                DocumentReadRequest.overview(4800)).version();

        var first = fixture.execute("search_workspace",
                "{\"keyword\":\"蓝鲸\",\"path\":\"files/report.pdf\",\"maxHits\":1}");
        assertTrue(first.success(), first.text());
        String text = first.text();
        assertTrue(text.length() <= 6000);
        assertTrue(text.contains("检索范围: 定向 path=files/report.pdf"), text);
        assertTrue(text.contains("格式=PDF 文档"), text);
        assertTrue(text.contains("version=" + expectedVersion), text);
        assertTrue(text.contains("已查范围=page:1-4（共 4 页）"), text);
        assertTrue(text.contains("sourceType=WORKSPACE_FILE（工作区文件）"), text);
        assertTrue(text.contains("relativePath=files/report.pdf"), text);
        assertTrue(text.contains("location=page:1@offset:0"), text);
        assertTrue(text.contains("title=第 1 页"), text);
        assertTrue(text.contains("覆盖范围: "), text);
        assertTrue(text.contains("完整性: 不完整"), text);
        assertTrue(text.contains("缺口: "), text);
        assertTrue(text.contains("续读: 本轮仅查了 page:1-4（共 4 页），尚未查完，不能断言全文没有"), text);
        assertTrue(text.contains("请原样回传 cursor=match:1"), text);
        assertTrue(text.contains("search_workspace(path=files/report.pdf, keyword=蓝鲸, cursor=match:1)"), text);

        String cursor = extractCursor(text, "match");
        assertEquals("match:1", cursor);
        int hits = 1;
        boolean complete = false;
        for (int i = 0; i < 5 && !complete; i++) {
            var next = fixture.execute("search_workspace",
                    "{\"keyword\":\"蓝鲸\",\"path\":\"files/report.pdf\",\"maxHits\":1,\"cursor\":\"" + cursor + "\"}");
            assertTrue(next.success(), next.text());
            assertTrue(next.text().length() <= 6000);
            hits++;
            complete = next.text().contains("完整性: 完整");
            if (!complete) {
                assertTrue(next.text().contains("本轮仅查了"), next.text());
                assertTrue(next.text().contains("尚未查完，不能断言全文没有"), next.text());
                cursor = extractCursor(next.text(), "match");
                assertTrue(cursor != null, next.text());
            }
        }
        assertTrue(complete, "文档定向检索续读链应最终读完");
        assertEquals(3, hits);

        // location 透传：page:2-3 范围内 2 处命中的续读链
        var ranged = fixture.execute("search_workspace",
                "{\"keyword\":\"蓝鲸\",\"path\":\"files/report.pdf\",\"location\":\"page:2-3\",\"maxHits\":1}");
        assertTrue(ranged.success(), ranged.text());
        assertTrue(ranged.text().contains("请求 location=page:2-3"), ranged.text());
        assertTrue(ranged.text().contains("已查范围=page:2-3（共 4 页）"), ranged.text());
        assertTrue(ranged.text().contains("location=page:2@offset:0"), ranged.text());
        assertTrue(ranged.text().contains("search_workspace(path=files/report.pdf, keyword=蓝鲸, location=page:2-3, cursor=match:1)"),
                ranged.text());
        var rangedNext = fixture.execute("search_workspace",
                "{\"keyword\":\"蓝鲸\",\"path\":\"files/report.pdf\",\"location\":\"page:2-3\",\"maxHits\":1,\"cursor\":\"match:1\"}");
        assertTrue(rangedNext.success(), rangedNext.text());
        assertTrue(rangedNext.text().contains("location=page:3@offset:0"), rangedNext.text());
        assertTrue(rangedNext.text().contains("完整性: 完整"), rangedNext.text());
        assertEquals("page:2-3", fixture.engine.searchRequests.getLast().location());
    }

    @Test
    void globalSearchCompactsWithin6000WithoutDroppingHitsOrContinuationSemantics() {
        ToolTestFixture fixture = ToolTestFixture.create(tempDir, "search-compact");
        String longKeyword = "检索目标" + "甲".repeat(150);
        // 19 个命中文件 + 根节点 cognition.md（不命中）使全局扫描完整结束（命中未触达 maxHits=20）
        for (int i = 0; i < 19; i++) {
            fixture.writeFile("files/doc" + String.format("%02d", i) + ".md",
                    "前".repeat(60) + longKeyword + "后".repeat(120));
        }
        var result = fixture.execute("search_workspace",
                "{\"keyword\":\"" + longKeyword + "\",\"maxHits\":20}");
        assertTrue(result.success(), result.text());
        String text = result.text();
        assertTrue(text.length() <= 6000, "len=" + text.length());
        assertEquals(19, countOccurrences(text, "sourceType="), "19 条命中不得因压缩被丢弃");
        assertTrue(text.contains("说明: 部分片段摘要因 6000 字符预算已缩短"), text);
        assertTrue(text.contains("命中位置、覆盖范围与续读 cursor 保持原样"), text);
        assertTrue(text.contains("完整性: 完整"), text);
        assertTrue(text.contains("缺口: 无"), text);
        assertFalse(text.contains("[已截断"), "检索结果不得走盲目通用截断");
        assertTrue(text.contains("relativePath=files/doc18.md"), text);
    }

    @Test
    void targetedDocumentSearchKeepsContinuationSemanticsWhenManyHitsExceedBudget() {
        ToolTestFixture fixture = ToolTestFixture.create(tempDir, "search-doc-big");
        // 较长关键词使每条摘要约 230 字符：20 条命中必然超出单次 6000 字符预算
        String keyword = "蓝鲸计划" + "甲".repeat(80);
        StringBuilder content = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            content.append("片段").append(i).append(" ").append(keyword).append(" ").append("填充".repeat(20)).append(' ');
        }
        fixture.writeFile("files/many.pdf", content.toString());

        List<String> hitLines = new ArrayList<>();
        String cursor = null;
        boolean complete = false;
        int calls = 0;
        String first = null;
        while (!complete && calls < 10) {
            calls++;
            String args = cursor == null
                    ? "{\"keyword\":\"" + keyword + "\",\"path\":\"files/many.pdf\",\"maxHits\":20}"
                    : "{\"keyword\":\"" + keyword + "\",\"path\":\"files/many.pdf\",\"maxHits\":20,\"cursor\":\"" + cursor + "\"}";
            var result = fixture.execute("search_workspace", args);
            assertTrue(result.success(), result.text());
            assertTrue(result.text().length() <= 6000, "len=" + result.text().length());
            if (first == null) {
                first = result.text();
            }
            for (String line : result.text().split("\n")) {
                if (line.contains("sourceType=")) {
                    hitLines.add(line);
                }
            }
            complete = result.text().contains("完整性: 完整");
            if (!complete) {
                assertTrue(result.text().contains("续读: 本轮仅查了 "), result.text());
                assertTrue(result.text().contains("尚未查完，不能断言全文没有"), result.text());
                assertTrue(result.text().contains("请原样回传 cursor="), result.text());
                cursor = extractCursor(result.text(), "match");
                assertTrue(cursor != null, result.text());
            }
        }
        assertTrue(complete, "文档定向检索的续读链应最终读完");
        assertTrue(calls >= 2, "20 条长摘要命中应在预算内分批返回: calls=" + calls);
        assertEquals(20, hitLines.size(), "续读链合计必须恰好返回 20 条命中，不得丢命中或重复");
        assertTrue(first != null && first.contains("检索范围: 定向 path=files/many.pdf"), first);
        assertTrue(first.contains("格式=PDF 文档"), first);
        assertTrue(first.contains("覆盖范围: "), first);
        assertTrue(first.contains("缺口: "), first);
    }

    private static String hitLine(String text) {
        for (String line : text.split("\n")) {
            if (line.contains("sourceType=")) {
                return line;
            }
        }
        throw new AssertionError("未找到命中行:\n" + text);
    }

    private static String extractCursor(String text, String kind) {
        // 只取续读提示中的“请原样回传 cursor=...”，避免误取头部回显的“请求 cursor=...”
        Matcher matcher = Pattern.compile("请原样回传 cursor=(" + kind + ":\\d+)").matcher(text);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }
}
