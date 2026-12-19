package com.sprig.document.ooxml.sheet;

import org.apache.poi.common.usermodel.HyperlinkType;
import org.apache.poi.poifs.filesystem.DirectoryEntry;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.ClientAnchor;
import org.apache.poi.ss.usermodel.CreationHelper;
import org.apache.poi.ss.usermodel.Hyperlink;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFClientAnchor;
import org.apache.poi.xssf.usermodel.XSSFDrawing;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFFormulaEvaluator;
import org.apache.poi.xssf.usermodel.XSSFHyperlink;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** 测试夹具：用 POI 程序生成 XLSX（多表、中文、公式与缓存、合并区、样式、媒体、外部超链接、大表与超预算表）。 */
final class XlsxFixtures {

    static final String LONG_TEXT_PREFIX = "长文本：";
    static final String LONG_TEXT_UNIT = "很长的内容。";
    static final int LONG_TEXT_REPEAT = 100;
    static final String LONG_CELL_DISPLAY = LONG_TEXT_PREFIX + LONG_TEXT_UNIT.repeat(LONG_TEXT_REPEAT) + "结束";

    private XlsxFixtures() {
    }

    /**
     * 数据（A1:G9，2 个合并区，5 个已缓存公式，日期/布尔/错误/文本公式/前导零文本，表头加粗）：
     * 汇总（AVERAGE 引用跨表范围）、备注（含超长单元格）、隐藏页（隐藏）。
     */
    static Path basic(Path dir) throws IOException {
        Path file = dir.resolve("basic.xlsx");
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            XSSFSheet data = wb.createSheet("数据");
            XSSFCellStyle header = wb.createCellStyle();
            XSSFFont bold = wb.createFont();
            bold.setBold(true);
            header.setFont(bold);
            XSSFCellStyle dateStyle = wb.createCellStyle();
            dateStyle.setDataFormat(wb.createDataFormat().getFormat("yyyy-mm-dd"));

            String[] heads = {"姓名", "成绩", "备注", "日期", "是否及格", "校验", "文本公式"};
            Row head = data.createRow(0);
            for (int c = 0; c < heads.length; c++) {
                Cell cell = head.createCell(c);
                cell.setCellValue(heads[c]);
                cell.setCellStyle(header);
            }
            String[] names = {"张三", "李四", "王五", "赵六"};
            int[] scores = {90, 80, 70, 60};
            String[] notes = {"三好学生", "组长", "组员", "组员"};
            boolean[] pass = {true, true, false, false};
            for (int i = 0; i < 4; i++) {
                Row row = data.createRow(i + 1);
                row.createCell(0).setCellValue(names[i]);
                row.createCell(1).setCellValue(scores[i]);
                row.createCell(2).setCellValue(notes[i]);
                Cell date = row.createCell(3);
                date.setCellValue(45300 + i); // 2024-01-09 起连续四天
                date.setCellStyle(dateStyle);
                row.createCell(4).setCellValue(pass[i]);
            }
            data.getRow(1).createCell(6).setCellValue("00123");
            Row total = data.createRow(5);
            total.createCell(0).setCellValue("合计");
            total.createCell(1).setCellFormula("SUM(B2:B5)");
            total.createCell(2).setCellFormula("B6/4");
            total.createCell(3).setCellFormula("A2&\"同学\"");
            total.createCell(4).setCellFormula("B6>200");
            total.createCell(5).setCellFormula("1/0");
            total.createCell(6).setCellValue("=1+1");
            Row merged = data.createRow(7);
            merged.createCell(0).setCellValue("合并标题");
            merged.createCell(2).setCellValue("右侧");
            data.addMergedRegion(new CellRangeAddress(7, 7, 0, 1));
            data.addMergedRegion(new CellRangeAddress(7, 7, 2, 3));
            Row absent = data.createRow(8);
            absent.createCell(0).setCellValue("缺勤");
            absent.createCell(1).setCellValue(12);

            XSSFSheet summary = wb.createSheet("汇总");
            Row sh = summary.createRow(0);
            sh.createCell(0).setCellValue("项目");
            sh.createCell(1).setCellValue("数值");
            Row s1 = summary.createRow(1);
            s1.createCell(0).setCellValue("人数");
            s1.createCell(1).setCellValue(5);
            Row s2 = summary.createRow(2);
            s2.createCell(0).setCellValue("平均分");
            s2.createCell(1).setCellFormula("AVERAGE(数据!B2:B5)");

            XSSFSheet notesSheet = wb.createSheet("备注");
            notesSheet.createRow(0).createCell(0).setCellValue("说明");
            notesSheet.createRow(1).createCell(0).setCellValue(LONG_CELL_DISPLAY);

            XSSFSheet hidden = wb.createSheet("隐藏页");
            hidden.createRow(0).createCell(0).setCellValue("隐藏数据");
            wb.setSheetHidden(3, true);

            XSSFFormulaEvaluator.evaluateAllFormulaCells(wb);
            write(wb, file);
        }
        return file;
    }

    /** 含图片、外部超链接、合并区、公式与第二张表的媒体/不变量夹具。 */
    static Path media(Path dir) throws IOException {
        Path file = dir.resolve("media.xlsx");
        BufferedImage image = new BufferedImage(6, 6, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, 0xFF0000);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            XSSFSheet sheet = wb.createSheet("含图");
            Row r0 = sheet.createRow(0);
            r0.createCell(0).setCellValue("原值");
            r0.createCell(1).setCellFormula("A1&\"!\"");
            r0.createCell(2).setCellValue("标题");
            sheet.addMergedRegion(new CellRangeAddress(0, 0, 2, 3));
            CreationHelper helper = wb.getCreationHelper();
            Hyperlink hyperlink = helper.createHyperlink(HyperlinkType.URL);
            hyperlink.setAddress("https://example.com/a");
            r0.getCell(0).setHyperlink(hyperlink);
            Row r1 = sheet.createRow(1);
            r1.createCell(0).setCellValue(10);
            r1.createCell(1).setCellValue("待改");
            int pictureIndex = wb.addPicture(png.toByteArray(), Workbook.PICTURE_TYPE_PNG);
            XSSFDrawing drawing = sheet.createDrawingPatriarch();
            XSSFClientAnchor anchor = new XSSFClientAnchor(0, 0, 0, 0, 4, 2, 6, 4);
            drawing.createPicture(anchor, pictureIndex);
            XSSFSheet other = wb.createSheet("其他");
            other.createRow(0).createCell(0).setCellFormula("1+2");
            XSSFFormulaEvaluator.evaluateAllFormulaCells(wb);
            write(wb, file);
        }
        return file;
    }

    /** 100,000 数据行 × 4 列的大表；“特殊关键词”出现于第 101、90001 行，“末尾关键词”仅出现于第 90001 行。 */
    static Path large(Path dir) throws IOException {
        Path file = dir.resolve("large.xlsx");
        try (SXSSFWorkbook wb = new SXSSFWorkbook(200)) {
            SXSSFSheetAccess.setCompress(wb);
            org.apache.poi.ss.usermodel.Sheet sheet = wb.createSheet("大表");
            Row head = sheet.createRow(0);
            head.createCell(0).setCellValue("序号");
            head.createCell(1).setCellValue("名称");
            head.createCell(2).setCellValue("数值");
            head.createCell(3).setCellValue("说明");
            final int rows = 100_000;
            for (int i = 1; i <= rows; i++) {
                Row row = sheet.createRow(i);
                row.createCell(0).setCellValue(i);
                row.createCell(1).setCellValue(i == 101 || i == 90_001 ? "特殊关键词目标行" + i : "名称" + i);
                Cell third = row.createCell(2);
                if (i == 90_001) {
                    third.setCellValue("末尾关键词90001");
                } else {
                    third.setCellValue(i * 2.0);
                }
                row.createCell(3).setCellValue(i == 101 || i == 90_001 ? "含特殊关键词的说明" : "普通说明" + i);
            }
            write(wb, file);
        }
        return file;
    }

    /** 20,500 行 × 2 列：超过 20,000 行预算（41,000 单元格本身未超）。 */
    static Path oversizedRows(Path dir) throws IOException {
        return simpleTable(dir.resolve("oversized-rows.xlsx"), 20_500, 2);
    }

    /** 500 行 × 401 列 = 200,500 单元格：行数未超，单元格预算超限。 */
    static Path oversizedCells(Path dir) throws IOException {
        return simpleTable(dir.resolve("oversized-cells.xlsx"), 500, 401);
    }

    private static Path simpleTable(Path file, int rows, int cols) throws IOException {
        try (SXSSFWorkbook wb = new SXSSFWorkbook(200)) {
            org.apache.poi.ss.usermodel.Sheet sheet = wb.createSheet("大表");
            for (int r = 0; r < rows; r++) {
                Row row = sheet.createRow(r);
                for (int c = 0; c < cols; c++) {
                    if (c == 0) {
                        row.createCell(c).setCellValue(r + 1);
                    } else {
                        row.createCell(c).setCellValue("v" + c);
                    }
                }
            }
            write(wb, file);
        }
        return file;
    }

    /** 数据表末尾有空样式行：第 2 行（Excel 3）与第 5 行（Excel 5）只有空白样式单元格；最后一个非空行是 Excel 第 4 行。 */
    static Path blankTrailing(Path dir) throws IOException {
        Path file = dir.resolve("blank-trailing.xlsx");
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            XSSFSheet sheet = wb.createSheet("数据");
            XSSFCellStyle style = wb.createCellStyle();
            style.setDataFormat(wb.createDataFormat().getFormat("0.00"));
            Row r0 = sheet.createRow(0);
            r0.createCell(0).setCellValue("表头");
            r0.createCell(1).setCellValue("数值");
            Row r1 = sheet.createRow(1);
            r1.createCell(0).setCellValue("第一行");
            r1.createCell(1).setCellFormula("1+1");
            Row blank2 = sheet.createRow(2);
            blank2.createCell(0).setCellStyle(style);
            Row r3 = sheet.createRow(3);
            r3.createCell(0).setCellValue("第三行");
            r3.createCell(1).setCellValue(3);
            Row blank4 = sheet.createRow(4);
            blank4.createCell(0).setCellStyle(style);
            XSSFFormulaEvaluator.evaluateAllFormulaCells(wb);
            write(wb, file);
        }
        return file;
    }

    /** 2 行 × 30 列（A..AD）：用于验证 defaultLocation 截断与默认读取前 26 列。 */
    static Path wide(Path dir) throws IOException {
        Path file = dir.resolve("wide.xlsx");
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            XSSFSheet sheet = wb.createSheet("宽表");
            for (int r = 0; r < 2; r++) {
                Row row = sheet.createRow(r);
                for (int c = 0; c < 30; c++) {
                    row.createCell(c).setCellValue("列" + (c + 1));
                }
            }
            write(wb, file);
        }
        return file;
    }

    /** 空工作表。 */
    static Path empty(Path dir) throws IOException {
        Path file = dir.resolve("empty.xlsx");
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            wb.createSheet("空表");
            write(wb, file);
        }
        return file;
    }

    static void write(Workbook workbook, Path file) throws IOException {
        try (OutputStream out = Files.newOutputStream(file)) {
            workbook.write(out);
        }
    }

    // ---------------------------------------------------------------- 派生损坏/活动内容样本

    /** 复制一份工作簿并追加活动内容部件（包含 vbaProject.bin 的合法 content type 声明，使 OPCPackage 仍可打开）。 */
    static Path withActiveContent(Path source, Path dir, String name) throws IOException {
        Path target = dir.resolve(name);
        String contentTypes = new String(readZipEntry(source, "[Content_Types].xml"), StandardCharsets.UTF_8);
        String patched = contentTypes.replace("</Types>",
                "<Override PartName=\"/xl/vbaProject.bin\" ContentType=\"application/vnd.ms-office.vbaProject\"/></Types>");
        Map<String, byte[]> changes = new LinkedHashMap<>();
        changes.put("xl/vbaProject.bin", new byte[]{1, 2, 3, 4, 5});
        changes.put("[Content_Types].xml", patched.getBytes(StandardCharsets.UTF_8));
        rewriteZip(source, target, changes);
        return target;
    }

    /** 去掉首表 dimension 声明，验证读取回退到流式结构统计。 */
    static Path withoutDimension(Path source, Path dir, String name) throws IOException {
        Path target = dir.resolve(name);
        String sheetXml = new String(readZipEntry(source, "xl/worksheets/sheet1.xml"), StandardCharsets.UTF_8);
        String stripped = sheetXml.replaceAll("<dimension[^>]*/>", "");
        rewriteZip(source, target, Map.of("xl/worksheets/sheet1.xml",
                stripped.getBytes(StandardCharsets.UTF_8)));
        return target;
    }

    /** 把指定工作表 XML 替换为截断的非法 XML，验证损坏文件给出 SprigException 并保留 cause。 */
    static Path corruptSheet(Path source, Path dir, String name) throws IOException {
        Path target = dir.resolve(name);
        String broken = "<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">"
                + "<sheetData><row r=\"1\"><c r=\"A1\"><v>1";
        rewriteZip(source, target, Map.of("xl/worksheets/sheet1.xml",
                broken.getBytes(StandardCharsets.UTF_8)));
        return target;
    }

    /** 加密 OOXML 容器：OLE 复合文档内仅含 EncryptedPackage / EncryptionInfo 流。 */
    static Path encryptedOoxml(Path dir) throws IOException {
        Path file = dir.resolve("encrypted.xlsx");
        try (POIFSFileSystem fs = new POIFSFileSystem()) {
            fs.getRoot().createDocument("EncryptedPackage", new ByteArrayInputStream(new byte[]{9, 9, 9}));
            fs.getRoot().createDocument("EncryptionInfo", new ByteArrayInputStream(new byte[]{1, 2}));
            try (OutputStream out = Files.newOutputStream(file)) {
                fs.writeFilesystem(out);
            }
        }
        return file;
    }

    /** 普通 OLE 复合文档（含 Workbook 流但无加密标记），扩展名用 .xlsx 时用来验证“不是有效 XLSX”。 */
    static Path plainOle(Path dir, String name) throws IOException {
        Path file = dir.resolve(name);
        try (POIFSFileSystem fs = new POIFSFileSystem()) {
            fs.getRoot().createDocument("Workbook", new ByteArrayInputStream(new byte[]{1, 2, 3, 4}));
            try (OutputStream out = Files.newOutputStream(file)) {
                fs.writeFilesystem(out);
            }
        }
        return file;
    }

    /**
     * 3,000 行 × 3 列；第 2500 行的 B 列被改写成指向不存在的共享字符串（999999）。
     * 只读 A1:D10 应完全不触碰该行而成功；读到第 2500 行则必须报损坏，用于证明范围读取提前停止。
     */
    static Path beyondRangeProbe(Path dir) throws IOException {
        Path clean = dir.resolve("probe-clean.xlsx");
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            XSSFSheet sheet = wb.createSheet("大表");
            Row head = sheet.createRow(0);
            head.createCell(0).setCellValue("序号");
            head.createCell(1).setCellValue("名称");
            head.createCell(2).setCellValue("说明");
            for (int i = 1; i <= 3000; i++) {
                Row row = sheet.createRow(i);
                row.createCell(0).setCellValue(i);
                row.createCell(1).setCellValue("名称" + i);
                row.createCell(2).setCellValue("说明" + i);
            }
            write(wb, clean);
        }
        Path file = dir.resolve("probe-beyond.xlsx");
        String sheetXml = new String(readZipEntry(clean, "xl/worksheets/sheet1.xml"), StandardCharsets.UTF_8);
        String patched = sheetXml.replaceFirst("(<c r=\"B2500\"[^>]*t=\"s\"[^>]*><v>)\\d+(</v>)", "$1999999$2");
        if (patched.equals(sheetXml)) {
            throw new IllegalStateException("未能定位 B2500 的共享字符串引用，夹具生成失败");
        }
        rewriteZip(clean, file, Map.of("xl/worksheets/sheet1.xml", patched.getBytes(StandardCharsets.UTF_8)));
        Files.deleteIfExists(clean);
        return file;
    }

    /** 在 OLE 复合文档中注入 VBA 目录（用于 XLS 宏检测）；若用于 XLSX 则只是普通 OLE。 */
    static Path injectOleVba(Path source, Path target) throws IOException {
        try (POIFSFileSystem fs = new POIFSFileSystem(source.toFile(), false)) {
            DirectoryEntry vba = fs.getRoot().createDirectory("_VBA_PROJECT_CUR");
            vba.createDirectory("VBA");
            vba.createDocument("dir", new ByteArrayInputStream(new byte[]{1, 2, 3}));
            try (OutputStream out = Files.newOutputStream(target)) {
                fs.writeFilesystem(out);
            }
        }
        return target;
    }

    static Path copy(Path source, Path target) throws IOException {
        Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
        return target;
    }

    static byte[] readZipEntry(Path zipFile, String name) throws IOException {
        try (ZipFile zip = new ZipFile(zipFile.toFile())) {
            ZipEntry entry = zip.getEntry(name);
            if (entry == null) {
                throw new IOException("ZIP 中缺少条目: " + name);
            }
            try (InputStream in = zip.getInputStream(entry)) {
                return in.readAllBytes();
            }
        }
    }

    static Set<String> zipEntryNames(Path zipFile) throws IOException {
        Set<String> names = new HashSet<>();
        try (ZipFile zip = new ZipFile(zipFile.toFile())) {
            zip.stream().filter(entry -> !entry.isDirectory()).forEach(entry -> names.add(entry.getName()));
        }
        return names;
    }

    /** 重写 ZIP：替换/新增给定条目，其余条目原样复制。 */
    static void rewriteZip(Path source, Path target, Map<String, byte[]> replacements) throws IOException {
        Set<String> written = new HashSet<>();
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(source));
             ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(target))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName();
                byte[] data = replacements.containsKey(name) ? replacements.get(name) : in.readAllBytes();
                out.putNextEntry(new ZipEntry(name));
                out.write(data);
                out.closeEntry();
                written.add(name);
            }
            for (Map.Entry<String, byte[]> change : replacements.entrySet()) {
                if (!written.contains(change.getKey())) {
                    out.putNextEntry(new ZipEntry(change.getKey()));
                    out.write(change.getValue());
                    out.closeEntry();
                }
            }
        }
    }

    static Map<String, byte[]> mapOf(String key, byte[] value) {
        Map<String, byte[]> map = new HashMap<>();
        map.put(key, value);
        return map;
    }

    // SXSSF 的临时文件压缩关闭与否不影响结果；单独抽出以避免主流程出现无关告警。
    private static final class SXSSFSheetAccess {
        static void setCompress(SXSSFWorkbook workbook) {
            workbook.setCompressTempFiles(false);
        }
    }
}
