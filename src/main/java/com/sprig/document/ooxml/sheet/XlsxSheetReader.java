package com.sprig.document.ooxml.sheet;

import com.sprig.application.SprigException;
import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentFragment;
import com.sprig.domain.document.DocumentInspection;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentSearchResult;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * XLSX 检查、范围读取与检索编排：所有路径都走 XlsxReadSession 事件模型，不加载整本 DOM。
 * 范围读取按 maxChars 切分完整行/完整单元格，续读位置与检索位置由共享的 SheetCursor 编码。
 */
final class XlsxSheetReader {

    static final int PREVIEW_ROWS = SheetLocation.PREVIEW_ROWS;
    static final int PREVIEW_COLS = SheetLocation.PREVIEW_COLS;
    private static final int EXCERPT_ROWS = 3;
    private static final int EXCERPT_MAX_CHARS = 400;
    private static final String OVERVIEW_EXTRACTION = "SHEET_OVERVIEW";

    private XlsxSheetReader() {
    }

    static DocumentInspection inspect(Path file) {
        XlsxContainer.Info container = XlsxContainer.require(file);
        try (XlsxReadSession session = XlsxReadSession.open(file)) {
            List<XlsxReadSession.SheetMeta> sheets = session.sheets();
            XlsxReadSession.SheetMeta first = sheets.get(0);
            SheetFacts facts = SheetFacts.probe(session, first);
            List<CellRefs.Range> merges = mergesForRead(session, first, facts);
            String excerpt = excerpt(session, first, facts, merges);
            List<String> warnings = new ArrayList<>();
            warnings.add("公式单元格显示的是上次保存的缓存值，可能失效；本次不重新计算公式");
            if (container.externalLinks() > 0) {
                warnings.add("工作簿包含 " + container.externalLinks() + " 个外部链接，本次不会访问或更新其指向的内容");
            }
            if (container.activeContent()) {
                warnings.add("检测到宏/ActiveX/嵌入活动内容（" + String.join("、", container.activityHits())
                        + "）：仅可读取，导入会被拒绝，禁止写入");
            }
            if (sheets.stream().anyMatch(XlsxReadSession.SheetMeta::hidden)) {
                warnings.add("工作簿包含隐藏工作表；概览仍会列出，也可按 sheet:名称 读取其数据");
            }
            List<String> missing = new ArrayList<>();
            missing.add("未计算公式；未访问外部链接（" + container.externalLinks() + " 个）与嵌入/ActiveX 对象；未渲染图表与图片");
            if (!facts.rangeKnown()) {
                missing.add("首表行数超过 " + SheetXmlProbe.MERGE_SCAN_ROW_LIMIT + "，使用范围未完整统计；默认位置与摘录仅覆盖前部");
            }
            long size = Files.size(file);
            return new DocumentInspection(DocumentFormat.XLSX, file.getFileName().toString(), size, -1,
                    container.activeContent(), true, defaultLocation(first.name(), facts), excerpt, warnings, missing);
        } catch (IOException ex) {
            throw new SprigException("无法读取 XLSX 文件信息: " + ex.getMessage(), ex);
        }
    }

    static DocumentReadResult read(Path file, DocumentReadRequest request) {
        XlsxContainer.Info container = XlsxContainer.require(file);
        try (XlsxReadSession session = XlsxReadSession.open(file)) {
            String title = file.getFileName().toString();
            return switch (request.mode()) {
                case OVERVIEW -> overview(session, title, request, container, 0);
                case RANGE -> {
                    SheetLocation location = SheetLocation.parseForRead(request.location());
                    XlsxReadSession.SheetMeta sheet = session.resolveSheet(location.sheetName());
                    yield readRange(session, title, sheet, location.range(), null, request, container);
                }
                case CONTINUE -> switch (SheetCursor.tagOf(request.cursor())) {
                    case "overview" -> overview(session, title, request, container,
                            SheetCursor.decodeOverview(request.cursor()));
                    case "read" -> {
                        SheetCursor.ReadState state = SheetCursor.decodeRead(request.cursor());
                        XlsxReadSession.SheetMeta sheet = session.resolveSheet(state.sheetName());
                        yield readRange(session, title, sheet, state.range(), state, request, container);
                    }
                    default -> throw new SprigException("该 cursor 来自检索结果，不能用于读取续读；请使用读取结果中的 continuation");
                };
            };
        }
    }

    static DocumentSearchResult search(Path file, DocumentSearchRequest request) {
        XlsxContainer.require(file);
        try (XlsxReadSession session = XlsxReadSession.open(file)) {
            SheetLocation location = SheetLocation.parseForSearch(request.location());
            return SheetSearchEngine.search(new XlsxSearchSource(session), DocumentFormat.XLSX,
                    file.getFileName().toString(), request.keyword(), location, request.cursor(),
                    request.maxHits(), request.maxChars());
        }
    }

    private static DocumentReadResult overview(XlsxReadSession session, String title, DocumentReadRequest request,
                                               XlsxContainer.Info container, int start) {
        List<XlsxReadSession.SheetMeta> sheets = session.sheets();
        if (start >= sheets.size()) {
            throw new SprigException("概览续读位置超出工作表数量（文件可能已变化），请重新读取概览");
        }
        int maxChars = Math.max(500, request.maxChars());
        List<String> lines = new ArrayList<>();
        int used = 0;
        SheetFacts firstFacts = null;
        if (start == 0) {
            firstFacts = SheetFacts.probe(session, sheets.get(0));
            String header = "默认读取位置：" + defaultLocation(sheets.get(0).name(), firstFacts);
            lines.add(header);
            used = header.length();
        }
        List<String> missing = new ArrayList<>();
        Integer nextIndex = null;
        int index = start;
        for (; index < sheets.size(); index++) {
            XlsxReadSession.SheetMeta sheet = sheets.get(index);
            SheetFacts facts = index == 0 && firstFacts != null ? firstFacts : SheetFacts.probe(session, sheet);
            if (facts.oversized()) {
                missing.add("工作表「" + sheet.name() + "」行数超过 " + SheetXmlProbe.MERGE_SCAN_ROW_LIMIT
                        + "，使用范围未完整统计，行数仅作下界参考");
            }
            String line = sheetLine(index, sheets.size(), sheet, facts);
            int newline = lines.isEmpty() ? 0 : 1;
            if (used + newline + line.length() > maxChars) {
                if (lines.isEmpty()) {
                    String clipped = TextSlicing.clip(line, maxChars);
                    lines.add(clipped);
                    used = clipped.length();
                    index++;
                    nextIndex = index < sheets.size() ? index : null;
                } else {
                    nextIndex = index;
                }
                break;
            }
            lines.add(line);
            used += newline + line.length();
        }
        if (index >= sheets.size()) {
            nextIndex = null;
        }
        boolean complete = nextIndex == null;
        String coverage;
        if (complete) {
            coverage = "工作簿共 " + sheets.size() + " 张工作表；本次已列出全部工作表概览（默认首表：" + sheets.get(0).name() + "）";
        } else {
            int lastListed = nextIndex == null ? sheets.size() : nextIndex;
            coverage = "工作簿共 " + sheets.size() + " 张工作表；已列出第 " + (start + 1) + "–" + lastListed
                    + " 张，其余未列出（见 continuation）";
        }
        missing.add(0, "公式单元格显示上次保存的缓存值，可能失效；未重新计算公式");
        missing.add("外部链接 " + container.externalLinks() + " 个未被访问或更新");
        missing.add("概览不读取图表、图片、批注、嵌入对象；不执行宏或 ActiveX");
        DocumentFragment fragment = new DocumentFragment("workbook", String.join("\n", lines), OVERVIEW_EXTRACTION,
                List.of(), true);
        return new DocumentReadResult(DocumentFormat.XLSX, "", title, coverage, complete,
                complete ? null : SheetCursor.encodeOverview(nextIndex), List.of(fragment), missing);
    }

    private static String sheetLine(int index, int total, XlsxReadSession.SheetMeta sheet, SheetFacts facts) {
        StringBuilder sb = new StringBuilder();
        sb.append("工作表 ").append(index + 1).append("/").append(total).append("：").append(sheet.name());
        List<String> tags = new ArrayList<>();
        if (index == 0) {
            tags.add("默认首表");
        }
        if (sheet.hidden()) {
            tags.add("隐藏");
        }
        if (!tags.isEmpty()) {
            sb.append("（").append(String.join("，", tags)).append("）");
        }
        sb.append("  ").append(facts.overviewText());
        return sb.toString();
    }

    private static DocumentReadResult readRange(XlsxReadSession session, String title,
                                                XlsxReadSession.SheetMeta sheet, CellRefs.Range explicitRange,
                                                SheetCursor.ReadState state, DocumentReadRequest request,
                                                XlsxContainer.Info container) {
        SheetFacts facts = SheetFacts.probe(session, sheet);
        List<String> extraMissing = new ArrayList<>();
        CellRefs.Range range = explicitRange != null ? explicitRange : defaultRange(facts, extraMissing);
        if (state != null) {
            range = state.range();
        }
        List<CellRefs.Range> merges = mergesForRead(session, sheet, facts);
        if (merges == null) {
            extraMissing.add("工作表行数超过 " + SheetXmlProbe.MERGE_SCAN_ROW_LIMIT
                    + "，本次未扫描表末合并区，读取结果不注明合并单元格");
            merges = List.of();
        }
        if (container.externalLinks() > 0) {
            extraMissing.add("外部链接 " + container.externalLinks() + " 个未被访问或更新，其内容保持不变");
        }
        String mergeSummary = mergeSummary(merges, range);
        RangeReadAssembler.RowSupplier supplier = (fromRow, toRow, fromCol, toCol, handler) -> {
            try (InputStream in = session.openSheet(sheet)) {
                SheetXmlParser.Result result = SheetXmlParser.parse(sheet.name(), in, session::sharedStrings,
                        session.styles(), session.formatter(), session.date1904(),
                        new SheetXmlParser.Options(fromRow, toRow, fromCol, toCol), handler);
                return new RangeReadAssembler.ScanSummary(result.formulaCount(), result.formulaWithoutCache());
            } catch (SprigException ex) {
                throw ex;
            } catch (Exception ex) {
                throw new SprigException("读取工作表「" + sheet.name() + "」失败（文件可能已损坏）: " + message(ex), ex);
            }
        };
        RangeReadAssembler.Spec spec = new RangeReadAssembler.Spec(DocumentFormat.XLSX, title, sheet.name(), range,
                merges, request.maxChars(), CellText.EXTRACTION, facts.usedRangeText(), mergeSummary, extraMissing);
        return RangeReadAssembler.assemble(spec, state, supplier);
    }

    /**
     * `sheet:名称` 的默认范围：覆盖整张工作表的使用范围（列不截断），单次正文由 maxChars 约束、按完整行/单元格续读。
     * 使用范围未知（大表且缺 dimension）时按全表流式处理；空表返回一个 A1 空片段即可。
     */
    private static CellRefs.Range defaultRange(SheetFacts facts, List<String> extraMissing) {
        CellRefs.Range used = facts.usedRange();
        if (used != null) {
            return new CellRefs.Range(0, 0, used.r2(), used.c2());
        }
        if (facts.rangeKnown()) {
            return new CellRefs.Range(0, 0, 0, 0);
        }
        extraMissing.add("工作表行数超过 " + SheetXmlProbe.MERGE_SCAN_ROW_LIMIT
                + "，默认读取按字符预算逐行续读，使用范围未完整统计");
        return new CellRefs.Range(0, 0, CellRefs.MAX_ROWS - 1, CellRefs.MAX_COLS - 1);
    }

    /** 返回已知合并区；大表跳过表末扫描时返回 null（调用方写入 missing 说明）。 */
    static List<CellRefs.Range> mergesForRead(XlsxReadSession session, XlsxReadSession.SheetMeta sheet,
                                              SheetFacts facts) {
        if (facts.merges() != null) {
            return facts.merges();
        }
        if (facts.rowsWithinMergeLimit()) {
            return SheetXmlProbe.readMerges(session, sheet);
        }
        return null;
    }

    private static String defaultLocation(String sheetName, SheetFacts facts) {
        return SheetLocation.previewLocation(sheetName, facts.usedRange());
    }

    private static String excerpt(XlsxReadSession session, XlsxReadSession.SheetMeta sheet, SheetFacts facts,
                                  List<CellRefs.Range> merges) {
        CellRefs.Range used = facts.usedRange();
        int toRow = used != null ? Math.min(used.r2(), PREVIEW_ROWS - 1)
                : (facts.oversized() ? SheetXmlProbe.MERGE_SCAN_ROW_LIMIT - 1 : 0);
        int toCol = used != null ? Math.min(used.c2(), PREVIEW_COLS - 1) : PREVIEW_COLS - 1;
        List<CellRefs.Range> knownMerges = merges == null ? List.of() : merges;
        List<String> rows = new ArrayList<>();
        try (InputStream in = session.openSheet(sheet)) {
            SheetXmlParser.parse(sheet.name(), in, session::sharedStrings, session.styles(), session.formatter(),
                    session.date1904(), new SheetXmlParser.Options(0, toRow, 0, toCol), (rowIndex, cells) -> {
                        List<String> parts = new ArrayList<>();
                        for (CellView cell : cells) {
                            CellRefs.Range merged = null;
                            for (CellRefs.Range candidate : knownMerges) {
                                if (candidate.contains(cell.row(), cell.col())) {
                                    merged = candidate;
                                    break;
                                }
                            }
                            parts.add(CellText.render(cell, merged == null ? null : merged.ref(),
                                    merged != null && merged.r1() == cell.row() && merged.c1() == cell.col()));
                        }
                        if (!parts.isEmpty()) {
                            rows.add(String.join(" | ", parts));
                        }
                        return rows.size() < EXCERPT_ROWS;
                    });
        } catch (SprigException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new SprigException("生成工作表「" + sheet.name() + "」摘录失败（文件可能已损坏）: " + message(ex), ex);
        }
        if (rows.isEmpty()) {
            return "（首表「" + sheet.name() + "」没有可预览的非空单元格）";
        }
        return TextSlicing.clip(String.join("\n", rows), EXCERPT_MAX_CHARS);
    }

    private static String mergeSummary(List<CellRefs.Range> merges, CellRefs.Range range) {
        List<String> refs = new ArrayList<>();
        for (CellRefs.Range merged : merges) {
            if (merged.intersects(range)) {
                refs.add(merged.ref());
            }
        }
        if (refs.isEmpty()) {
            return null;
        }
        int shown = Math.min(refs.size(), 16);
        return "合并区 " + refs.size() + " 处（" + String.join("、", refs.subList(0, shown))
                + (refs.size() > shown ? " 等" : "") + "）";
    }

    private static String message(Throwable ex) {
        String message = ex.getMessage();
        return message == null || message.isBlank() ? ex.getClass().getSimpleName() : message;
    }

    private static final class XlsxSearchSource implements SheetSearchEngine.SearchSource {

        private final XlsxReadSession session;
        private final List<String> names;

        private XlsxSearchSource(XlsxReadSession session) {
            this.session = session;
            List<String> values = new ArrayList<>();
            for (XlsxReadSession.SheetMeta sheet : session.sheets()) {
                values.add(sheet.name());
            }
            this.names = List.copyOf(values);
        }

        @Override
        public List<String> sheetNames() {
            return names;
        }

        @Override
        public RangeReadAssembler.ScanSummary scan(String sheetName, int fromRow, int toRow, int fromCol, int toCol,
                                                   RangeReadAssembler.RowHandler handler) {
            XlsxReadSession.SheetMeta sheet = session.resolveSheet(sheetName);
            try (InputStream in = session.openSheet(sheet)) {
                SheetXmlParser.Result result = SheetXmlParser.parse(sheet.name(), in, session::sharedStrings,
                        session.styles(), session.formatter(), session.date1904(),
                        new SheetXmlParser.Options(fromRow, toRow, fromCol, toCol), handler);
                return new RangeReadAssembler.ScanSummary(result.formulaCount(), result.formulaWithoutCache());
            } catch (SprigException ex) {
                throw ex;
            } catch (Exception ex) {
                throw new SprigException("检索工作表「" + sheet.name() + "」失败（文件可能已损坏）: " + message(ex), ex);
            }
        }

        @Override
        public String usedRangeText(String sheetName) {
            XlsxReadSession.SheetMeta sheet = session.resolveSheet(sheetName);
            CellRefs.Range dimension = SheetXmlProbe.readDimension(session, sheet);
            return dimension == null || SheetXmlProbe.isSingleCellA1(dimension) ? null : dimension.ref();
        }
    }
}
