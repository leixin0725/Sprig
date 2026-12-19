package com.sprig.document.odf;

import com.fasterxml.jackson.databind.JsonNode;
import com.sprig.application.SprigException;
import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentFragment;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** ODT 读取实现：概览、段落/表格范围、长段续读与表格分页；不伪造页码或整页版式。 */
final class OdtReader {

    private static final String CURSOR = "odt1.";
    static final List<String> READ_MISSING = List.of(
            "ODT 无稳定分页：不提供页码定位，也不根据排版估算页数；请用 paragraph:N / table:T",
            "未读取页眉页脚、脚注、批注、文本框（draw:frame）内文字与嵌套表格；公式、图表、嵌入对象等复杂内容可能未完整读取",
            "表格仅输出有内容的非覆盖单元格；被合并覆盖的位置为空，合并与重复信息见概览");
    private static final Pattern PARAGRAPH_SPEC = Pattern.compile("^paragraph:([1-9]\\d{0,6})(?:-([1-9]\\d{0,6}))?(?:@(\\d{1,9}))?$");
    private static final Pattern PLAIN_INT = Pattern.compile("^[1-9]\\d{0,6}$");

    private OdtReader() {
    }

    static DocumentReadResult read(OdfContainer.Loaded loaded, OdtModel model, Path file, DocumentReadRequest request) {
        String title = titleOf(model, file);
        if (request.mode() == DocumentReadRequest.Mode.CONTINUE) {
            return continueRead(loaded, model, request, title);
        }
        if (request.mode() == DocumentReadRequest.Mode.OVERVIEW) {
            return overview(loaded, model, file, request.maxChars(), title);
        }
        if (request.location().isBlank()) {
            throw new SprigException("RANGE 读取需要 location：paragraph:N、paragraph:N-M、paragraph:N@offset、table:T 或 table:T!A1:C4");
        }
        if (request.location().startsWith("paragraph:")) {
            return readParagraphs(model, request.location(), request.maxChars(), title);
        }
        if (request.location().startsWith("table:")) {
            return readTable(model, request.location(), request.maxChars(), title);
        }
        throw new SprigException("不支持的读取位置: " + request.location()
                + "（支持 paragraph:N、paragraph:N-M、paragraph:N@offset、table:T、table:T!A1:C4）");
    }

    private static String titleOf(OdtModel model, Path file) {
        for (OdtModel.Paragraph heading : model.headings()) {
            String text = TextSlicing.singleLine(heading.text(), 80);
            if (!text.isEmpty()) {
                return text;
            }
        }
        return file.getFileName().toString();
    }

    private static DocumentReadResult overview(OdfContainer.Loaded loaded, OdtModel model, Path file,
                                               int maxChars, String title) {
        List<String> lines = overviewLines(loaded, model, file);
        OdfPaging.LinePage page = OdfPaging.pageLines(lines, 0, 0, maxChars);
        String continuation = page.complete() ? null
                : OdfCursor.encode(CURSOR, "k", "o", "l", page.nextLine(), "o", page.nextOffset());
        String coverage = "全文概览（段落 " + model.paragraphs().size() + "、标题 " + model.headings().size()
                + "、表格 " + model.tables().size() + "、图片 " + model.images().count() + "）"
                + (page.complete() ? "；已全部返回" : "；概览未读完，请按 continuation 续读");
        DocumentFragment fragment = new DocumentFragment("overview", page.body(), "OUTLINE", List.of(), page.complete());
        return new DocumentReadResult(DocumentFormat.ODT, "", title, coverage, page.complete(), continuation,
                List.of(fragment), READ_MISSING);
    }

    private static List<String> overviewLines(OdfContainer.Loaded loaded, OdtModel model, Path file) {
        List<String> lines = new ArrayList<>();
        lines.add("文档：" + file.getFileName() + "（ODT，OpenDocument 文本）");
        lines.add("段落：" + model.paragraphs().size() + " 段（其中标题 " + model.headings().size() + " 个）；表格："
                + model.tables().size() + " 个；嵌入图片：" + model.images().count() + " 张");
        if (!model.headings().isEmpty()) {
            lines.add("标题大纲：");
            for (OdtModel.Paragraph heading : model.headings()) {
                lines.add("- paragraph:" + heading.index() + " [H" + heading.headingLevel() + "] "
                        + TextSlicing.singleLine(heading.text(), 80));
            }
        }
        if (!model.tables().isEmpty()) {
            lines.add("表格清单：");
            for (OdtModel.TableItem table : model.tables()) {
                OdfTable.Grid grid = table.grid();
                lines.add("- table:" + table.index() + "「" + grid.name() + "」" + grid.rows() + " 行 × " + grid.cols()
                        + " 列" + (grid.merges() > 0 ? "，合并 " + grid.merges() + " 处" : ""));
            }
        }
        if (model.images().count() > 0) {
            lines.add("图片清单：");
            for (OdfImages.Ref ref : model.images().all()) {
                lines.add("- image:" + ref.index() + " " + OdfImages.describe(loaded.document(), ref)
                        + "（" + OdfImages.shortHref(ref) + "）");
            }
        }
        String excerpt = TextSlicing.singleLine(model.excerpt(), 160);
        if (!excerpt.isEmpty()) {
            lines.add("摘录：" + excerpt);
        }
        lines.add("定位提示：段落用 paragraph:N 或 paragraph:N-M；长段用 paragraph:N@offset；表格用 table:T 或 table:T!A1:C4；图片视觉输入用 image:N");
        return lines;
    }

    private record ParagraphPage(List<DocumentFragment> fragments, boolean complete, int nextPara, int nextOffset, int chars) {
    }

    private record ParsedParagraph(int start, int end, int offset, boolean clamped) {
    }

    private static ParsedParagraph parseParagraphSpec(String location, int count) {
        Matcher matcher = PARAGRAPH_SPEC.matcher(location.trim());
        if (!matcher.matches()) {
            throw new SprigException("段落定位不合法: " + location + "（示例：paragraph:3、paragraph:1-5、paragraph:3@120）");
        }
        int start = Integer.parseInt(matcher.group(1));
        int end = matcher.group(2) == null ? start : Integer.parseInt(matcher.group(2));
        int offset = matcher.group(3) == null ? 0 : Integer.parseInt(matcher.group(3));
        if (end < start) {
            throw new SprigException("段落范围起止颠倒: " + location);
        }
        if (offset > 0 && end != start) {
            throw new SprigException("只有单个段落支持 @offset 续读（如 paragraph:3@120），范围读取请用 continuation 续读: " + location);
        }
        if (start > count) {
            throw new SprigException("段落序号 " + start + " 超出范围（共 " + count + " 段）");
        }
        boolean clamped = end > count;
        return new ParsedParagraph(start, Math.min(end, count), offset, clamped);
    }

    private static ParagraphPage pageParagraphs(OdtModel model, int start, int end, int fromPara, int fromOffset,
                                                int maxChars) {
        List<DocumentFragment> fragments = new ArrayList<>();
        int used = 0;
        if (fromPara < start || fromPara > end || fromOffset < 0) {
            throw new SprigException("段落续读游标已失效，请重新读取");
        }
        String first = model.paragraph(fromPara).text();
        if (fromOffset > first.length()) {
            throw new SprigException("paragraph:" + fromPara + " 的偏移量 " + fromOffset + " 超出段落长度 " + first.length());
        }
        for (int i = fromPara; i <= end; i++) {
            String text = model.paragraph(i).text();
            int offset = i == fromPara ? fromOffset : 0;
            int remaining = text.length() - offset;
            int available = maxChars - used;
            String location = "paragraph:" + i + (offset > 0 ? "@" + offset : "");
            if (remaining <= available) {
                fragments.add(new DocumentFragment(location, text.substring(offset), "TEXT_LAYER", List.of(), true));
                used += remaining;
                continue;
            }
            if (available <= 0) {
                return new ParagraphPage(fragments, false, i, offset, used);
            }
            fragments.add(new DocumentFragment(location, text.substring(offset, offset + available), "TEXT_LAYER",
                    List.of(), false));
            used += available;
            return new ParagraphPage(fragments, false, i, offset + available, used);
        }
        return new ParagraphPage(fragments, true, 0, 0, used);
    }

    private static DocumentReadResult readParagraphs(OdtModel model, String location, int maxChars, String title) {
        if (model.paragraphs().isEmpty()) {
            return new DocumentReadResult(DocumentFormat.ODT, "", title, location + "（文档无正文段落）", true, null,
                    List.of(new DocumentFragment("paragraph:1", "（文档没有正文段落）", "TEXT_LAYER", List.of(), true)),
                    READ_MISSING);
        }
        ParsedParagraph spec = parseParagraphSpec(location, model.paragraphs().size());
        ParagraphPage page = pageParagraphs(model, spec.start(), spec.end(), spec.start(), spec.offset(), maxChars);
        String continuation = page.complete() ? null : OdfCursor.encode(CURSOR, "k", "p", "a", spec.start(), "b", spec.end(),
                "i", page.nextPara(), "o", page.nextOffset());
        return new DocumentReadResult(DocumentFormat.ODT, "", title,
                paragraphCoverage(spec.start(), spec.end(), spec.offset(), spec.clamped(), page, "本次返回"), page.complete(),
                continuation, page.fragments(), READ_MISSING);
    }

    private static String paragraphCoverage(int start, int end, int fromOffset, boolean clamped, ParagraphPage page,
                                            String prefix) {
        StringBuilder coverage = new StringBuilder("paragraph:").append(start);
        if (end != start) {
            coverage.append('-').append(end);
        }
        if (fromOffset > 0) {
            coverage.append('@').append(fromOffset);
        }
        coverage.append("；").append(prefix).append(' ').append(page.fragments().size()).append(" 个段落片段，正文 ")
                .append(page.chars()).append(" 字符");
        if (clamped) {
            coverage.append("；请求终点超出文档，已截断到 paragraph:").append(end);
        }
        coverage.append(page.complete() ? "；请求范围已读完" : "；未读完，请按 continuation 续读");
        return coverage.toString();
    }

    private record TableSpec(int tableIndex, boolean hasRange, int startRow, int startCol, int endRow, int endCol,
                             int offset, boolean clamped, String requested) {
    }

    private static TableSpec parseTableSpec(OdfTable.Grid grid, int tableIndex, String location) {
        String rest = location.trim().substring("table:".length());
        int bang = rest.indexOf('!');
        if (bang < 0) {
            String indexPart = rest.split("@", 2)[0];
            if (!PLAIN_INT.matcher(indexPart).matches() || rest.contains("@")) {
                throw new SprigException("表格定位不合法: " + location + "（示例：table:1、table:1!A1:C4、table:1!B2@120）");
            }
            int rows = grid.rows();
            int cols = grid.cols();
            return new TableSpec(tableIndex, false, 1, 1, Math.max(1, rows), Math.max(1, cols), 0, false, location.trim());
        }
        String cellPart = rest.substring(bang + 1);
        int offset = 0;
        int at = cellPart.indexOf('@');
        if (at >= 0) {
            String offsetText = cellPart.substring(at + 1);
            cellPart = cellPart.substring(0, at);
            if (!offsetText.matches("\\d{1,9}")) {
                throw new SprigException("单元格偏移量不合法: " + location + "（@ 后应为非负整数）");
            }
            offset = Integer.parseInt(offsetText);
        }
        if (cellPart.isBlank()) {
            throw new SprigException("缺少单元格范围: " + location + "（示例：table:1!A1:C4）");
        }
        String[] bounds = cellPart.split(":", -1);
        if (bounds.length > 2) {
            throw new SprigException("单元格范围不合法: " + location + "（示例：table:1!A1:C4）");
        }
        OdfDom.CellRef start = OdfDom.parseCellRef(bounds[0]);
        OdfDom.CellRef end = bounds.length == 2 ? OdfDom.parseCellRef(bounds[1]) : start;
        if (start.row() > end.row() || start.col() > end.col()) {
            throw new SprigException("单元格范围起止颠倒: " + location);
        }
        if (at >= 0 && (start.row() != end.row() || start.col() != end.col())) {
            throw new SprigException("只有单个单元格支持 @offset 续读（如 table:1!B2@120）: " + location);
        }
        if (grid.rows() == 0 || grid.cols() == 0) {
            return new TableSpec(tableIndex, true, start.row(), start.col(), start.row(), start.col(), offset, false, location.trim());
        }
        if (start.row() > grid.rows() || start.col() > grid.cols()) {
            throw new SprigException("起始单元格 " + bounds[0] + " 超出表格范围（" + grid.rows() + " 行 × " + grid.cols() + " 列）");
        }
        boolean clamped = end.row() > grid.rows() || end.col() > grid.cols();
        return new TableSpec(tableIndex, true, start.row(), start.col(), Math.min(end.row(), grid.rows()),
                Math.min(end.col(), grid.cols()), offset, clamped, location.trim());
    }

    private static List<OdfPaging.RowUnits> tableRows(OdfTable.Grid grid, int startRow, int startCol, int endRow,
                                                      int endCol) {
        List<OdfPaging.RowUnits> rows = new ArrayList<>();
        for (int r = startRow; r <= endRow; r++) {
            List<OdfPaging.CellUnit> cells = new ArrayList<>();
            for (int c = startCol; c <= endCol; c++) {
                OdfTable.GridCell cell = grid.cell(r, c);
                if (cell == null || cell.covered() || !cell.hasContent()) {
                    continue;
                }
                cells.add(new OdfPaging.CellUnit(r, c, OdfDom.coord(r, c), cell.text()));
            }
            if (!cells.isEmpty()) {
                rows.add(new OdfPaging.RowUnits(r, cells));
            }
        }
        return rows;
    }

    private static String tableCoverage(TableSpec spec, OdfTable.Grid grid, OdfPaging.TablePage page, String prefix) {
        StringBuilder coverage = new StringBuilder("table:").append(spec.tableIndex());
        if (spec.hasRange()) {
            coverage.append('!').append(OdfDom.coord(spec.startRow(), spec.startCol()));
            if (spec.startRow() != spec.endRow() || spec.startCol() != spec.endCol()) {
                coverage.append(':').append(OdfDom.coord(spec.endRow(), spec.endCol()));
            }
        } else {
            coverage.append("!A1:").append(OdfDom.coord(Math.max(1, grid.rows()), Math.max(1, grid.cols())));
        }
        coverage.append("（表格 ").append(grid.rows()).append(" 行 × ").append(grid.cols()).append(" 列");
        if (grid.merges() > 0) {
            coverage.append("，合并 ").append(grid.merges()).append(" 处");
        }
        coverage.append("）");
        if (spec.clamped()) {
            coverage.append("；请求终点超出表格，已截断");
        }
        int chars = 0;
        for (DocumentFragment fragment : page.fragments()) {
            chars += fragment.body().length();
        }
        if (page.unitsEmitted() == 0) {
            coverage.append("；范围内没有内容");
        } else {
            coverage.append("；").append(prefix).append(' ').append(OdfDom.coord(page.firstRow(), page.firstCol()))
                    .append('–').append(OdfDom.coord(page.lastRow(), page.lastCol())).append('（')
                    .append(page.fragments().size()).append(" 个片段，正文 ").append(chars).append(" 字符）");
        }
        coverage.append(page.complete() ? "；请求范围已读完" : "；未读完，请按 continuation 续读");
        return coverage.toString();
    }

    private static DocumentReadResult readTable(OdtModel model, String location, int maxChars, String title) {
        String rest = location.trim().substring("table:".length());
        int bang = rest.indexOf('!');
        String indexPart = bang < 0 ? rest.split("@", 2)[0] : rest.substring(0, bang);
        if (!PLAIN_INT.matcher(indexPart).matches()) {
            throw new SprigException("表格定位不合法: " + location + "（示例：table:1、table:1!A1:C4）");
        }
        int tableIndex = Integer.parseInt(indexPart);
        OdfTable.Grid grid = model.table(tableIndex).grid();
        TableSpec spec = parseTableSpec(grid, tableIndex, location);
        if (grid.rows() == 0 || grid.cols() == 0) {
            DocumentFragment fragment = new DocumentFragment(spec.requested(), "（表格为空）", "TEXT_LAYER", List.of(), true);
            return new DocumentReadResult(DocumentFormat.ODT, "", title,
                    "table:" + tableIndex + "（空表格，0 行 × 0 列）；范围内没有内容", true, null, List.of(fragment), READ_MISSING);
        }
        return tablePage(model, grid, spec, spec.startRow(), spec.startCol(), spec.offset(), maxChars, title, "本次返回", false);
    }

    private static DocumentReadResult tablePage(OdtModel model, OdfTable.Grid grid, TableSpec spec, int fromRow,
                                                int fromCol, int fromOffset, int maxChars, String title, String prefix,
                                                boolean continuationCall) {
        List<OdfPaging.RowUnits> rows = tableRows(grid, spec.startRow(), spec.startCol(), spec.endRow(), spec.endCol());
        List<OdfPaging.CellUnit> units = OdfPaging.flatten(rows);
        String label = "table:" + spec.tableIndex() + "!";
        if (units.isEmpty()) {
            String body = "（该范围内没有内容）";
            DocumentFragment fragment = new DocumentFragment(spec.requested(), body, "TEXT_LAYER", List.of(), true);
            String coverage = "table:" + spec.tableIndex() + "（表格 " + grid.rows() + " 行 × " + grid.cols() + " 列）；范围内没有内容";
            if (spec.clamped()) {
                coverage += "；请求终点超出表格，已截断";
            }
            return new DocumentReadResult(DocumentFormat.ODT, "", title, coverage, true, null, List.of(fragment), READ_MISSING);
        }
        if (fromOffset > 0 || continuationCall) {
            OdfPaging.CellUnit unit = units.stream().filter(u -> u.row() == fromRow && u.col() == fromCol).findFirst().orElse(null);
            if (unit == null) {
                throw new SprigException("表格续读游标已失效（目标单元格内容已变化），请重新读取");
            }
            if (fromOffset > unit.value().length()) {
                throw new SprigException("单元格 " + unit.label() + " 的偏移量 " + fromOffset + " 超出显示值长度 " + unit.value().length());
            }
        }
        OdfPaging.TablePage page = OdfPaging.pageTable(units, fromRow, fromCol, fromOffset, maxChars, label);
        String continuation = page.complete() ? null : OdfCursor.encode(CURSOR, "k", "t", "t", spec.tableIndex(),
                "sr", spec.startRow(), "sc", spec.startCol(), "er", spec.endRow(), "ec", spec.endCol(),
                "r", page.nextRow(), "c", page.nextCol(), "o", page.nextOffset());
        String coverage = tableCoverage(spec, grid, page, prefix);
        if (continuationCall) {
            coverage = "table:" + spec.tableIndex() + "!" + OdfDom.coord(spec.startRow(), spec.startCol())
                    + (spec.startRow() != spec.endRow() || spec.startCol() != spec.endCol()
                    ? ":" + OdfDom.coord(spec.endRow(), spec.endCol()) : "")
                    + "（表格 " + grid.rows() + " 行 × " + grid.cols() + " 列）；续读自 " + OdfDom.coord(fromRow, fromCol)
                    + (fromOffset > 0 ? "@" + fromOffset : "") + "；" + prefix + " " + page.fragments().size()
                    + " 个片段" + (page.complete() ? "；请求范围已读完" : "；未读完，请按 continuation 续读");
        }
        return new DocumentReadResult(DocumentFormat.ODT, "", title, coverage, page.complete(), continuation,
                page.fragments(), READ_MISSING);
    }

    private static DocumentReadResult continueRead(OdfContainer.Loaded loaded, OdtModel model,
                                                   DocumentReadRequest request, String title) {
        JsonNode cursor = OdfCursor.decode(CURSOR, request.cursor(), "ODT 读取");
        String kind = OdfCursor.textField(cursor, "k", "ODT 读取");
        return switch (kind) {
            case "o" -> {
                List<String> lines = overviewLines(loaded, model, loaded.file());
                int line = OdfCursor.intField(cursor, "l", "ODT 读取");
                int offset = OdfCursor.intField(cursor, "o", "ODT 读取");
                if (line > lines.size() || (line < lines.size() && offset > lines.get(line).length())) {
                    throw new SprigException("ODT 概览续读游标已失效，请重新读取 OVERVIEW");
                }
                OdfPaging.LinePage page = OdfPaging.pageLines(lines, line, offset, request.maxChars());
                String continuation = page.complete() ? null
                        : OdfCursor.encode(CURSOR, "k", "o", "l", page.nextLine(), "o", page.nextOffset());
                String coverage = "全文概览（续读自第 " + (line + 1) + " 行）"
                        + (page.complete() ? "；已全部返回" : "；概览未读完，请按 continuation 续读");
                yield new DocumentReadResult(DocumentFormat.ODT, "", title, coverage, page.complete(), continuation,
                        List.of(new DocumentFragment("overview", page.body(), "OUTLINE", List.of(), page.complete())),
                        READ_MISSING);
            }
            case "p" -> {
                int start = OdfCursor.intField(cursor, "a", "ODT 读取");
                int end = OdfCursor.intField(cursor, "b", "ODT 读取");
                int from = OdfCursor.intField(cursor, "i", "ODT 读取");
                int offset = OdfCursor.intField(cursor, "o", "ODT 读取");
                int count = model.paragraphs().size();
                if (start < 1 || end < start || end > count || from < start || from > end) {
                    throw new SprigException("ODT 段落续读游标已失效（段落数或序号已变化），请重新读取");
                }
                ParagraphPage page = pageParagraphs(model, start, end, from, offset, request.maxChars());
                String continuation = page.complete() ? null : OdfCursor.encode(CURSOR, "k", "p", "a", start, "b", end,
                        "i", page.nextPara(), "o", page.nextOffset());
                String coverage = paragraphCoverage(start, end, offset, false, page, "续读返回");
                yield new DocumentReadResult(DocumentFormat.ODT, "", title, coverage, page.complete(), continuation,
                        page.fragments(), READ_MISSING);
            }
            case "t" -> {
                int tableIndex = OdfCursor.intField(cursor, "t", "ODT 读取");
                int sr = OdfCursor.intField(cursor, "sr", "ODT 读取");
                int sc = OdfCursor.intField(cursor, "sc", "ODT 读取");
                int er = OdfCursor.intField(cursor, "er", "ODT 读取");
                int ec = OdfCursor.intField(cursor, "ec", "ODT 读取");
                int r = OdfCursor.intField(cursor, "r", "ODT 读取");
                int c = OdfCursor.intField(cursor, "c", "ODT 读取");
                int offset = OdfCursor.intField(cursor, "o", "ODT 读取");
                OdfTable.Grid grid = model.table(tableIndex).grid();
                if (sr < 1 || sc < 1 || er < sr || ec < sc || er > grid.rows() || ec > grid.cols()
                        || r < sr || r > er || c < sc || c > ec) {
                    throw new SprigException("ODT 表格续读游标已失效（表格结构或范围已变化），请重新读取");
                }
                TableSpec spec = new TableSpec(tableIndex, true, sr, sc, er, ec, 0, false,
                        "table:" + tableIndex + "!" + OdfDom.coord(sr, sc) + ":" + OdfDom.coord(er, ec));
                yield tablePage(model, grid, spec, r, c, offset, request.maxChars(), title, "续读返回", true);
            }
            default -> throw new SprigException("ODT 读取续读游标类型未知，请重新读取");
        };
    }

}
