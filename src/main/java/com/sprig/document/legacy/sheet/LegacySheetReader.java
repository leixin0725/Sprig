package com.sprig.document.legacy.sheet;

import com.sprig.application.SprigException;
import com.sprig.document.ooxml.sheet.CellRefs;
import com.sprig.document.ooxml.sheet.CellText;
import com.sprig.document.ooxml.sheet.CellView;
import com.sprig.document.ooxml.sheet.RangeReadAssembler;
import com.sprig.document.ooxml.sheet.SheetCursor;
import com.sprig.document.ooxml.sheet.SheetLocation;
import com.sprig.document.ooxml.sheet.SheetSearchEngine;
import com.sprig.document.support.ContainerSecurity;
import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentFragment;
import com.sprig.domain.document.DocumentInspection;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentSearchResult;
import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.hssf.usermodel.HSSFSheet;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.poifs.filesystem.DirectoryEntry;
import org.apache.poi.poifs.filesystem.Entry;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.SheetVisibility;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 旧版 XLS 只读实现：OLE 魔数与宏检测 → HSSFWorkbook 读取（加密/损坏明确报错）→ 概览、范围续读与检索。
 * 读取输出协议、续读 cursor 与检索引擎复用 OOXML 表格适配器的公共实现；写入在适配器入口一律拒绝。
 */
final class LegacySheetReader {

    private static final String OVERVIEW_EXTRACTION = "SHEET_OVERVIEW";
    private static final String READ_ONLY_NOTE = "旧版 XLS 首期只读，写入需后续实测";
    private static final String MACRO_READ_NOTE = "检测到宏/ActiveX/嵌入对象等活动内容：仅允许只读，读取不会执行任何宏或对象；禁止写入";

    private LegacySheetReader() {
    }

    /** OLE 层检查结果：activeContent 由 ContainerSecurity.detectOleMacros 判定。 */
    record OleInfo(boolean activeContent) {
    }

    static DocumentInspection inspect(Path file) {
        OleInfo ole = requireXls(file);
        DataFormatter formatter = new DataFormatter(Locale.ROOT);
        try (OpenedWorkbook opened = open(file)) {
            HSSFWorkbook workbook = opened.workbook;
            LegacyCells.SheetFacts first = LegacyCells.facts(workbook, 0);
            List<String> warnings = new ArrayList<>();
            warnings.add("旧版公式结果为上次保存的缓存值，可能失效；本次不重新计算公式");
            warnings.add("旧版 XLS 首期只读，写入需后续实测；长表按行与字符预算续读，单次正文受 maxChars 限制");
            if (ole.activeContent()) {
                warnings.add(MACRO_READ_NOTE);
            }
            List<String> missing = new ArrayList<>();
            missing.add("旧版公式结果为上次保存的缓存值，可能失效；未重新计算公式；大表仅按范围/续读分页读取，单次正文受 maxChars 限制");
            missing.add("旧版 XLS 首期只读；未执行宏、ActiveX 或嵌入对象；不读取图表、图片、批注与文本框");
            long size = Files.size(file);
            return new DocumentInspection(DocumentFormat.XLS, file.getFileName().toString(), size, -1,
                    ole.activeContent(), true, SheetLocation.previewLocation(first.name(), first.usedRange()),
                    LegacyCells.excerpt(workbook, 0, first, formatter), warnings, missing);
        } catch (IOException ex) {
            throw new SprigException("读取旧版 XLS 文件信息失败: " + ex.getMessage(), ex);
        }
    }

    static DocumentReadResult read(Path file, DocumentReadRequest request) {
        OleInfo ole = requireXls(file);
        DataFormatter formatter = new DataFormatter(Locale.ROOT);
        String title = file.getFileName().toString();
        try (OpenedWorkbook opened = open(file)) {
            HSSFWorkbook workbook = opened.workbook;
            return switch (request.mode()) {
                case OVERVIEW -> overview(workbook, title, request, ole, 0);
                case RANGE -> {
                    SheetLocation location = SheetLocation.parseForRead(request.location());
                    int index = resolveSheet(workbook, location.sheetName());
                    yield readRange(workbook, index, location.range(), null, request, ole, title, formatter);
                }
                case CONTINUE -> switch (SheetCursor.tagOf(request.cursor())) {
                    case "overview" -> overview(workbook, title, request, ole,
                            SheetCursor.decodeOverview(request.cursor()));
                    case "read" -> {
                        SheetCursor.ReadState state = SheetCursor.decodeRead(request.cursor());
                        int index = resolveSheet(workbook, state.sheetName());
                        yield readRange(workbook, index, state.range(), state, request, ole, title, formatter);
                    }
                    default -> throw new SprigException("该 cursor 来自检索结果，不能用于读取续读；请使用读取结果中的 continuation");
                };
            };
        } catch (IOException ex) {
            throw new SprigException("关闭旧版 XLS 工作簿失败: " + ex.getMessage(), ex);
        }
    }

    static DocumentSearchResult search(Path file, DocumentSearchRequest request) {
        requireXls(file);
        DataFormatter formatter = new DataFormatter(Locale.ROOT);
        try (OpenedWorkbook opened = open(file)) {
            HSSFWorkbook workbook = opened.workbook;
            SheetLocation location = SheetLocation.parseForSearch(request.location());
            return SheetSearchEngine.search(new LegacySearchSource(workbook, formatter), DocumentFormat.XLS,
                    file.getFileName().toString(), request.keyword(), location, request.cursor(),
                    request.maxHits(), request.maxChars());
        } catch (IOException ex) {
            throw new SprigException("关闭旧版 XLS 工作簿失败: " + ex.getMessage(), ex);
        }
    }

    // ---------------------------------------------------------------- read

    private static DocumentReadResult overview(HSSFWorkbook workbook, String title, DocumentReadRequest request,
                                               OleInfo ole, int start) {
        int count = workbook.getNumberOfSheets();
        if (start >= count) {
            throw new SprigException("概览续读位置超出工作表数量（文件可能已变化），请重新读取概览");
        }
        int maxChars = Math.max(500, request.maxChars());
        List<String> lines = new ArrayList<>();
        int used = 0;
        LegacyCells.SheetFacts firstFacts = null;
        if (start == 0) {
            firstFacts = LegacyCells.facts(workbook, 0);
            String header = "默认读取位置：" + SheetLocation.previewLocation(firstFacts.name(), firstFacts.usedRange());
            lines.add(header);
            used = header.length();
        }
        Integer nextIndex = null;
        int index = start;
        for (; index < count; index++) {
            LegacyCells.SheetFacts facts = index == 0 && firstFacts != null ? firstFacts
                    : LegacyCells.facts(workbook, index);
            boolean hidden = workbook.getSheetVisibility(index) != SheetVisibility.VISIBLE;
            String line = sheetLine(index, count, facts, hidden);
            int newline = lines.isEmpty() ? 0 : 1;
            if (used + newline + line.length() > maxChars) {
                if (lines.isEmpty()) {
                    String clipped = TextSlicing.clip(line, maxChars);
                    lines.add(clipped);
                    used = clipped.length();
                    index++;
                    nextIndex = index < count ? index : null;
                } else {
                    nextIndex = index;
                }
                break;
            }
            lines.add(line);
            used += newline + line.length();
        }
        if (index >= count) {
            nextIndex = null;
        }
        boolean complete = nextIndex == null;
        String coverage;
        if (complete) {
            coverage = "旧版 XLS 工作簿共 " + count + " 张工作表；本次已列出全部工作表概览（默认首表："
                    + workbook.getSheetName(0) + "）";
        } else {
            int lastListed = nextIndex == null ? count : nextIndex;
            coverage = "旧版 XLS 工作簿共 " + count + " 张工作表；已列出第 " + (start + 1) + "–" + lastListed
                    + " 张，其余未列出（见 continuation）";
        }
        List<String> missing = new ArrayList<>();
        missing.add("旧版 XLS 首期只读；公式单元格显示上次保存的缓存值，可能失效；未重新计算公式");
        if (ole.activeContent()) {
            missing.add(MACRO_READ_NOTE);
        }
        missing.add("外部链接未被访问或更新；概览不读取图表、图片、批注、文本框；不执行嵌入对象");
        DocumentFragment fragment = new DocumentFragment("workbook", String.join("\n", lines),
                OVERVIEW_EXTRACTION, List.of(), true);
        return new DocumentReadResult(DocumentFormat.XLS, "", title, coverage, complete,
                complete ? null : SheetCursor.encodeOverview(nextIndex), List.of(fragment), missing);
    }

    private static String sheetLine(int index, int total, LegacyCells.SheetFacts facts, boolean hidden) {
        StringBuilder sb = new StringBuilder();
        sb.append("工作表 ").append(index + 1).append("/").append(total).append("：").append(facts.name());
        List<String> tags = new ArrayList<>();
        if (index == 0) {
            tags.add("默认首表");
        }
        if (hidden) {
            tags.add("隐藏");
        }
        if (!tags.isEmpty()) {
            sb.append("（").append(String.join("，", tags)).append("）");
        }
        sb.append("  ").append(facts.overviewText());
        return sb.toString();
    }

    private static DocumentReadResult readRange(HSSFWorkbook workbook, int index, CellRefs.Range explicitRange,
                                                SheetCursor.ReadState state, DocumentReadRequest request,
                                                OleInfo ole, String title, DataFormatter formatter) {
        LegacyCells.SheetFacts facts = LegacyCells.facts(workbook, index);
        List<String> extraMissing = new ArrayList<>();
        extraMissing.add("旧版 XLS 首期只读，写入需后续实测");
        if (ole.activeContent()) {
            extraMissing.add(MACRO_READ_NOTE);
        }
        CellRefs.Range range;
        if (state != null) {
            range = state.range();
        } else if (explicitRange != null) {
            range = explicitRange;
        } else {
            range = defaultRange(facts);
        }
        List<CellRefs.Range> merges = facts.merges();
        String mergeSummary = mergeSummary(merges, range);
        HSSFSheet sheet = workbook.getSheetAt(index);
        RangeReadAssembler.RowSupplier supplier = (fromRow, toRow, fromCol, toCol, handler) -> {
            int formulas = 0;
            int withoutCache = 0;
            int last = Math.min(toRow, sheet.getLastRowNum());
            for (int r = Math.max(0, fromRow); r <= last; r++) {
                Row row = sheet.getRow(r);
                if (row == null) {
                    continue;
                }
                List<CellView> views = new ArrayList<>();
                int lastCol = Math.min(toCol, row.getLastCellNum() - 1);
                for (int c = Math.max(0, fromCol); c <= lastCol; c++) {
                    Cell cell = row.getCell(c);
                    if (cell == null) {
                        continue;
                    }
                    CellView view = LegacyCells.view(cell, formatter);
                    if (view == null) {
                        continue;
                    }
                    if (view.isFormula()) {
                        formulas++;
                        if (!view.hasCached()) {
                            withoutCache++;
                        }
                    }
                    views.add(view);
                }
                if (!views.isEmpty() && !handler.onRow(r, views)) {
                    break;
                }
            }
            return new RangeReadAssembler.ScanSummary(formulas, withoutCache);
        };
        RangeReadAssembler.Spec spec = new RangeReadAssembler.Spec(DocumentFormat.XLS, title, facts.name(), range,
                merges, request.maxChars(), CellText.EXTRACTION, facts.usedRangeText(), mergeSummary, extraMissing);
        return RangeReadAssembler.assemble(spec, state, supplier);
    }

    /** `sheet:名称` 的默认范围：整张工作表的使用范围（列不截断），单次正文由 maxChars 与 continuation 控制。 */
    private static CellRefs.Range defaultRange(LegacyCells.SheetFacts facts) {
        CellRefs.Range used = facts.usedRange();
        if (used == null) {
            return new CellRefs.Range(0, 0, 0, 0);
        }
        return new CellRefs.Range(0, 0, used.r2(), used.c2());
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

    // ---------------------------------------------------------------- container / workbook gates

    private static OleInfo requireXls(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            throw new SprigException("文件不存在或不可访问: " + (file == null ? "" : file.getFileName()));
        }
        if (!ContainerSecurity.looksLikeOle(file)) {
            throw new SprigException("文件不是有效的旧版 XLS（缺少 OLE 复合文档魔数；可能已加密、损坏或扩展名与实际格式不符）");
        }
        if (containsEncryptedMarker(file)) {
            throw new SprigException("旧版 XLS 已加密：检测到加密容器标记（EncryptedPackage/EncryptionInfo），暂不支持解密读取；请先解除密码保护");
        }
        boolean macros = ContainerSecurity.detectOleMacros(file);
        return new OleInfo(macros);
    }

    private static boolean containsEncryptedMarker(Path file) {
        try (POIFSFileSystem fs = new POIFSFileSystem(file.toFile(), true)) {
            return scanEncryptedMarker(fs.getRoot(), 0);
        } catch (IOException | RuntimeException ex) {
            return false;
        }
    }

    private static boolean scanEncryptedMarker(DirectoryEntry dir, int depth) throws IOException {
        if (depth > 8) {
            return false;
        }
        Iterator<Entry> entries = dir.getEntries();
        while (entries.hasNext()) {
            Entry entry = entries.next();
            String name = entry.getName().toLowerCase(Locale.ROOT);
            if (name.contains("encryptedpackage") || name.contains("encryptioninfo")) {
                return true;
            }
            if (entry instanceof DirectoryEntry child && scanEncryptedMarker(child, depth + 1)) {
                return true;
            }
        }
        return false;
    }

    private static OpenedWorkbook open(Path file) {
        InputStream stream = null;
        try {
            stream = Files.newInputStream(file);
            return new OpenedWorkbook(new HSSFWorkbook(stream), stream);
        } catch (SprigException ex) {
            closeQuietly(stream);
            throw ex;
        } catch (EncryptedDocumentException ex) {
            closeQuietly(stream);
            throw new SprigException("旧版 XLS 已加密，暂不支持解密读取；请先解除密码保护", ex);
        } catch (Exception ex) {
            closeQuietly(stream);
            throw new SprigException("无法解析旧版 XLS（文件可能已损坏，或不是受支持的 BIFF8/Excel 97-2003 工作簿）: "
                    + message(ex), ex);
        }
    }

    private static void closeQuietly(InputStream stream) {
        if (stream == null) {
            return;
        }
        try {
            stream.close();
        } catch (IOException ignored) {
            // 打开失败后的清理失败不覆盖原始错误。
        }
    }

    private static int resolveSheet(HSSFWorkbook workbook, String wanted) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < workbook.getNumberOfSheets(); i++) {
            String name = workbook.getSheetName(i);
            names.add(name);
            if (name.equals(wanted)) {
                return i;
            }
        }
        for (int i = 0; i < names.size(); i++) {
            if (names.get(i).equalsIgnoreCase(wanted)) {
                return i;
            }
        }
        throw new SprigException("工作表不存在：「" + wanted + "」；可用工作表：" + SheetSearchEngine.describeNames(names));
    }

    private static String message(Throwable ex) {
        String message = ex.getMessage();
        return message == null || message.isBlank() ? ex.getClass().getSimpleName() : message;
    }

    /** 持有 HSSFWorkbook 与其输入流；关闭顺序为工作簿 → 流。 */
    private static final class OpenedWorkbook implements AutoCloseable {
        private final HSSFWorkbook workbook;
        private final InputStream stream;

        private OpenedWorkbook(HSSFWorkbook workbook, InputStream stream) {
            this.workbook = workbook;
            this.stream = stream;
        }

        @Override
        public void close() throws IOException {
            try {
                workbook.close();
            } finally {
                stream.close();
            }
        }
    }

    // ---------------------------------------------------------------- search source

    private static final class LegacySearchSource implements SheetSearchEngine.SearchSource {

        private final HSSFWorkbook workbook;
        private final DataFormatter formatter;
        private final List<String> names;
        private final Map<String, LegacyCells.SheetFacts> factsCache = new HashMap<>();

        private LegacySearchSource(HSSFWorkbook workbook, DataFormatter formatter) {
            this.workbook = workbook;
            this.formatter = formatter;
            List<String> values = new ArrayList<>();
            for (int i = 0; i < workbook.getNumberOfSheets(); i++) {
                values.add(workbook.getSheetName(i));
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
            HSSFSheet sheet = workbook.getSheetAt(resolveSheet(workbook, sheetName));
            int formulas = 0;
            int withoutCache = 0;
            int last = Math.min(toRow, sheet.getLastRowNum());
            for (int r = Math.max(0, fromRow); r <= last; r++) {
                Row row = sheet.getRow(r);
                if (row == null) {
                    continue;
                }
                List<CellView> views = new ArrayList<>();
                int lastCol = Math.min(toCol, row.getLastCellNum() - 1);
                for (int c = Math.max(0, fromCol); c <= lastCol; c++) {
                    Cell cell = row.getCell(c);
                    if (cell == null) {
                        continue;
                    }
                    CellView view = LegacyCells.view(cell, formatter);
                    if (view == null) {
                        continue;
                    }
                    if (view.isFormula()) {
                        formulas++;
                        if (!view.hasCached()) {
                            withoutCache++;
                        }
                    }
                    views.add(view);
                }
                if (!views.isEmpty() && !handler.onRow(r, views)) {
                    break;
                }
            }
            return new RangeReadAssembler.ScanSummary(formulas, withoutCache);
        }

        @Override
        public String usedRangeText(String sheetName) {
            LegacyCells.SheetFacts facts = factsCache.computeIfAbsent(sheetName,
                    name -> LegacyCells.facts(workbook, resolveSheet(workbook, name)));
            return facts.usedRange() == null ? null : facts.usedRange().ref();
        }
    }
}
