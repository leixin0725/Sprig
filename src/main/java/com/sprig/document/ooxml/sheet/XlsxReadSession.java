package com.sprig.document.ooxml.sheet;

import com.sprig.application.SprigException;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.opc.PackageAccess;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.xssf.eventusermodel.ReadOnlySharedStringsTable;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.apache.poi.xssf.model.SharedStrings;
import org.apache.poi.xssf.model.StylesTable;

import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 只读 XLSX 会话：以 OPCPackage + XSSFReader 事件模型打开工作簿，仅解析 workbook.xml 得到工作表清单与日期系统；
 * 样式表、共享字符串表均按需惰性加载，工作表正文由调用方按需打开流，绝不构造 XSSFWorkbook 整本 DOM。
 */
final class XlsxReadSession implements AutoCloseable {

    record SheetMeta(String name, int sheetId, String rId, String state) {
        boolean hidden() {
            return "hidden".equals(state) || "veryHidden".equals(state);
        }
    }

    private record Meta(List<SheetMeta> sheets, boolean date1904) {
    }

    private final OPCPackage pkg;
    private final XSSFReader reader;
    private final List<SheetMeta> sheets;
    private final boolean date1904;
    private final DataFormatter formatter = new DataFormatter(Locale.ROOT);
    private StylesTable styles;
    private boolean stylesLoaded;
    private SharedStrings sharedStrings;
    private boolean sharedStringsLoaded;

    private XlsxReadSession(OPCPackage pkg, XSSFReader reader, Meta meta) {
        this.pkg = pkg;
        this.reader = reader;
        this.sheets = List.copyOf(meta.sheets());
        this.date1904 = meta.date1904();
    }

    static XlsxReadSession open(Path file) {
        OPCPackage pkg = null;
        try {
            pkg = OPCPackage.open(file.toFile(), PackageAccess.READ);
            XSSFReader reader = new XSSFReader(pkg);
            reader.setUseReadOnlySharedStringsTable(true);
            Meta meta = readMeta(reader);
            if (meta.sheets().isEmpty()) {
                throw new SprigException("不是有效 XLSX：工作簿中没有任何工作表");
            }
            return new XlsxReadSession(pkg, reader, meta);
        } catch (SprigException ex) {
            closeQuietly(pkg);
            throw ex;
        } catch (Exception ex) {
            closeQuietly(pkg);
            throw new SprigException("无法解析 XLSX 工作簿结构（文件可能已损坏或不是有效的 XLSX）: " + message(ex), ex);
        }
    }

    List<SheetMeta> sheets() {
        return sheets;
    }

    boolean date1904() {
        return date1904;
    }

    DataFormatter formatter() {
        return formatter;
    }

    /** 查找工作表：先精确匹配，再忽略大小写；找不到时报告可用工作表，供调用方修正 location。 */
    SheetMeta resolveSheet(String wanted) {
        for (SheetMeta sheet : sheets) {
            if (sheet.name().equals(wanted)) {
                return sheet;
            }
        }
        for (SheetMeta sheet : sheets) {
            if (sheet.name().equalsIgnoreCase(wanted)) {
                return sheet;
            }
        }
        List<String> names = new ArrayList<>();
        for (SheetMeta sheet : sheets) {
            names.add(sheet.name());
        }
        throw new SprigException("工作表不存在：「" + wanted + "」；可用工作表：" + SheetSearchEngine.describeNames(names));
    }

    InputStream openSheet(SheetMeta sheet) {
        try {
            return reader.getSheet(sheet.rId());
        } catch (Exception ex) {
            throw new SprigException("无法打开工作表「" + sheet.name() + "」（部件缺失或关系损坏）: " + message(ex), ex);
        }
    }

    StylesTable styles() {
        if (!stylesLoaded) {
            stylesLoaded = true;
            try {
                styles = reader.getStylesTable();
            } catch (Exception ex) {
                throw new SprigException("无法解析 XLSX 样式表（文件可能损坏）: " + message(ex), ex);
            }
        }
        return styles;
    }

    SharedStrings sharedStrings() {
        if (!sharedStringsLoaded) {
            sharedStringsLoaded = true;
            try {
                sharedStrings = new ReadOnlySharedStringsTable(pkg, false);
            } catch (Exception ex) {
                throw new SprigException("无法解析 XLSX 共享字符串表（文件可能损坏）: " + message(ex), ex);
            }
        }
        return sharedStrings;
    }

    @Override
    public void close() {
        try {
            pkg.close();
        } catch (IOException ex) {
            throw new SprigException("关闭 XLSX 工作簿失败: " + ex.getMessage(), ex);
        }
    }

    private static Meta readMeta(XSSFReader reader) throws Exception {
        List<SheetMeta> sheets = new ArrayList<>();
        boolean date1904 = false;
        try (InputStream in = reader.getWorkbookData()) {
            XMLStreamReader xml = XmlSupport.newReader(in);
            try {
                while (xml.hasNext()) {
                    if (xml.next() != XMLStreamConstants.START_ELEMENT) {
                        continue;
                    }
                    String local = xml.getLocalName();
                    if ("workbookPr".equals(local)) {
                        String value = XmlSupport.attr(xml, "date1904");
                        date1904 = "1".equals(value) || "true".equalsIgnoreCase(value);
                    } else if ("sheet".equals(local)) {
                        String name = XmlSupport.attr(xml, "name");
                        String rid = XmlSupport.relId(xml);
                        if (name == null || name.isEmpty() || rid == null || rid.isEmpty()) {
                            throw new SprigException("不是有效 XLSX：workbook.xml 中的工作表定义缺少名称或关系 ID");
                        }
                        int sheetId = parseInt(XmlSupport.attr(xml, "sheetId"));
                        sheets.add(new SheetMeta(name, sheetId, rid, XmlSupport.attr(xml, "state")));
                    }
                }
            } finally {
                XmlSupport.closeQuietly(xml);
            }
        }
        return new Meta(sheets, date1904);
    }

    private static int parseInt(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private static void closeQuietly(OPCPackage pkg) {
        if (pkg == null) {
            return;
        }
        try {
            pkg.close();
        } catch (IOException ignored) {
            // 打开失败后的清理失败不覆盖原始错误。
        }
    }

    private static String message(Throwable ex) {
        String message = ex.getMessage();
        return message == null || message.isBlank() ? ex.getClass().getSimpleName() : message;
    }
}
