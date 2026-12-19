package com.sprig.document.odf;

import com.fasterxml.jackson.databind.JsonNode;
import com.sprig.application.DocumentAdapter;
import com.sprig.application.SprigException;
import com.sprig.document.support.TextSlicing;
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
import com.sprig.domain.document.DocumentVisualResult;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * ODS 适配器：工作表概览/范围/续读、按显示值/公式/表名检索、新建、set_cell 与 append_row。
 * 读取按行扫描 DOM，只有内容单元格进入分页；空白重复尾行不展开对象，内容超限则拒绝。
 */
public final class OdfSheetAdapter implements DocumentAdapter {

    private static final Set<DocumentFormat> FORMATS = Set.of(DocumentFormat.ODS);
    private static final String CURSOR = "ods1.";
    private static final List<String> READ_MISSING = List.of(
            "公式的显示值与缓存值来自文档上次保存时的计算结果，可能已失效；本适配器不计算公式，修改后请在表格软件中重新计算",
            "未读取批注、绘图对象、数据透视表、条件格式与图表；合并单元格仅在左上角输出内容，被覆盖位置为空",
            "空单元格不逐格输出；使用 sheet:名称 读取整表使用范围，或用 sheet:名称!A1:D20 读取指定范围");

    @Override
    public Set<DocumentFormat> formats() {
        return FORMATS;
    }

    @Override
    public DocumentInspection inspect(Path file, DocumentFormat format) {
        requireFormat(format);
        try (OdfContainer.Loaded loaded = OdfContainer.open(file, OdfKind.ODS)) {
            OdsBook book = OdsBook.build(loaded);
            List<String> warnings = new ArrayList<>();
            List<String> missing = new ArrayList<>(READ_MISSING);
            if (loaded.activeContent()) {
                warnings.add("文档包含宏、脚本或其他活动内容，已标记 activeContent；禁止修改与导入");
            }
            if (book.size() == 0) {
                warnings.add("工作簿不包含任何工作表");
                missing.add("工作簿没有工作表，无法读取或写入单元格");
            }
            int formulas = book.formulaCount();
            if (formulas > 0) {
                warnings.add("包含 " + formulas + " 个公式单元格：显示值与缓存值来自上次保存，可能已失效；修改后需在表格软件中重新计算");
            }
            if (book.names().stream().distinct().count() != book.size()) {
                warnings.add("存在重名工作表，按名称定位会失败；请先重命名为唯一名称");
            }
            String defaultLocation = "";
            String preview = "";
            if (book.size() > 0) {
                OdsSheet first = book.sheet(0);
                defaultLocation = "sheet:" + first.name() + "!A1:D20";
                preview = preview(book, first);
            }
            StringBuilder excerpt = new StringBuilder("工作表 ").append(book.size()).append(" 个");
            if (book.size() > 0) {
                excerpt.append("：").append(String.join("、", book.names())).append("；").append(preview);
            }
            boolean hasText = false;
            for (OdsSheet sheet : book.sheets()) {
                if (sheet.layout().contentCells() > 0) {
                    hasText = true;
                    break;
                }
            }
            return new DocumentInspection(format, file.getFileName().toString(), sizeOf(file), book.size(),
                    loaded.activeContent(), hasText, defaultLocation, TextSlicing.singleLine(excerpt.toString(), 160),
                    warnings, missing);
        }
    }

    private static String preview(OdsBook book, OdsSheet first) {
        OdsSheet.Layout layout = first.layout();
        StringBuilder preview = new StringBuilder(first.name()).append(' ').append(layout.usedRange());
        if (layout.empty()) {
            preview.append("（空）");
            return preview.toString();
        }
        List<String> cells = new ArrayList<>();
        for (OdsSheet.RowContent row : first.contentRows(1, 1, Math.min(layout.usedRows(), 5), Math.min(layout.usedCols(), 10))) {
            for (OdsSheet.ContentCell cell : row.cells()) {
                if (cells.size() >= 6) {
                    break;
                }
                cells.add(cell.label() + "=" + TextSlicing.singleLine(cell.rendered(), 40));
            }
            if (cells.size() >= 6) {
                break;
            }
        }
        if (cells.isEmpty()) {
            preview.append("（空）");
        } else {
            preview.append("：").append(String.join(" | ", cells)).append(" …");
        }
        return preview.toString();
    }

    @Override
    public DocumentReadResult read(Path file, DocumentFormat format, DocumentReadRequest request) {
        requireFormat(format);
        try (OdfContainer.Loaded loaded = OdfContainer.open(file, OdfKind.ODS)) {
            OdsBook book = OdsBook.build(loaded);
            String title = file.getFileName().toString();
            if (request.mode() == DocumentReadRequest.Mode.CONTINUE) {
                return continueRead(loaded, book, request, title);
            }
            if (request.mode() == DocumentReadRequest.Mode.OVERVIEW) {
                return overview(loaded, book, file, request.maxChars(), title);
            }
            if (request.location().isBlank()) {
                throw new SprigException("RANGE 读取需要 location：sheet:工作表名!A1:D20 或 sheet:工作表名");
            }
            OdsLocations.Parsed parsed = OdsLocations.parse(request.location());
            OdsSheet sheet = book.require(parsed.sheetName());
            OdsLocations.Range range = OdsLocations.parseRange(parsed.refPart(), sheet.layout(), request.location());
            return rangeRead(book, sheet, range, request.location(), request.maxChars(), title,
                    range.startRow(), range.startCol(), range.offset(), false);
        }
    }

    // ---------------------------------------------------------------- 概览与范围读取

    private static List<String> overviewLines(OdfContainer.Loaded loaded, OdsBook book, Path file) {
        List<String> lines = new ArrayList<>();
        lines.add("文档：" + file.getFileName() + "（ODS，OpenDocument 电子表格）");
        lines.add("工作表：" + book.size() + " 个" + (book.size() > 0 ? "（" + String.join("、", book.names()) + "）" : ""));
        int totalCells = 0;
        int totalFormulas = 0;
        for (OdsSheet sheet : book.sheets()) {
            OdsSheet.Layout layout = sheet.layout();
            totalCells += layout.contentCells();
            totalFormulas += layout.formulaCount();
        }
        lines.add("有内容单元格：" + totalCells + " 个；公式单元格：" + totalFormulas + " 个"
                + (totalFormulas > 0 ? "（缓存值来自上次保存，可能已失效）" : ""));
        for (OdsSheet sheet : book.sheets()) {
            OdsSheet.Layout layout = sheet.layout();
            StringBuilder line = new StringBuilder("- sheet:").append(sheet.name()).append("：使用范围 ")
                    .append(layout.usedRange()).append("；有内容单元格 ").append(layout.contentCells())
                    .append(" 个；公式 ").append(layout.formulaCount()).append(" 个；合并 ")
                    .append(layout.merges()).append(" 处");
            List<String> samples = new ArrayList<>();
            if (!layout.empty()) {
                for (OdsSheet.RowContent row : sheet.contentRows(1, 1, Math.min(layout.usedRows(), 3),
                        Math.min(layout.usedCols(), 8))) {
                    for (OdsSheet.ContentCell cell : row.cells()) {
                        if (samples.size() >= 4) {
                            break;
                        }
                        samples.add(cell.label() + "=" + TextSlicing.singleLine(cell.rendered(), 36));
                    }
                    if (samples.size() >= 4) {
                        break;
                    }
                }
            }
            if (!samples.isEmpty()) {
                line.append("；预览：").append(String.join(" | ", samples));
            }
            lines.add(line.toString());
        }
        if (book.size() == 0) {
            lines.add("（工作簿不包含任何工作表）");
        }
        lines.add("定位提示：sheet:<名称> 读取整表使用范围；sheet:<名称>!A1:D20 读取指定范围；超长单格用 sheet:<名称>!B7@offset 续读");
        lines.add("写入提示：set_cell 用 sheet:<名称>!C8 且 expectedOldValue 必填；追加行用 append_row + rowValues");
        return lines;
    }

    private static DocumentReadResult overview(OdfContainer.Loaded loaded, OdsBook book, Path file, int maxChars,
                                               String title) {
        List<String> lines = overviewLines(loaded, book, file);
        OdfPaging.LinePage page = OdfPaging.pageLines(lines, 0, 0, maxChars);
        String continuation = page.complete() ? null
                : OdfCursor.encode(CURSOR, "k", "o", "l", page.nextLine(), "o", page.nextOffset());
        String coverage = "工作簿概览（工作表 " + book.size() + " 个）"
                + (page.complete() ? "；已全部返回" : "；概览未读完，请按 continuation 续读");
        DocumentFragment fragment = new DocumentFragment("overview", page.body(), "OUTLINE", List.of(), page.complete());
        return new DocumentReadResult(DocumentFormat.ODS, "", title, coverage, page.complete(), continuation,
                List.of(fragment), READ_MISSING);
    }

    private static String rangeLabel(OdsSheet sheet, OdsLocations.Range range) {
        if (range.whole()) {
            return "sheet:" + sheet.name();
        }
        String start = OdfDom.coord(range.startRow(), range.startCol());
        String end = OdfDom.coord(range.endRow(), range.endCol());
        return "sheet:" + sheet.name() + "!" + start + (start.equals(end) ? "" : ":" + end)
                + (range.offset() > 0 ? "@" + range.offset() : "");
    }

    private static DocumentReadResult rangeRead(OdsBook book, OdsSheet sheet, OdsLocations.Range range,
                                                String requestedLocation, int maxChars, String title,
                                                int fromRow, int fromCol, int fromOffset, boolean continuationCall) {
        OdsSheet.Layout layout = sheet.layout();
        if (range.emptySheet()) {
            String body = "（该工作表没有有内容的单元格）";
            DocumentFragment fragment = new DocumentFragment("sheet:" + sheet.name(), body, "TEXT_LAYER", List.of(), true);
            return new DocumentReadResult(DocumentFormat.ODS, "", title,
                    "sheet:" + sheet.name() + "（空工作表；使用范围 " + layout.usedRange() + "）", true, null,
                    List.of(fragment), READ_MISSING);
        }
        List<OdfPaging.CellUnit> units = OdfPaging.flatten(sheet.readRows(range.startRow(), range.startCol(),
                range.endRow(), range.endCol()));
        String prefix = "sheet:" + sheet.name() + "!";
        if (units.isEmpty()) {
            if (range.offset() > 0) {
                throw new SprigException("单元格 " + OdfDom.coord(range.startRow(), range.startCol())
                        + " 没有内容，无法从偏移量 " + range.offset() + " 续读");
            }
            DocumentFragment fragment = new DocumentFragment(requestedLocation.trim(),
                    range.whole() ? "（该工作表没有可读取的内容）" : "（该范围内没有有内容的单元格）",
                    "TEXT_LAYER", List.of(), true);
            return new DocumentReadResult(DocumentFormat.ODS, "", title,
                    rangeLabel(sheet, range) + "（工作表使用范围 " + layout.usedRange() + "）；范围内没有内容", true, null,
                    List.of(fragment), READ_MISSING);
        }
        OdfPaging.CellUnit fromUnit = units.stream()
                .filter(u -> u.row() == fromRow && u.col() == fromCol).findFirst().orElse(null);
        if (fromOffset > 0 || continuationCall) {
            if (fromUnit == null) {
                if (continuationCall) {
                    throw new SprigException("ODS 续读游标已失效（目标单元格内容已变化），请重新读取");
                }
                throw new SprigException("单元格 " + OdfDom.coord(fromRow, fromCol)
                        + " 没有内容，无法从偏移量 " + fromOffset + " 续读");
            }
            if (fromOffset > fromUnit.value().length()) {
                if (continuationCall) {
                    throw new SprigException("ODS 续读游标已失效（目标单元格内容已变化），请重新读取");
                }
                throw new SprigException("单元格 " + fromUnit.label() + " 的偏移量 " + fromOffset
                        + " 超出其显示值长度 " + fromUnit.value().length());
            }
        }
        OdfPaging.TablePage page = OdfPaging.pageTable(units, fromRow, fromCol, fromOffset, maxChars, prefix);
        String continuation = page.complete() ? null : OdfCursor.encode(CURSOR, "k", "s", "s", sheet.index(),
                "n", sheet.name(), "sr", range.startRow(), "sc", range.startCol(), "er", range.endRow(),
                "ec", range.endCol(), "r", page.nextRow(), "c", page.nextCol(), "o", page.nextOffset());
        int chars = 0;
        for (DocumentFragment fragment : page.fragments()) {
            chars += fragment.body().length();
        }
        StringBuilder coverage = new StringBuilder(rangeLabel(sheet, range));
        coverage.append("（工作表使用范围 ").append(layout.usedRange()).append("；")
                .append(range.whole() ? "整表读取" : "指定范围").append("）");
        if (continuationCall) {
            coverage.append("；续读自 ").append(OdfDom.coord(fromRow, fromCol))
                    .append(fromOffset > 0 ? "@" + fromOffset : "");
        }
        if (page.unitsEmitted() == 0) {
            coverage.append("；本次没有更多内容");
        } else {
            coverage.append("；本次返回 ").append(OdfDom.coord(page.firstRow(), page.firstCol())).append('–')
                    .append(OdfDom.coord(page.lastRow(), page.lastCol())).append("（").append(page.fragments().size())
                    .append(" 个片段，正文 ").append(chars).append(" 字符）");
        }
        coverage.append(page.complete() ? "；请求范围已读完" : "；未读完，请按 continuation 续读");
        return new DocumentReadResult(DocumentFormat.ODS, "", title, coverage.toString(), page.complete(), continuation,
                page.fragments(), READ_MISSING);
    }

    private static DocumentReadResult continueRead(OdfContainer.Loaded loaded, OdsBook book,
                                                   DocumentReadRequest request, String title) {
        JsonNode cursor = OdfCursor.decode(CURSOR, request.cursor(), "ODS 读取");
        String kind = OdfCursor.textField(cursor, "k", "ODS 读取");
        if ("o".equals(kind)) {
            List<String> lines = overviewLines(loaded, book, loaded.file());
            int line = OdfCursor.intField(cursor, "l", "ODS 读取");
            int offset = OdfCursor.intField(cursor, "o", "ODS 读取");
            if (line > lines.size() || (line < lines.size() && offset > lines.get(line).length())) {
                throw new SprigException("ODS 概览续读游标已失效，请重新读取 OVERVIEW");
            }
            OdfPaging.LinePage page = OdfPaging.pageLines(lines, line, offset, request.maxChars());
            String continuation = page.complete() ? null
                    : OdfCursor.encode(CURSOR, "k", "o", "l", page.nextLine(), "o", page.nextOffset());
            String coverage = "工作簿概览（续读自第 " + (line + 1) + " 行）"
                    + (page.complete() ? "；已全部返回" : "；概览未读完，请按 continuation 续读");
            return new DocumentReadResult(DocumentFormat.ODS, "", title, coverage, page.complete(), continuation,
                    List.of(new DocumentFragment("overview", page.body(), "OUTLINE", List.of(), page.complete())),
                    READ_MISSING);
        }
        if (!"s".equals(kind)) {
            throw new SprigException("ODS 读取续读游标类型未知，请重新读取");
        }
        int sheetIndex = OdfCursor.intField(cursor, "s", "ODS 读取");
        String sheetName = OdfCursor.textField(cursor, "n", "ODS 读取");
        int sr = OdfCursor.intField(cursor, "sr", "ODS 读取");
        int sc = OdfCursor.intField(cursor, "sc", "ODS 读取");
        int er = OdfCursor.intField(cursor, "er", "ODS 读取");
        int ec = OdfCursor.intField(cursor, "ec", "ODS 读取");
        int r = OdfCursor.intField(cursor, "r", "ODS 读取");
        int c = OdfCursor.intField(cursor, "c", "ODS 读取");
        int offset = OdfCursor.intField(cursor, "o", "ODS 读取");
        if (sheetIndex >= book.size()) {
            throw new SprigException("ODS 续读游标已失效（工作表数量或顺序已变化），请重新读取");
        }
        OdsSheet sheet = book.sheet(sheetIndex);
        if (!sheet.name().equals(sheetName)) {
            throw new SprigException("ODS 续读游标已失效（工作表名称已变化），请重新读取");
        }
        if (sr < 1 || sc < 1 || er < sr || ec < sc || er > OdsSheet.ABS_MAX_ROWS || ec > OdsSheet.ABS_MAX_COLS
                || r < sr || r > er || c < sc || c > ec) {
            throw new SprigException("ODS 续读游标已失效（范围或位置非法），请重新读取");
        }
        List<OdfPaging.CellUnit> units = OdfPaging.flatten(sheet.readRows(sr, sc, er, ec));
        OdfPaging.CellUnit unit = units.stream().filter(u -> u.row() == r && u.col() == c).findFirst().orElse(null);
        if (unit == null || offset > unit.value().length()) {
            throw new SprigException("ODS 续读游标已失效（工作表内容或结构已变化），请重新读取");
        }
        OdsLocations.Range range = new OdsLocations.Range(sr, sc, er, ec, 0, false, false);
        return rangeRead(book, sheet, range, "", request.maxChars(), title, r, c, offset, true);
    }

    // ---------------------------------------------------------------- 检索

    private record RawMatch(String location, String title, String text, int matchIndex, String kind) {
    }

    @Override
    public DocumentSearchResult search(Path file, DocumentFormat format, DocumentSearchRequest request) {
        requireFormat(format);
        try (OdfContainer.Loaded loaded = OdfContainer.open(file, OdfKind.ODS)) {
            return OdsSearch.search(OdsBook.build(loaded), request);
        }
    }

    // ---------------------------------------------------------------- 写入与视觉

    @Override
    public DocumentMutationDraft mutate(Path source, Path tempOutput, DocumentFormat format,
                                        DocumentMutationRequest request, List<Path> resolvedSources) {
        requireFormat(format);
        return OdsWriter.mutate(source, tempOutput, request);
    }

    @Override
    public DocumentVisualResult renderVisual(Path file, DocumentFormat format, DocumentVisualRequest request) {
        requireFormat(format);
        throw new SprigException("ODS 是电子表格格式，不支持视觉渲染；请使用 read 读取单元格显示值、公式与缓存值");
    }

    private static void requireFormat(DocumentFormat format) {
        if (format != DocumentFormat.ODS) {
            throw new SprigException("OdfSheetAdapter 仅支持 ODS 文档，收到: " + format);
        }
    }

    private static long sizeOf(Path file) {
        try {
            return Files.size(file);
        } catch (IOException ex) {
            throw new SprigException("无法读取文件大小: " + file.getFileName(), ex);
        }
    }
}
