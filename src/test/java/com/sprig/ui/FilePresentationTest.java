package com.sprig.ui;

import com.sprig.application.SourceReferenceService.SourceView;
import com.sprig.application.WorkspaceFileService.WorkspaceFileEntry;
import com.sprig.domain.SourceStatus;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class FilePresentationTest {

    @Test
    void picksLucideIconsByFormatAndFallsBackToGenericFile() {
        assertEquals("file-text", FilePresentation.icon("files/说明.md"));
        assertEquals("file-text", FilePresentation.icon("files/报告.docx"));
        assertEquals("file-text", FilePresentation.icon("files/旧稿.odt"));
        assertEquals("file-spreadsheet", FilePresentation.icon("files/实验.xlsx"));
        assertEquals("file-spreadsheet", FilePresentation.icon("files/数据.ods"));
        assertEquals("file-chart-column", FilePresentation.icon("files/汇报.pptx"));
        assertEquals("file-chart-column", FilePresentation.icon("files/旧稿.odp"));
        assertEquals("file-type", FilePresentation.icon("files/论文.pdf"));
        assertEquals("file-image", FilePresentation.icon("files/图.png"));
        assertEquals("file-image", FilePresentation.icon("files/图.webp"));
        assertEquals("file", FilePresentation.icon("files/未知.bin"));
        assertTrue(FilePresentation.text("files/说明.md"));
        assertFalse(FilePresentation.text("files/实验.xlsx"));
    }

    @Test
    void tooltipShowsRelativePathFormatSizeAndReadWriteBoundary() {
        var sheet = entry("files/实验.xlsx", "实验.xlsx", 2048);
        String tooltip = FilePresentation.tooltip(sheet);
        assertTrue(tooltip.startsWith("files/实验.xlsx\nExcel 工作簿 (XLSX) · 2.0 KB\n读写："));
        assertTrue(tooltip.contains("支持受校验的局部修改与生成"));
        var legacy = FilePresentation.tooltip(entry("files/旧表.xls", "旧表.xls", 512));
        assertTrue(legacy.contains("旧版 Excel 工作簿 (XLS) · 512 B"));
        assertTrue(legacy.contains("首期只读"));
        var text = FilePresentation.tooltip(entry("files/说明.md", "说明.md", 3L * 1024 * 1024));
        assertTrue(text.startsWith("files/说明.md\n文本文件 · 3.0 MB\n读写：可在应用内阅读与编辑"));
    }

    @Test
    void formatsSizeAndCopiesPathWithLocation() {
        assertEquals("0 B", FilePresentation.formatSize(0));
        assertEquals("1023 B", FilePresentation.formatSize(1023));
        assertEquals("1.0 KB", FilePresentation.formatSize(1024));
        assertEquals("1.5 KB", FilePresentation.formatSize(1536));
        assertEquals("2.0 MB", FilePresentation.formatSize(2L * 1024 * 1024));
        assertEquals("files/实验.xlsx", FilePresentation.sourceLocation("files/实验.xlsx", ""));
        assertEquals("files/实验.xlsx · 数据!A1:D11",
                FilePresentation.sourceLocation("files/实验.xlsx", "数据!A1:D11"));
        assertEquals("files/实验.xlsx", FilePresentation.sourceLocation("files/实验.xlsx", "files/实验.xlsx"));
    }

    @Test
    void describesSourceStatusAndExcerptForTooltips() {
        var fresh = view("files/实验.xlsx", "实验.xlsx", "数据!A1:D11", "销售额与增长率", SourceStatus.FRESH, true);
        assertEquals("版本一致", FilePresentation.statusDescription(SourceStatus.FRESH));
        assertEquals("版本已变化", FilePresentation.statusDescription(SourceStatus.STALE));
        assertTrue(FilePresentation.statusDescription(SourceStatus.MISSING).contains("不可用"));
        assertTrue(FilePresentation.statusDescription(SourceStatus.UNKNOWN).contains("无版本快照"));
        assertEquals("", FilePresentation.statusBadge(SourceStatus.FRESH));
        assertEquals("", FilePresentation.statusBadge(SourceStatus.UNKNOWN));
        assertEquals("版本已变化", FilePresentation.statusBadge(SourceStatus.STALE));
        assertEquals("不可用", FilePresentation.statusBadge(SourceStatus.MISSING));
        String tooltip = FilePresentation.sourceTooltip(fresh);
        assertTrue(tooltip.startsWith("files/实验.xlsx\n位置：数据!A1:D11\n格式：Excel 工作簿 (XLSX)"));
        assertTrue(tooltip.contains("摘录：销售额与增长率"));
        assertTrue(tooltip.contains("状态：版本一致"));
        var stale = view("files/实验.xlsx", "实验.xlsx", "数据!A1:D11", "销售额与增长率", SourceStatus.STALE, true);
        assertTrue(FilePresentation.sourceTooltip(stale).endsWith("状态：版本已变化"));
        var missing = new SourceView("m", "files/实验.xlsx", "实验.xlsx", "", "", "Excel 工作簿 (XLSX)",
                false, SourceStatus.MISSING, false);
        assertTrue(FilePresentation.sourceTooltip(missing).endsWith("不可用（已移动或删除）"));
        var legacy = FilePresentation.legacySource("files/实验.xlsx");
        assertEquals(SourceStatus.UNKNOWN, legacy.status());
        assertEquals("实验.xlsx · 数据!A1:D11", fresh.formattedLabel());
    }

    private static WorkspaceFileEntry entry(String path, String name, long size) {
        return new WorkspaceFileEntry(path, name, size, false, Instant.now());
    }

    private static SourceView view(String path, String name, String location, String excerpt,
                                   SourceStatus status, boolean openable) {
        return new SourceView("msg", path, name, location, excerpt, "Excel 工作簿 (XLSX)", false, status, openable);
    }
}
