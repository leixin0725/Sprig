package com.sprig.application;

import com.sprig.domain.TopicNode;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.tools.ToolTestFixture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkspaceSearchServiceTest {

    @TempDir
    Path tempDir;

    private static final String KEYWORD = "蓝鲸";

    @Test
    void globalSearchKeepsOrderAndExcludesArchived() {
        ToolTestFixture fixture = ToolTestFixture.create(tempDir, "order");
        fixture.writeFile("files/a-guide.md", "蓝鲸 指南正文");
        fixture.writeFile("files/b-notes.md", "蓝鲸 笔记正文");
        TopicNode active = fixture.createChild("蓝鲸 活跃分支");
        TopicNode archived = fixture.createChild("蓝鲸 归档分支");
        fixture.writeFile(archived.dirRelativePath() + "/secret.md", "蓝鲸 归档秘密");
        fixture.sendUserMessage(fixture.root.id(), "蓝鲸 对话内容");
        fixture.archive(archived);

        WorkspaceSearchService.SearchOutcome outcome = fixture.searchService.searchDetailed(
                fixture.workspaceId(), KEYWORD, null, null, 10, null, 0);

        List<WorkspaceSearchService.HitSourceType> types = outcome.hits().stream()
                .map(WorkspaceSearchService.SearchHit::sourceType).toList();
        assertEquals(List.of(
                WorkspaceSearchService.HitSourceType.NODE_TITLE,
                WorkspaceSearchService.HitSourceType.WORKSPACE_FILE,
                WorkspaceSearchService.HitSourceType.WORKSPACE_FILE,
                WorkspaceSearchService.HitSourceType.COGNITION_FILE,
                WorkspaceSearchService.HitSourceType.MESSAGE), types, outcome.hits().toString());
        assertEquals(active.id(), outcome.hits().getFirst().nodeId());
        assertEquals("files/a-guide.md", outcome.hits().get(1).relativePath());
        assertEquals("files/b-notes.md", outcome.hits().get(2).relativePath());
        assertEquals(active.dirRelativePath() + "/cognition.md", outcome.hits().get(3).relativePath());
        assertNull(outcome.hits().get(4).relativePath());
        assertTrue(outcome.hits().get(4).snippet().contains(KEYWORD));
        assertTrue(outcome.complete(), outcome.gaps().toString());
        assertTrue(outcome.gaps().isEmpty(), outcome.gaps().toString());
        assertTrue(outcome.coverage().contains("归档"), outcome.coverage());
        assertTrue(outcome.coverage().contains("已检索"), outcome.coverage());
        assertTrue(outcome.coverage().contains("跳过 0 个"), outcome.coverage());
        assertFalse(outcome.hits().stream().anyMatch(hit -> String.valueOf(hit.relativePath()).contains(archived.id())));
        assertFalse(outcome.hits().stream().anyMatch(hit -> archived.id().equals(hit.nodeId())));

        // 旧 search() 与详细全局检索顺序、命中数一致
        List<WorkspaceSearchService.SearchHit> legacy = fixture.searchService.search(fixture.workspaceId(), KEYWORD, 10);
        assertEquals(outcome.hits(), legacy);
        List<WorkspaceSearchService.SearchHit> limited = fixture.searchService.search(fixture.workspaceId(), KEYWORD, 2);
        assertEquals(outcome.hits().subList(0, 2), limited);
        assertTrue(fixture.searchService.search(fixture.workspaceId(), " ", 10).isEmpty());
        assertTrue(fixture.searchService.search(fixture.workspaceId(), KEYWORD, 0).isEmpty());
    }

    @Test
    void globalSearchUsesOnlyCachedFragmentsForDocumentsAndNameOnlyForUnresolved() {
        ToolTestFixture fixture = ToolTestFixture.create(tempDir, "cache");
        fixture.writeFile("files/report.pdf", "蓝鲸 缓存正文\f第二页 蓝鲸 再出现");
        fixture.writeFile("files/raw.pdf", "蓝鲸 未解析正文");
        fixture.writeFile("files/蓝鲸方案.pdf", "蓝鲸 方案正文");
        fixture.writeFile("files/plain.md", "普通文本，没有关键词");

        // 未读取过的文档：全局检索不触发解析，只返回文件名匹配
        WorkspaceSearchService.SearchOutcome before = fixture.searchService.searchDetailed(
                fixture.workspaceId(), KEYWORD, null, null, 10, null, 0);
        assertTrue(fixture.engine.searchRequests.isEmpty(), "全局检索不得触发文档解析");
        assertTrue(fixture.engine.readRequests.isEmpty(), "全局检索不得触发文档读取");
        assertEquals(1, before.hits().size(), before.hits().toString());
        WorkspaceSearchService.SearchHit nameOnly = before.hits().getFirst();
        assertEquals(WorkspaceSearchService.HitSourceType.WORKSPACE_FILE, nameOnly.sourceType());
        assertEquals("files/蓝鲸方案.pdf", nameOnly.relativePath());
        assertEquals("name-only", nameOnly.location());
        assertTrue(nameOnly.snippet().contains("仅文件名匹配"), nameOnly.snippet());
        assertTrue(nameOnly.snippet().contains("尚未解析"), nameOnly.snippet());
        assertTrue(nameOnly.snippet().contains("定向检索正文"), nameOnly.snippet());
        assertFalse(before.complete());
        assertTrue(before.coverage().contains("已解析文档缓存 0 个"), before.coverage());
        assertTrue(before.coverage().contains("未解析文档 3 个"), before.coverage());
        assertTrue(before.coverage().contains("跳过 0 个"), before.coverage());
        assertTrue(before.gaps().stream().anyMatch(gap -> gap.contains("未解析文档 3 个")), before.gaps().toString());
        assertTrue(before.gaps().stream().anyMatch(gap -> gap.contains("files/raw.pdf")), before.gaps().toString());
        assertTrue(before.gaps().stream().anyMatch(gap -> gap.contains("尚未解析") || gap.contains("未触发解析")),
                before.gaps().toString());

        // 读取一次后才进入缓存：缓存片段 + 文件名匹配合并，仍不触发解析
        fixture.documents.read(fixture.workspaceId(), "files/report.pdf",
                DocumentReadRequest.overview(4800));
        int readsAfterRead = fixture.engine.readRequests.size();
        WorkspaceSearchService.SearchOutcome after = fixture.searchService.searchDetailed(
                fixture.workspaceId(), KEYWORD, null, null, 10, null, 0);
        assertTrue(fixture.engine.searchRequests.isEmpty(), "全局检索不得触发文档解析");
        assertEquals(readsAfterRead, fixture.engine.readRequests.size());
        assertEquals(3, after.hits().size(), after.hits().toString());
        WorkspaceSearchService.SearchHit cachedFirst = after.hits().get(0);
        assertEquals("files/report.pdf", cachedFirst.relativePath());
        assertEquals("page:1", cachedFirst.location());
        assertTrue(cachedFirst.snippet().contains(KEYWORD), cachedFirst.snippet());
        // 提取缓存以片段 location 作为 title
        assertEquals("page:1", cachedFirst.title());
        assertEquals("page:2", after.hits().get(1).location());
        assertEquals("files/蓝鲸方案.pdf", after.hits().get(2).relativePath());
        assertEquals("name-only", after.hits().get(2).location());
        assertFalse(after.complete());
        assertTrue(after.coverage().contains("已解析文档缓存 1 个"), after.coverage());
        assertTrue(after.coverage().contains("未解析文档 2 个"), after.coverage());
        assertTrue(after.gaps().stream().anyMatch(gap -> gap.contains("未解析文档 2 个")), after.gaps().toString());

        // 旧 search() 语义等价，且也不会解析文档
        List<WorkspaceSearchService.SearchHit> legacy = fixture.searchService.search(fixture.workspaceId(), KEYWORD, 10);
        assertEquals(after.hits(), legacy);
        assertTrue(fixture.engine.searchRequests.isEmpty());
    }

    @Test
    void targetedSearchTextSupportsOffsetAndContinuation() {
        ToolTestFixture fixture = ToolTestFixture.create(tempDir, "text-target");
        String content = "蓝鲸开头 " + "填充".repeat(20) + " 蓝鲸第二处 " + "填充".repeat(20) + " 蓝鲸第三处 结尾";
        fixture.writeFile("files/log.md", content);

        WorkspaceSearchService.SearchOutcome first = fixture.searchService.searchDetailed(
                fixture.workspaceId(), KEYWORD, "files/log.md", null, 1, null, 0);
        assertEquals(1, first.hits().size());
        WorkspaceSearchService.SearchHit hit1 = first.hits().getFirst();
        assertEquals(WorkspaceSearchService.HitSourceType.WORKSPACE_FILE, hit1.sourceType());
        assertEquals("files/log.md", hit1.relativePath());
        assertEquals("log.md", hit1.title());
        assertNotNull(hit1.location());
        assertTrue(hit1.location().startsWith("offset:"), hit1.location());
        assertTrue(hit1.snippet().contains(KEYWORD));
        assertEquals("文本文件（UTF-8）", first.formatLabel());
        assertNotNull(first.version());
        assertEquals(64, first.version().length());
        assertFalse(first.complete());
        assertNotNull(first.continuation());
        assertTrue(first.continuation().startsWith("offset:"), first.continuation());
        assertTrue(first.coverage().contains("命中 3 处，本轮返回 1 处"), first.coverage());
        assertTrue(first.searchedRange().startsWith("offset:0–" + content.length()), first.searchedRange());
        assertFalse(first.gaps().isEmpty());
        assertTrue(first.gaps().getFirst().contains("命中未全部返回"), first.gaps().toString());

        WorkspaceSearchService.SearchOutcome second = fixture.searchService.searchDetailed(
                fixture.workspaceId(), KEYWORD, "files/log.md", null, 1, first.continuation(), 0);
        assertEquals(1, second.hits().size());
        assertTrue(offsetOf(second.hits().getFirst()) > offsetOf(hit1));
        assertFalse(second.complete());
        assertNotNull(second.continuation());

        WorkspaceSearchService.SearchOutcome third = fixture.searchService.searchDetailed(
                fixture.workspaceId(), KEYWORD, "files/log.md", null, 1, second.continuation(), 0);
        assertEquals(1, third.hits().size());
        assertTrue(third.complete());
        assertNull(third.continuation());
        assertTrue(third.gaps().isEmpty(), third.gaps().toString());
        assertTrue(third.coverage().contains("已查范围已读完"), third.coverage());

        // 全部命中一次取回：location 升序且带 offset
        WorkspaceSearchService.SearchOutcome all = fixture.searchService.searchDetailed(
                fixture.workspaceId(), KEYWORD, "files/log.md", null, 10, null, 0);
        assertEquals(3, all.hits().size());
        assertTrue(all.complete());
        List<Integer> offsets = all.hits().stream().map(WorkspaceSearchServiceTest::offsetOf).toList();
        assertTrue(offsets.get(0) < offsets.get(1) && offsets.get(1) < offsets.get(2), offsets.toString());
        assertEquals(content.indexOf(KEYWORD, offsets.get(0) + 1), (int) offsets.get(1));

        // location=offset:N 限定起点
        WorkspaceSearchService.SearchOutcome fromSecond = fixture.searchService.searchDetailed(
                fixture.workspaceId(), KEYWORD, "files/log.md", all.hits().get(1).location(), 10, null, 0);
        assertEquals(2, fromSecond.hits().size());
        assertTrue(fromSecond.complete());
        assertEquals(offsets.get(1), offsetOf(fromSecond.hits().get(0)));
        assertTrue(fromSecond.searchedRange().contains("自起点至文末"), fromSecond.searchedRange());

        assertThrows(IllegalArgumentException.class, () -> fixture.searchService.searchDetailed(
                fixture.workspaceId(), KEYWORD, "files/log.md", "page:2", 10, null, 0));
        assertThrows(IllegalArgumentException.class, () -> fixture.searchService.searchDetailed(
                fixture.workspaceId(), KEYWORD, "files/log.md", null, 10, "offset:99999", 0));
        assertThrows(IllegalArgumentException.class, () -> fixture.searchService.searchDetailed(
                fixture.workspaceId(), "  ", "files/log.md", null, 10, null, 0));
    }

    @Test
    void targetedSearchDocumentReportsContinuationRangeAndGaps() {
        ToolTestFixture fixture = ToolTestFixture.create(tempDir, "doc-target");
        fixture.writeFile("files/report.pdf",
                "蓝鲸 first page 内容\fsecond page 没有\f蓝鲸 third page 内容\f蓝鲸 fourth page 内容");
        fixture.engine.searchMissing = List.of("page:2 为扫描图片，未提取文字");

        WorkspaceSearchService.SearchOutcome first = fixture.searchService.searchDetailed(
                fixture.workspaceId(), KEYWORD, "files/report.pdf", null, 1, null, 3600);
        assertEquals(1, fixture.engine.searchRequests.size());
        assertEquals("蓝鲸", fixture.engine.searchRequests.getFirst().keyword());
        assertEquals(1, fixture.engine.searchRequests.getFirst().maxHits());
        assertEquals(1, first.hits().size());
        WorkspaceSearchService.SearchHit hit = first.hits().getFirst();
        assertEquals(WorkspaceSearchService.HitSourceType.WORKSPACE_FILE, hit.sourceType());
        assertEquals("files/report.pdf", hit.relativePath());
        assertEquals("page:1@offset:0", hit.location());
        assertEquals("第 1 页", hit.title());
        assertTrue(hit.snippet().contains(KEYWORD));
        assertEquals("PDF 文档", first.formatLabel());
        assertEquals(64, first.version().length());
        assertEquals("page:1-4（共 4 页）", first.searchedRange());
        assertFalse(first.complete(), "有 continuation 时必须 complete=false");
        assertEquals("match:1", first.continuation());
        assertTrue(first.coverage().contains("定向文档 PDF 文档"), first.coverage());
        assertTrue(first.coverage().contains("命中 1 条"), first.coverage());
        assertTrue(first.coverage().contains("尚未查完"), first.coverage());
        assertTrue(first.gaps().contains("page:2 为扫描图片，未提取文字"), first.gaps().toString());
        assertTrue(first.gaps().stream().anyMatch(gap -> gap.contains("尚未查完") && gap.contains("不能断言全文没有")),
                first.gaps().toString());
        assertTrue(first.gaps().stream().anyMatch(gap -> gap.contains("原样回传 cursor")), first.gaps().toString());

        WorkspaceSearchService.SearchOutcome second = fixture.searchService.searchDetailed(
                fixture.workspaceId(), KEYWORD, "files/report.pdf", null, 1, first.continuation(), 3600);
        assertEquals(1, second.hits().size());
        assertTrue(second.hits().getFirst().location().startsWith("page:3@offset:"), second.hits().toString());
        assertFalse(second.complete());
        assertEquals("match:2", second.continuation());
        assertEquals("match:1", fixture.engine.searchRequests.getLast().cursor());

        WorkspaceSearchService.SearchOutcome third = fixture.searchService.searchDetailed(
                fixture.workspaceId(), KEYWORD, "files/report.pdf", null, 1, second.continuation(), 3600);
        assertEquals(1, third.hits().size());
        assertTrue(third.hits().getFirst().location().startsWith("page:4@offset:"), third.hits().toString());
        assertTrue(third.complete());
        assertNull(third.continuation());
        assertTrue(third.coverage().contains("本次范围已读完"), third.coverage());
        assertTrue(third.gaps().contains("page:2 为扫描图片，未提取文字"), third.gaps().toString());
        assertFalse(third.gaps().stream().anyMatch(gap -> gap.contains("尚未查完")), third.gaps().toString());

        // location 透传到适配器，检索范围收窄
        WorkspaceSearchService.SearchOutcome ranged = fixture.searchService.searchDetailed(
                fixture.workspaceId(), KEYWORD, "files/report.pdf", "page:3", 10, null, 0);
        assertEquals("page:3", fixture.engine.searchRequests.getLast().location());
        assertEquals(1, ranged.hits().size());
        assertEquals("page:3（共 4 页）", ranged.searchedRange());
        assertTrue(ranged.searchedRange().startsWith("page:3"), ranged.searchedRange());
        assertTrue(ranged.complete());
        assertNull(ranged.continuation());

        // 空关键词被拒绝
        assertThrows(IllegalArgumentException.class, () -> fixture.searchService.searchDetailed(
                fixture.workspaceId(), "", "files/report.pdf", null, 10, null, 0));
    }

    @Test
    void targetedSearchRejectsArchivedNodeFilesAndOutOfBoundsPaths() {
        ToolTestFixture fixture = ToolTestFixture.create(tempDir, "archive-target");
        TopicNode hidden = fixture.createChild("归档节点");
        fixture.writeFile(hidden.dirRelativePath() + "/notes.md", "蓝鲸 归档文本");
        fixture.writeFile(hidden.dirRelativePath() + "/report.pdf", "蓝鲸 归档文档");
        int searchesBefore = fixture.engine.searchRequests.size();
        fixture.archive(hidden);

        SprigException textError = assertThrows(SprigException.class, () -> fixture.searchService.searchDetailed(
                fixture.workspaceId(), KEYWORD, hidden.dirRelativePath() + "/notes.md", null, 10, null, 0));
        assertTrue(textError.getMessage().contains("归档"), textError.getMessage());
        SprigException docError = assertThrows(SprigException.class, () -> fixture.searchService.searchDetailed(
                fixture.workspaceId(), KEYWORD, hidden.dirRelativePath() + "/report.pdf", null, 10, null, 0));
        assertTrue(docError.getMessage().contains("归档"), docError.getMessage());
        assertEquals(searchesBefore, fixture.engine.searchRequests.size(), "归档节点文档不得被解析");

        // 路径越界与不受支持的路径由文件服务拒绝
        assertThrows(SprigException.class, () -> fixture.searchService.searchDetailed(
                fixture.workspaceId(), KEYWORD, "../outside.md", null, 10, null, 0));
        assertThrows(SprigException.class, () -> fixture.searchService.searchDetailed(
                fixture.workspaceId(), KEYWORD, "files/../outside.md", null, 10, null, 0));
        assertThrows(SprigException.class, () -> fixture.searchService.searchDetailed(
                fixture.workspaceId(), KEYWORD, "files/evil.exe", null, 10, null, 0));
        assertThrows(SprigException.class, () -> fixture.searchService.searchDetailed(
                fixture.workspaceId(), KEYWORD, "files/missing.md", null, 10, null, 0));

        // 全局检索仍不包含归档节点资源
        WorkspaceSearchService.SearchOutcome global = fixture.searchService.searchDetailed(
                fixture.workspaceId(), KEYWORD, null, null, 10, null, 0);
        assertTrue(global.hits().stream().noneMatch(hit ->
                String.valueOf(hit.relativePath()).contains(hidden.id()) || hidden.id().equals(hit.nodeId())));
    }

    private static int offsetOf(WorkspaceSearchService.SearchHit hit) {
        String location = hit.location();
        assertNotNull(location, "文本定向命中应带 offset location");
        assertTrue(location.startsWith("offset:"), location);
        return Integer.parseInt(location.substring("offset:".length()));
    }
}
