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
class OdfSheetWriteTest {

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
    void setCellOldValueFormulaGuardAndTypes(@TempDir Path dir) throws Exception {
        Path base = dir.resolve("base.ods");
        String json = "{\"sheets\":[{\"name\":\"数据\",\"rows\":[[\"姓名\",\"成绩\",\"公式\"],[\"张三\",90,null],[\"李四\",80,null]]}]}";
        ADAPTER.mutate(null, base, DocumentFormat.ODS,
                request("create", "base.ods", "", null, json, Map.of(), List.of()), List.of());

        assertTrue(error(() -> ADAPTER.mutate(base, dir.resolve("x.ods"), DocumentFormat.ODS,
                request("set_cell", "base.ods", "sheet:数据!B2", null, "95", values("valueType", "number"), List.of()), List.of()))
                .contains("expectedOldValue"));
        assertTrue(error(() -> ADAPTER.mutate(base, dir.resolve("x.ods"), DocumentFormat.ODS,
                request("set_cell", "base.ods", "sheet:数据!B2", "91", "95", values("valueType", "number"), List.of()), List.of()))
                .contains("不一致"));
        assertTrue(error(() -> ADAPTER.mutate(base, dir.resolve("x.ods"), DocumentFormat.ODS,
                request("set_cell", "base.ods", "sheet:数据!B2", "90", "abc", values("valueType", "number"), List.of()), List.of()))
                .contains("合法数字"));
        assertTrue(error(() -> ADAPTER.mutate(base, dir.resolve("x.ods"), DocumentFormat.ODS,
                request("set_cell", "base.ods", "sheet:数据!B2", "90", "yes", values("valueType", "boolean"), List.of()), List.of()))
                .contains("true 或 false"));
        assertTrue(error(() -> ADAPTER.mutate(base, dir.resolve("x.ods"), DocumentFormat.ODS,
                request("set_cell", "base.ods", "sheet:数据!B2", "90", "95", values("valueType", "date"), List.of()), List.of()))
                .contains("valueType"));
        assertTrue(error(() -> ADAPTER.mutate(base, dir.resolve("x.ods"), DocumentFormat.ODS,
                request("set_cell", "base.ods", "sheet:数据!B2", "90", "=SUM(Sheet1.B2)", values("valueType", "formula"), List.of()), List.of()))
                .contains("公式"));
        assertTrue(error(() -> ADAPTER.mutate(base, dir.resolve("x.ods"), DocumentFormat.ODS,
                request("set_cell", "base.ods", "sheet:数据!B9", "", "x", values("valueType", "text"), List.of()), List.of()))
                .contains("不存在"));

        // number
        Path num = dir.resolve("num.ods");
        ADAPTER.mutate(base, num, DocumentFormat.ODS,
                request("set_cell", "base.ods", "sheet:数据!B2", "90", "95", values("valueType", "number"), List.of()), List.of());
        OdsSheet.Located numCell = locate(num, "数据", 2, 2);
        assertEquals("95", numCell.display());
        assertEquals("float", OdfDom.attr(numCell.cell(), OdfDom.NS_OFFICE, "value-type"));
        assertEquals("95", OdfDom.attr(numCell.cell(), OdfDom.NS_OFFICE, "value"));
        assertNull(numCell.formula());

        // boolean
        Path bool = dir.resolve("bool.ods");
        ADAPTER.mutate(num, bool, DocumentFormat.ODS,
                request("set_cell", "num.ods", "sheet:数据!C2", "", "true", values("valueType", "boolean"), List.of()), List.of());
        OdsSheet.Located boolCell = locate(bool, "数据", 2, 3);
        assertEquals("TRUE", boolCell.display());
        assertEquals("boolean", OdfDom.attr(boolCell.cell(), OdfDom.NS_OFFICE, "value-type"));
        assertEquals("true", OdfDom.attr(boolCell.cell(), OdfDom.NS_OFFICE, "boolean-value"));

        // text 不能变成公式：以 = 开头的文本按字面存储。
        Path literal = dir.resolve("literal.ods");
        ADAPTER.mutate(bool, literal, DocumentFormat.ODS,
                request("set_cell", "bool.ods", "sheet:数据!C3", "", "=SUM(B2:B3)", values("valueType", "text"), List.of()), List.of());
        OdsSheet.Located literalCell = locate(literal, "数据", 3, 3);
        assertEquals("=SUM(B2:B3)", literalCell.display());
        assertNull(literalCell.formula());
        assertEquals("string", OdfDom.attr(literalCell.cell(), OdfDom.NS_OFFICE, "value-type"));
        DocumentReadResult literalRead = ADAPTER.read(literal, DocumentFormat.ODS,
                DocumentReadRequest.range("sheet:数据!C3", 2000));
        assertFalse(literalRead.fragments().get(0).body().contains("公式 of:="), literalRead.fragments().get(0).body());
        assertTrue(literalRead.fragments().get(0).body().contains("=SUM(B2:B3)"));

        // 非公式单元格可用 valueType=formula 写入公式（旧值=显示值）。
        Path formula = dir.resolve("formula.ods");
        DocumentMutationDraft formulaDraft = ADAPTER.mutate(literal, formula, DocumentFormat.ODS,
                request("set_cell", "literal.ods", "sheet:数据!C2", "TRUE", "=SUM(B2:B3)", values("valueType", "formula"), List.of()), List.of());
        assertTrue(formulaDraft.warnings().stream().anyMatch(w -> w.contains("公式缓存可能失效")), formulaDraft.warnings().toString());
        OdsSheet.Located formulaCell = locate(formula, "数据", 2, 3);
        assertEquals("of:=SUM([.B2:.B3])", formulaCell.formula());
        assertNull(OdfDom.attr(formulaCell.cell(), OdfDom.NS_OFFICE, "value-type"));
        assertTrue(formulaCell.display().isEmpty());
        DocumentReadResult formulaRead = ADAPTER.read(formula, DocumentFormat.ODS,
                DocumentReadRequest.range("sheet:数据!C2", 2000));
        assertTrue(formulaRead.fragments().get(0).body().contains("公式 of:=SUM([.B2:.B3]) ｜缓存 无"), formulaRead.fragments().get(0).body());

        // 公式单元格默认不覆盖；仅 valueType=formula 且旧值等于公式原文可重写。
        assertTrue(error(() -> ADAPTER.mutate(formula, dir.resolve("x.ods"), DocumentFormat.ODS,
                request("set_cell", "formula.ods", "sheet:数据!C2", "of:=SUM([.B2:.B3])", "文本", values("valueType", "text"), List.of()), List.of()))
                .contains("默认不覆盖"));
        assertTrue(error(() -> ADAPTER.mutate(formula, dir.resolve("x.ods"), DocumentFormat.ODS,
                request("set_cell", "formula.ods", "sheet:数据!C2", "TRUE", "=B2*2", values("valueType", "formula"), List.of()), List.of()))
                .contains("不一致"));
        Path formula2 = dir.resolve("formula-2.ods");
        ADAPTER.mutate(formula, formula2, DocumentFormat.ODS,
                request("set_cell", "formula.ods", "sheet:数据!C2", "of:=SUM([.B2:.B3])", "=SUM(B2:B3)*2", values("valueType", "formula"), List.of()), List.of());
        OdsSheet.Located formulaCell2 = locate(formula2, "数据", 2, 3);
        assertEquals("of:=SUM([.B2:.B3])*2", formulaCell2.formula());
        assertEquals("95", locate(formula2, "数据", 2, 2).display(), "非目标单元格 B2(95) 不应变化");

        // 行尾补齐空单元格后写入 D4（原行只有 A-C 三列）。
        Path out = dir.resolve("append-col.ods");
        DocumentMutationDraft gapDraft = ADAPTER.mutate(formula2, out, DocumentFormat.ODS,
                request("set_cell", "formula-2.ods", "sheet:数据!D2", "", "备注", values("valueType", "text"), List.of()), List.of());
        assertTrue(gapDraft.warnings().stream().anyMatch(w -> w.contains("行尾")), gapDraft.warnings().toString());
        DocumentReadResult gapRead = ADAPTER.read(out, DocumentFormat.ODS, DocumentReadRequest.range("sheet:数据!A2:D2", 3000));
        assertTrue(gapRead.fragments().get(0).body().contains("D2=备注"), gapRead.fragments().get(0).body());
    }

    @Test
    void appendRowAutoExplicitTypesAndFormulaCache(@TempDir Path dir) throws Exception {
        Path base = dir.resolve("base.ods");
        String json = "{\"sheets\":[{\"name\":\"数据\",\"rows\":[[\"姓名\",\"成绩\"],[\"张三\",90],[\"李四\",80]]}]}";
        ADAPTER.mutate(null, base, DocumentFormat.ODS,
                request("create", "base.ods", "", null, json, Map.of(), List.of()), List.of());
        assertTrue(error(() -> ADAPTER.mutate(base, dir.resolve("x.ods"), DocumentFormat.ODS,
                request("append_row", "base.ods", "sheet:数据!A1", null, null, Map.of(), List.of("x")), List.of())).contains("不含"));
        assertTrue(error(() -> ADAPTER.mutate(base, dir.resolve("x.ods"), DocumentFormat.ODS,
                request("append_row", "base.ods", "sheet:数据", null, null, Map.of(), List.of()), List.of())).contains("rowValues"));
        assertTrue(error(() -> ADAPTER.mutate(base, dir.resolve("x.ods"), DocumentFormat.ODS,
                request("append_row", "base.ods", "sheet:数据", null, null, values("valueType", "number"), List.of("abc")), List.of()))
                .contains("合法数字"));

        Path auto = dir.resolve("auto.ods");
        DocumentMutationDraft autoDraft = ADAPTER.mutate(base, auto, DocumentFormat.ODS,
                request("append_row", "base.ods", "sheet:数据", null, null, Map.of(),
                        List.of("王五", "88", "true", "=SUM(B2:B3)")), List.of());
        assertTrue(autoDraft.summary().contains("追加第 4 行"), autoDraft.summary());
        assertTrue(autoDraft.warnings().stream().anyMatch(w -> w.contains("valueType=auto")), autoDraft.warnings().toString());
        assertTrue(autoDraft.warnings().stream().anyMatch(w -> w.contains("公式缓存可能失效")), autoDraft.warnings().toString());
        assertEquals("王五", locate(auto, "数据", 4, 1).display());
        assertEquals("string", OdfDom.attr(locate(auto, "数据", 4, 2).cell(), OdfDom.NS_OFFICE, "value-type"), "auto 下 88 按文本");
        assertEquals("true", locate(auto, "数据", 4, 3).display());
        assertEquals("string", OdfDom.attr(locate(auto, "数据", 4, 3).cell(), OdfDom.NS_OFFICE, "value-type"));
        OdsSheet.Located appendedFormula = locate(auto, "数据", 4, 4);
        assertEquals("of:=SUM([.B2:.B3])", appendedFormula.formula());
        assertTrue(appendedFormula.display().isEmpty());
        DocumentReadResult autoRead = ADAPTER.read(auto, DocumentFormat.ODS, DocumentReadRequest.range("sheet:数据!A4:D4", 3000));
        String autoBody = autoRead.fragments().get(0).body();
        assertTrue(autoBody.contains("A4=王五 | B4=88 | C4=true"), autoBody);
        assertTrue(autoBody.contains("D4=（未计算） ｜公式 of:=SUM([.B2:.B3]) ｜缓存 无"), autoBody);

        Path numbers = dir.resolve("numbers.ods");
        ADAPTER.mutate(auto, numbers, DocumentFormat.ODS,
                request("append_row", "auto.ods", "sheet:数据", null, null, values("valueType", "number"), List.of("1.5", "2")), List.of());
        OdsSheet.Located n1 = locate(numbers, "数据", 5, 1);
        OdsSheet.Located n2 = locate(numbers, "数据", 5, 2);
        assertEquals("float", OdfDom.attr(n1.cell(), OdfDom.NS_OFFICE, "value-type"));
        assertEquals("1.5", OdfDom.attr(n1.cell(), OdfDom.NS_OFFICE, "value"));
        assertEquals("2", n2.display());
        assertEquals("float", OdfDom.attr(n2.cell(), OdfDom.NS_OFFICE, "value-type"));

        Path bools = dir.resolve("bools.ods");
        ADAPTER.mutate(numbers, bools, DocumentFormat.ODS,
                request("append_row", "numbers.ods", "sheet:数据", null, null, values("valueType", "boolean"), List.of("true", "FALSE")), List.of());
        OdsSheet.Located b1 = locate(bools, "数据", 6, 1);
        OdsSheet.Located b2 = locate(bools, "数据", 6, 2);
        assertEquals("boolean", OdfDom.attr(b1.cell(), OdfDom.NS_OFFICE, "value-type"));
        assertEquals("true", OdfDom.attr(b1.cell(), OdfDom.NS_OFFICE, "boolean-value"));
        assertEquals("FALSE", b2.display());
        assertEquals("false", OdfDom.attr(b2.cell(), OdfDom.NS_OFFICE, "boolean-value"));

        Path texts = dir.resolve("texts.ods");
        DocumentMutationDraft textDraft = ADAPTER.mutate(bools, texts, DocumentFormat.ODS,
                request("append_row", "bools.ods", "sheet:数据", null, null, values("valueType", "text"), List.of("=1+1", "FALSE")), List.of());
        OdsSheet.Located t1 = locate(texts, "数据", 7, 1);
        assertEquals("=1+1", t1.display());
        assertNull(t1.formula());
        assertEquals("string", OdfDom.attr(t1.cell(), OdfDom.NS_OFFICE, "value-type"));
        assertTrue(!textDraft.warnings().stream().anyMatch(w -> w.contains("valueType=auto")), textDraft.warnings().toString());
        DocumentReadResult all = ADAPTER.read(texts, DocumentFormat.ODS, DocumentReadRequest.range("sheet:数据", 4000));
        assertEquals(7, all.fragments().size());
        assertEquals("A1=姓名 | B1=成绩", all.fragments().get(0).body());
        assertEquals("A2=张三 | B2=90", all.fragments().get(1).body());
        assertEquals("A3=李四 | B3=80", all.fragments().get(2).body());
        assertTrue(all.fragments().get(3).body().startsWith("A4=王五 | B4=88 | C4=true | D4=（未计算） ｜公式 of:=SUM([.B2:.B3])"), all.fragments().get(3).body());
    }

    @Test
    void appendRowSplitsTrailingBlankRowAndChecksBudget(@TempDir Path dir) throws Exception {
        Path hugeTail = OdsFixtures.writeOdsHugeEmptyTail(dir);
        DocumentInspection inspection = ADAPTER.inspect(hugeTail, DocumentFormat.ODS);
        assertEquals("sheet:尾行!A1:D20", inspection.defaultLocation());
        assertTrue(inspection.excerpt().contains("A1:B1"), inspection.excerpt());
        DocumentReadResult before = ADAPTER.read(hugeTail, DocumentFormat.ODS, DocumentReadRequest.range("sheet:尾行", 2000));
        assertEquals(1, before.fragments().size());
        assertEquals("A1=甲 | B1=1", before.fragments().get(0).body());
        // 位于巨大空白重复行的 set_cell 被明确拒绝。
        assertTrue(error(() -> ADAPTER.mutate(hugeTail, dir.resolve("x.ods"), DocumentFormat.ODS,
                request("set_cell", "huge-tail.ods", "sheet:尾行!A3", "", "x", values("valueType", "text"), List.of()), List.of()))
                .contains("重复行"));

        Path appended = dir.resolve("tail-appended.ods");
        DocumentMutationDraft draft = ADAPTER.mutate(hugeTail, appended, DocumentFormat.ODS,
                request("append_row", "huge-tail.ods", "sheet:尾行", null, null, values("valueType", "auto"), List.of("乙", "2")), List.of());
        assertTrue(draft.warnings().stream().anyMatch(w -> w.contains("拆分重复空白行")), draft.warnings().toString());
        assertTrue(draft.summary().contains("追加第 2 行"), draft.summary());
        DocumentReadResult after = ADAPTER.read(appended, DocumentFormat.ODS, DocumentReadRequest.range("sheet:尾行", 2000));
        assertEquals(2, after.fragments().size());
        assertEquals("A1=甲 | B1=1", after.fragments().get(0).body());
        assertEquals("A2=乙 | B2=2", after.fragments().get(1).body());
        assertEquals("乙", locate(appended, "尾行", 2, 1).display());
        // 新行已显式化，可以 set_cell；下一行仍处于重复空白行，拒绝。
        Path edited = dir.resolve("tail-edited.ods");
        ADAPTER.mutate(appended, edited, DocumentFormat.ODS,
                request("set_cell", "tail-appended.ods", "sheet:尾行!A2", "乙", "乙改", values("valueType", "text"), List.of()), List.of());
        assertEquals("乙改", locate(edited, "尾行", 2, 1).display());
        assertTrue(error(() -> ADAPTER.mutate(edited, dir.resolve("x.ods"), DocumentFormat.ODS,
                request("set_cell", "tail-edited.ods", "sheet:尾行!A3", "", "x", values("valueType", "text"), List.of()), List.of()))
                .contains("重复行"));

        Path budget = OdsFixtures.writeOdsRepeatedContent(dir, "预算", 20_001, 1);
        assertTrue(error(() -> ADAPTER.mutate(budget, dir.resolve("x.ods"), DocumentFormat.ODS,
                request("append_row", "预算-20001-1.ods", "sheet:重复", null, null, Map.of(), List.of("x")), List.of()))
                .contains("写入预算"));
        assertTrue(error(() -> ADAPTER.inspect(OdsFixtures.writeOdsRepeatedContent(dir, "超行", 100_001, 1), DocumentFormat.ODS))
                .contains("行上限"));
        assertTrue(error(() -> ADAPTER.inspect(OdsFixtures.writeOdsRepeatedContent(dir, "超列", 1, 10_001), DocumentFormat.ODS))
                .contains("列上限"));
    }

}
