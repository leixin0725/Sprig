package com.sprig.document.odf;

import com.sprig.application.SprigException;
import com.sprig.domain.document.BackupMode;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentFragment;
import com.sprig.domain.document.DocumentInspection;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import com.sprig.domain.document.DocumentSearchHit;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentSearchResult;
import com.sprig.domain.document.DocumentVisualRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** ODS 适配器：JSON/TSV/CSV 新建、显示值/公式/缓存读取、分页续读、检索、set_cell/append_row、重复/合并与预算边界。 */
class OdfSheetAdapterTest {

    private static final OdfSheetAdapter ADAPTER = new OdfSheetAdapter();

    private static DocumentMutationRequest request(String operation, String path, String location,
                                                    String expectedOld, String newValue,
                                                    Map<String, String> values, List<String> rowValues) {
        return new DocumentMutationRequest(path, operation, "", location, expectedOld, newValue, values,
                List.of(), List.of(), rowValues, "", BackupMode.AUTO, false);
    }

    private static String error(org.junit.jupiter.api.function.Executable executable) {
        SprigException exception = assertThrows(SprigException.class, executable);
        assertNotNull(exception.getMessage());
        return exception.getMessage();
    }

    private static OdsSheet.Located locate(Path file, String sheet, int row, int col) {
        try (OdfContainer.Loaded loaded = OdfContainer.open(file, OdfKind.ODS)) {
            OdsBook book = OdsBook.build(loaded);
            OdsSheet sheetModel = book.require(sheet);
            return sheetModel.locate(row, col);
        }
    }

    private static String allBodies(DocumentReadResult result) {
        return result.fragments().stream().map(DocumentFragment::body).reduce("", (a, b) -> a + "\n" + b);
    }

    private static Map<String, String> values(String... keyValues) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put(keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    @Test
    void createFromJsonInspectReadAndCheckTypes(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("数据.ods");
        String json = "{\"sheets\":[{\"name\":\"数据\",\"rows\":[[\"姓名\",\"成绩\",\"通过\"],[\"张三\",90,true],[\"李四\",85.5,false],[null,\"\",null]]}]}";
        DocumentMutationDraft draft = ADAPTER.mutate(null, file, DocumentFormat.ODS,
                request("create", "数据.ods", "", null, json, Map.of(), List.of()), List.of());
        assertTrue(draft.summary().contains("「数据」4 行 × 3 列"), draft.summary());
        assertTrue(draft.summary().contains("9 个有内容单元格"), draft.summary());

        DocumentInspection inspection = ADAPTER.inspect(file, DocumentFormat.ODS);
        assertEquals("sheet:数据!A1:D20", inspection.defaultLocation());
        assertEquals(1, inspection.pageCount());
        assertTrue(inspection.hasTextLayer());
        assertTrue(inspection.excerpt().contains("数据 A1:C3"), inspection.excerpt());
        assertTrue(inspection.missing().stream().anyMatch(m -> m.contains("公式")), inspection.missing().toString());

        DocumentReadResult overview = ADAPTER.read(file, DocumentFormat.ODS, DocumentReadRequest.overview(2500));
        assertTrue(overview.complete());
        String overviewText = overview.fragments().get(0).body();
        assertTrue(overviewText.contains("工作表：1 个（数据）"), overviewText);
        assertTrue(overviewText.contains("- sheet:数据：使用范围 A1:C3；有内容单元格 9 个；公式 0 个；合并 0 处"), overviewText);
        assertTrue(overviewText.contains("A1=姓名 | B1=成绩"), overviewText);

        DocumentReadResult whole = ADAPTER.read(file, DocumentFormat.ODS, DocumentReadRequest.range("sheet:数据", 3000));
        assertTrue(whole.complete());
        assertTrue(whole.coverage().contains("整表读取"), whole.coverage());
        assertEquals(3, whole.fragments().size(), "末尾全空行不进入使用范围");
        // 第 4 行全空，不进入使用范围。
        assertEquals("A1=姓名 | B1=成绩 | C1=通过", whole.fragments().get(0).body());
        assertEquals("A2=张三 | B2=90 | C2=TRUE", whole.fragments().get(1).body());
        assertEquals("A3=李四 | B3=85.5 | C3=FALSE", whole.fragments().get(2).body());

        DocumentReadResult range = ADAPTER.read(file, DocumentFormat.ODS,
                DocumentReadRequest.range("sheet:数据!A1:D20", 3000));
        assertTrue(range.complete());
        assertEquals(3, range.fragments().size());
        assertEquals("A2=张三 | B2=90", ADAPTER.read(file, DocumentFormat.ODS,
                DocumentReadRequest.range("sheet:数据!A2:B2", 2000)).fragments().get(0).body());
        assertEquals("（该范围内没有有内容的单元格）", ADAPTER.read(file, DocumentFormat.ODS,
                DocumentReadRequest.range("sheet:数据!D1:D4", 2000)).fragments().get(0).body());

        assertEquals("90", locate(file, "数据", 2, 2).display());
        assertEquals("float", OdfDom.attr(locate(file, "数据", 2, 2).cell(), OdfDom.NS_OFFICE, "value-type"));
        assertEquals("85.5", locate(file, "数据", 3, 2).display());
        OdsSheet.Located boolCell = locate(file, "数据", 2, 3);
        assertEquals("TRUE", boolCell.display());
        assertEquals("boolean", OdfDom.attr(boolCell.cell(), OdfDom.NS_OFFICE, "value-type"));
        assertEquals("true", OdfDom.attr(boolCell.cell(), OdfDom.NS_OFFICE, "boolean-value"));
        assertFalse(locate(file, "数据", 4, 1).content());

        assertTrue(error(() -> ADAPTER.read(file, DocumentFormat.ODS,
                DocumentReadRequest.range("sheet:不存在", 2000))).contains("不存在"));
        assertTrue(error(() -> ADAPTER.read(file, DocumentFormat.ODS,
                DocumentReadRequest.range("sheet:数据!B2:A1", 2000))).contains("颠倒"));
    }

    @Test
    void createFromTsvAndCsv(@TempDir Path dir) throws Exception {
        Path tsvFile = dir.resolve("tsv.ods");
        DocumentMutationDraft tsvDraft = ADAPTER.mutate(null, tsvFile, DocumentFormat.ODS,
                request("create", "tsv.ods", "", null, "姓名\t成绩\n张三\t90\n李四\t88\n", Map.of(), List.of()), List.of());
        assertTrue(tsvDraft.warnings().stream().anyMatch(w -> w.contains("TSV/CSV") && w.contains("数字 2")), tsvDraft.warnings().toString());
        DocumentReadResult tsvRead = ADAPTER.read(tsvFile, DocumentFormat.ODS, DocumentReadRequest.range("sheet:Sheet1", 2000));
        assertEquals(3, tsvRead.fragments().size());
        assertEquals("A1=姓名 | B1=成绩", tsvRead.fragments().get(0).body());
        assertEquals("B2=90", tsvRead.fragments().get(1).body().split(" \\| ")[1]);
        OdsSheet.Located numberCell = locate(tsvFile, "Sheet1", 2, 2);
        assertEquals("float", OdfDom.attr(numberCell.cell(), OdfDom.NS_OFFICE, "value-type"));
        assertEquals("90", OdfDom.attr(numberCell.cell(), OdfDom.NS_OFFICE, "value"));
        assertTrue(locate(tsvFile, "Sheet1", 3, 1).formula() == null);

        Path csvFile = dir.resolve("csv.ods");
        String csv = "姓名,备注\n\"张,三\",\"含\"\"引号\"\"和\n换行\"\n\"true\",\"00123\"\n";
        ADAPTER.mutate(null, csvFile, DocumentFormat.ODS,
                request("create", "csv.ods", "", null, csv, Map.of(), List.of()), List.of());
        DocumentReadResult csvRead = ADAPTER.read(csvFile, DocumentFormat.ODS, DocumentReadRequest.range("sheet:Sheet1", 4000));
        String body = allBodies(csvRead);
        assertTrue(body.contains("A2=张,三"), body);
        assertTrue(body.contains("含\"引号\"和\n换行"), body);
        assertEquals("TRUE", locate(csvFile, "Sheet1", 3, 1).display(), "带引号的 true 自动识别为布尔，显示 TRUE");
        assertEquals("00123", locate(csvFile, "Sheet1", 3, 2).display(), "前导零保持文本显示");
        assertEquals("string", OdfDom.attr(locate(csvFile, "Sheet1", 3, 2).cell(), OdfDom.NS_OFFICE, "value-type"));
    }

    @Test
    void createValidationRejectsBadJsonAndExcelsBudgets(@TempDir Path dir) {
        Path file = dir.resolve("bad.ods");
        List<String> invalid = List.of(
                "{\"sheets\":[]}",
                "{\"sheets\":[{\"name\":\"a!b\",\"rows\":[]}]}",
                "{\"sheets\":[{\"name\":\"a\",\"rows\":[]},{\"name\":\"A\",\"rows\":[]}]}",
                "{\"sheets\":[{\"name\":\"a\",\"rows\":[{\"x\":1}]}]}",
                "{\"sheets\":[{\"name\":\"a\",\"rows\":[[{}]]}]}",
                "{\"sheets\":[{\"name\":\"a\",\"rows\":[],\"extra\":1}]}",
                "{\"sheets\":[{\"name\":\"a\",\"rows\":[[1]]}],\"extra\":1}");
        for (String json : invalid) {
            assertNotNull(error(() -> ADAPTER.mutate(null, file, DocumentFormat.ODS,
                    request("create", "bad.ods", "", null, json, Map.of(), List.of()), List.of())), json);
        }
        assertFalse(Files.exists(file));
        assertTrue(error(() -> ADAPTER.mutate(null, file, DocumentFormat.ODS,
                request("create", "bad.ods", "", null, "", Map.of(), List.of()), List.of())).contains("需要提供 newValue"));
        assertTrue(error(() -> ADAPTER.mutate(null, file, DocumentFormat.ODS,
                request("create", "bad.ods", "", null, "a,\"unclosed", Map.of(), List.of()), List.of())).contains("引号"));

        StringBuilder rows = new StringBuilder("{\"sheets\":[{\"name\":\"大\",\"rows\":[");
        for (int i = 0; i < 20_001; i++) {
            if (i > 0) {
                rows.append(',');
            }
            rows.append("[\"x\"]");
        }
        rows.append("]}]}");
        assertTrue(error(() -> ADAPTER.mutate(null, dir.resolve("big.ods"), DocumentFormat.ODS,
                request("create", "big.ods", "", null, rows.toString(), Map.of(), List.of()), List.of())).contains("20000"));
    }

    @Test
    void formulaCacheDisplayAndSearch(@TempDir Path dir) throws Exception {
        Path rich = OdsFixtures.writeOdsRich(dir);
        DocumentInspection inspection = ADAPTER.inspect(rich, DocumentFormat.ODS);
        assertTrue(inspection.warnings().stream().anyMatch(w -> w.contains("公式") && w.contains("缓存")), inspection.warnings().toString());
        assertTrue(inspection.excerpt().contains("重复、合并、公式"), inspection.excerpt());
        DocumentReadResult formulas = ADAPTER.read(rich, DocumentFormat.ODS,
                DocumentReadRequest.range("sheet:公式!A1:C3", 4000));
        String body = allBodies(formulas);
        assertTrue(body.contains("C2=30 ｜公式 of:=SUM([.B2:.B3]) ｜缓存 30（上次保存时计算，可能已失效）"), body);
        assertTrue(body.contains("C3=（未计算） ｜公式 of:=SUM([.B2:.B3]) ｜缓存 无（文档未保存计算结果，需重新计算）"), body);
        assertTrue(body.contains("B2=10"), body);
        assertTrue(formulas.missing().stream().anyMatch(m -> m.contains("公式") && m.contains("可能已失效")), formulas.missing().toString());

        DocumentSearchResult formulaHits = ADAPTER.search(rich, DocumentFormat.ODS,
                new DocumentSearchRequest("SUM", "", 8, "", 2000));
        assertTrue(formulaHits.complete());
        assertEquals(List.of("sheet:公式!C2", "sheet:公式!C3"), formulaHits.hits().stream().map(DocumentSearchHit::location).toList());
        assertTrue(formulaHits.hits().stream().allMatch(h -> "公式".equals(h.kind())));
        for (DocumentSearchHit hit : formulaHits.hits()) {
            DocumentReadResult read = ADAPTER.read(rich, DocumentFormat.ODS, DocumentReadRequest.range(hit.location(), 2000));
            assertTrue(read.fragments().get(0).body().contains("of:=SUM"), read.fragments().get(0).body());
        }
        DocumentSearchResult displayHit = ADAPTER.search(rich, DocumentFormat.ODS,
                new DocumentSearchRequest("30", "sheet:公式!C2:C2", 8, "", 2000));
        assertEquals(1, displayHit.hits().size());
        assertEquals("单元格", displayHit.hits().get(0).kind());
        DocumentSearchResult nameAndCell = ADAPTER.search(rich, DocumentFormat.ODS,
                new DocumentSearchRequest("合并", "", 8, "", 2000));
        assertTrue(nameAndCell.hits().stream().anyMatch(h -> "工作表名".equals(h.kind()) && h.location().equals("sheet:合并")));
        assertTrue(nameAndCell.hits().stream().anyMatch(h -> "单元格".equals(h.kind()) && h.location().equals("sheet:合并!A1")));
        DocumentSearchResult limited = ADAPTER.search(rich, DocumentFormat.ODS,
                new DocumentSearchRequest("合并", "sheet:合并!A1:B2", 8, "", 2000));
        assertTrue(limited.hits().stream().allMatch(h -> h.location().startsWith("sheet:合并!")), limited.hits().toString());
        assertTrue(limited.hits().stream().noneMatch(h -> "工作表名".equals(h.kind())));
        assertTrue(error(() -> ADAPTER.search(rich, DocumentFormat.ODS,
                new DocumentSearchRequest("合并", "", 2, "bogus", 2000))).contains("游标"));
    }

    @Test
    void repeatedAndMergedExpansionAndWriteRejections(@TempDir Path dir) throws Exception {
        Path rich = OdsFixtures.writeOdsRich(dir);
        DocumentReadResult repeated = ADAPTER.read(rich, DocumentFormat.ODS,
                DocumentReadRequest.range("sheet:重复!A1:C3", 3000));
        assertEquals(3, repeated.fragments().size());
        assertEquals("A1=重复 | B1=重复 | C1=重复", repeated.fragments().get(0).body());
        assertEquals("A2=重复 | B2=重复 | C2=重复", repeated.fragments().get(1).body());
        assertEquals("A3=甲 | B3=乙 | C3=丙", repeated.fragments().get(2).body());
        DocumentReadResult merged = ADAPTER.read(rich, DocumentFormat.ODS,
                DocumentReadRequest.range("sheet:合并!A1:C3", 3000));
        String mergedBody = allBodies(merged);
        assertTrue(mergedBody.contains("A1=合并标题"), mergedBody);
        assertTrue(mergedBody.contains("C1=右"), mergedBody);
        assertTrue(mergedBody.contains("A2=纵向"), mergedBody);
        assertFalse(mergedBody.contains("B1="), mergedBody);
        assertFalse(mergedBody.contains("A3="), mergedBody);

        // 重复行、合并源、被覆盖区域都明确拒绝。
        assertTrue(error(() -> ADAPTER.mutate(rich, dir.resolve("r1.ods"), DocumentFormat.ODS,
                request("set_cell", "rich.ods", "sheet:重复!A1", "重复", "改", values("valueType", "text"), List.of()), List.of()))
                .contains("重复行"));
        assertTrue(error(() -> ADAPTER.mutate(rich, dir.resolve("r2.ods"), DocumentFormat.ODS,
                request("set_cell", "rich.ods", "sheet:合并!A1", "合并标题", "改", values("valueType", "text"), List.of()), List.of()))
                .contains("合并"));
        assertTrue(error(() -> ADAPTER.mutate(rich, dir.resolve("r3.ods"), DocumentFormat.ODS,
                request("set_cell", "rich.ods", "sheet:合并!B1", "", "改", values("valueType", "text"), List.of()), List.of()))
                .contains("合并区域"));
        // 非重复、非合并单元格可写，合并区域与其它表保持不变。
        Path out = dir.resolve("merged-cell.ods");
        DocumentMutationDraft draft = ADAPTER.mutate(rich, out, DocumentFormat.ODS,
                request("set_cell", "rich.ods", "sheet:合并!C2", "C2", "C2 改", values("valueType", "text"), List.of()), List.of());
        assertTrue(draft.invariants().stream().anyMatch(i -> i.contains("合并区域未变化")), draft.invariants().toString());
        DocumentReadResult after = ADAPTER.read(out, DocumentFormat.ODS, DocumentReadRequest.range("sheet:合并!A1:C3", 3000));
        String afterBody = allBodies(after);
        assertTrue(afterBody.contains("C2=C2 改"), afterBody);
        assertTrue(afterBody.contains("A1=合并标题"), afterBody);
        assertTrue(afterBody.contains("A2=纵向"), afterBody);
        assertEquals("A1=重复 | B1=重复 | C1=重复", ADAPTER.read(out, DocumentFormat.ODS,
                DocumentReadRequest.range("sheet:重复!A1:C1", 2000)).fragments().get(0).body());
    }

    @Test
    void readPaginationWithinBudgetAndSearchContinuation(@TempDir Path dir) throws Exception {
        Path many = OdsFixtures.writeOdsManyRows(dir, 300);
        DocumentReadResult first = ADAPTER.read(many, DocumentFormat.ODS, DocumentReadRequest.range("sheet:大表", 500));
        assertFalse(first.complete());
        assertNotNull(first.continuation());
        List<String> bodies = new ArrayList<>();
        String cursor = first.continuation();
        int pages = 0;
        DocumentFragment firstFragment = first.fragments().get(0);
        while (true) {
            DocumentReadResult page = pages == 0 ? first
                    : ADAPTER.read(many, DocumentFormat.ODS, DocumentReadRequest.continuation(cursor, 500));
            int total = page.fragments().stream().mapToInt(f -> f.body().length()).sum();
            assertTrue(total <= 500, "每页正文不超过 maxChars，实际 " + total);
            for (DocumentFragment fragment : page.fragments()) {
                bodies.add(fragment.body());
            }
            pages++;
            if (page.complete()) {
                assertNull(page.continuation());
                break;
            }
            cursor = page.continuation();
            assertNotNull(cursor);
            assertTrue(pages < 50);
        }
        java.util.Set<Integer> rowsSeen = new java.util.TreeSet<>();
        for (String body : bodies) {
            java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("^[A-Z]+(\\d+)=").matcher(body);
            assertTrue(matcher.find(), "片段应以单元格坐标开头: " + body);
            rowsSeen.add(Integer.parseInt(matcher.group(1)));
        }
        assertEquals(300, rowsSeen.size(), "300 行应全部出现，不丢行不重行；行内按单元格切分允许同页多片段");
        assertEquals(1, (int) ((java.util.TreeSet<Integer>) rowsSeen).first());
        assertEquals(300, (int) ((java.util.TreeSet<Integer>) rowsSeen).last());
        String joined = String.join("\n", bodies);
        assertTrue(joined.contains("A1=行1 | B1=1"));
        assertTrue(joined.contains("A300=行300 | B300=300"));
        assertTrue(pages > 5);
        assertTrue(firstFragment.body().startsWith("A1=行1"));

        // 超长单格 @offset 续读（用长文本表）。
        Path longCell = dir.resolve("long-cell.ods");
        String longText = "长".repeat(1200);
        ADAPTER.mutate(null, longCell, DocumentFormat.ODS,
                request("create", "long-cell.ods", "", null,
                        "{\"sheets\":[{\"name\":\"长\",\"rows\":[[\"" + longText + "\"]]}]}", Map.of(), List.of()), List.of());
        DocumentReadResult part = ADAPTER.read(longCell, DocumentFormat.ODS,
                DocumentReadRequest.range("sheet:长!A1", 500));
        assertFalse(part.complete());
        assertTrue(part.fragments().get(0).body().startsWith("A1=长长长"));
        StringBuilder collected = new StringBuilder(part.fragments().get(0).body());
        cursor = part.continuation();
        while (cursor != null) {
            DocumentReadResult page = ADAPTER.read(longCell, DocumentFormat.ODS, DocumentReadRequest.continuation(cursor, 500));
            for (DocumentFragment fragment : page.fragments()) {
                collected.append(fragment.body());
            }
            cursor = page.continuation();
        }
        assertEquals("A1=" + longText, collected.toString());
        DocumentReadResult offset = ADAPTER.read(longCell, DocumentFormat.ODS,
                DocumentReadRequest.range("sheet:长!A1@600", 2000));
        assertTrue(offset.complete());
        assertEquals(longText.substring(600), offset.fragments().get(0).body(), "@offset 从单元格显示值内部切片，不重复标签");
        assertTrue(error(() -> ADAPTER.read(longCell, DocumentFormat.ODS,
                DocumentReadRequest.range("sheet:长!A1@99999", 2000))).contains("超出"));
        assertTrue(error(() -> ADAPTER.read(longCell, DocumentFormat.ODS,
                DocumentReadRequest.range("sheet:长!A1:B2@10", 2000))).contains("单个单元格"));

        // 续搜：A 列“行3”“行30”..“行39”“行300”共 12 处命中，每页 5 个，分 3 次返回。
        DocumentSearchResult searchFirst = ADAPTER.search(many, DocumentFormat.ODS,
                new DocumentSearchRequest("行3", "", 5, "", 1000));
        assertFalse(searchFirst.complete());
        List<DocumentSearchHit> collectedHits = new ArrayList<>(searchFirst.hits());
        String searchCursor = searchFirst.continuation();
        int rounds = 1;
        while (searchCursor != null) {
            DocumentSearchResult next = ADAPTER.search(many, DocumentFormat.ODS,
                    new DocumentSearchRequest("行3", "", 5, searchCursor, 1000));
            assertTrue(next.hits().size() <= 5);
            collectedHits.addAll(next.hits());
            searchCursor = next.continuation();
            rounds++;
            assertTrue(rounds < 10);
        }
        assertEquals(12, collectedHits.size());
        assertEquals(3, rounds);
        assertEquals("sheet:大表!A3", collectedHits.get(0).location());
        for (DocumentSearchHit hit : collectedHits) {
            DocumentReadResult read = ADAPTER.read(many, DocumentFormat.ODS, DocumentReadRequest.range(hit.location(), 2000));
            assertTrue(read.fragments().get(0).body().contains("行3"), hit.location());
        }
    }

    @Test
    void securityAndVisualRejection(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("src.ods");
        ADAPTER.mutate(null, source, DocumentFormat.ODS,
                request("create", "src.ods", "", null, "{\"sheets\":[{\"name\":\"数据\",\"rows\":[[\"a\"]]}]}", Map.of(), List.of()), List.of());
        Path wrongMime = OdfFixtures.badMimetype(source, dir.resolve("wrong.ods"),
                "application/vnd.oasis.opendocument.text");
        assertTrue(error(() -> ADAPTER.inspect(wrongMime, DocumentFormat.ODS)).contains("mimetype"));
        Path encrypted = OdfFixtures.encryptManifest(source, dir.resolve("encrypted.ods"));
        assertTrue(error(() -> ADAPTER.inspect(encrypted, DocumentFormat.ODS)).contains("已加密"));
        Path active = OdfFixtures.addActiveContent(source, dir.resolve("active.ods"));
        DocumentInspection activeInspection = ADAPTER.inspect(active, DocumentFormat.ODS);
        assertTrue(activeInspection.activeContent());
        assertTrue(error(() -> ADAPTER.mutate(active, dir.resolve("x.ods"), DocumentFormat.ODS,
                request("append_row", "active.ods", "sheet:数据", null, null, Map.of(), List.of("x")), List.of())).contains("活动内容"));
        Path corrupt = OdfFixtures.badContentXml(source, dir.resolve("corrupt.ods"));
        assertThrows(SprigException.class, () -> ADAPTER.inspect(corrupt, DocumentFormat.ODS));
        Path fake = dir.resolve("fake.ods");
        Files.writeString(fake, "not a spreadsheet");
        assertTrue(error(() -> ADAPTER.inspect(fake, DocumentFormat.ODS)).contains("不是有效"));
        assertTrue(error(() -> ADAPTER.renderVisual(source, DocumentFormat.ODS,
                DocumentVisualRequest.parse("image:1"))).contains("不支持视觉渲染"));
    }
}
