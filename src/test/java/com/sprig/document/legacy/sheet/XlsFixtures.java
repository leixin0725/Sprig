package com.sprig.document.legacy.sheet;

import org.apache.poi.hssf.usermodel.HSSFCellStyle;
import org.apache.poi.hssf.usermodel.HSSFFormulaEvaluator;
import org.apache.poi.hssf.usermodel.HSSFRow;
import org.apache.poi.hssf.usermodel.HSSFSheet;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.poifs.filesystem.DirectoryEntry;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.util.CellRangeAddress;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** 测试夹具：用 HSSF 程序生成旧版 XLS（多表、中文、公式与缓存、日期样式、合并区、长表）及宏/加密/损坏样本。 */
final class XlsFixtures {

    private XlsFixtures() {
    }

    /**
     * 旧数据：A1:F5，合并区 B5:C5；公式含数字/文本/错误缓存；日期样式；=1+1 字面文本；布尔值。
     * 汇总：A1:B1，B1 = SUM(旧数据!B2:B3) 缓存 170。
     */
    static Path basic(Path dir) throws IOException {
        Path file = dir.resolve("legacy.xls");
        try (HSSFWorkbook wb = new HSSFWorkbook()) {
            HSSFSheet sheet = wb.createSheet("旧数据");
            String[] heads = {"姓名", "成绩", "备注", "日期", "是否及格", "校验"};
            Row head = sheet.createRow(0);
            for (int c = 0; c < heads.length; c++) {
                head.createCell(c).setCellValue(heads[c]);
            }
            Row r1 = sheet.createRow(1);
            r1.createCell(0).setCellValue("张三");
            r1.createCell(1).setCellValue(90);
            r1.createCell(2).setCellFormula("B2*2");
            r1.createCell(4).setCellValue(true);
            Row r2 = sheet.createRow(2);
            r2.createCell(0).setCellValue("李四");
            r2.createCell(1).setCellValue(80);
            r2.createCell(2).setCellFormula("SUM(B2:B3)");
            r2.createCell(3).setCellFormula("A2&\"同学\"");
            r2.createCell(5).setCellFormula("1/0");
            Row r3 = sheet.createRow(3);
            r3.createCell(0).setCellValue("合计");
            r3.createCell(1).setCellFormula("B2+B3");
            r3.createCell(2).setCellValue("=1+1");
            r3.createCell(4).setCellValue(false);
            Row r4 = sheet.createRow(4);
            r4.createCell(0).setCellValue(45300.0);
            HSSFCellStyle dateStyle = wb.createCellStyle();
            dateStyle.setDataFormat(wb.createDataFormat().getFormat("yyyy-mm-dd"));
            r4.getCell(0).setCellStyle(dateStyle);
            r4.createCell(1).setCellValue("合并标题");
            sheet.addMergedRegion(new CellRangeAddress(4, 4, 1, 2));

            HSSFSheet summary = wb.createSheet("汇总");
            Row sh = summary.createRow(0);
            sh.createCell(0).setCellValue("合计");
            sh.createCell(1).setCellFormula("SUM(旧数据!B2:B3)");
            HSSFFormulaEvaluator.evaluateAllFormulaCells(wb);
            write(wb, file);
        }
        return file;
    }

    /** 长表：120 数据行 × 3 列，第 11、111 行 C 列含“特殊检索词”；每行 C 列是较长的说明。 */
    static Path large(Path dir) throws IOException {
        Path file = dir.resolve("legacy-large.xls");
        try (HSSFWorkbook wb = new HSSFWorkbook()) {
            HSSFSheet sheet = wb.createSheet("长表");
            Row head = sheet.createRow(0);
            head.createCell(0).setCellValue("序号");
            head.createCell(1).setCellValue("名称");
            head.createCell(2).setCellValue("说明");
            for (int i = 1; i <= 120; i++) {
                Row row = sheet.createRow(i);
                row.createCell(0).setCellValue(i);
                row.createCell(1).setCellValue("名称" + i);
                row.createCell(2).setCellValue(i == 10 || i == 110
                        ? "特殊检索词出现在第" + i + "行"
                        : "这是一个用于测试旧版长表续读的说明单元格，内容比较长，需要按字符预算切分。片段" + i);
            }
            HSSFSheet summary = wb.createSheet("汇总");
            Row sh = summary.createRow(0);
            sh.createCell(0).setCellValue("合计");
            sh.createCell(1).setCellFormula("SUM(长表!A2:A121)");
            HSSFFormulaEvaluator.evaluateAllFormulaCells(wb);
            write(wb, file);
        }
        return file;
    }

    /**
     * 在旧版 XLS 的 OLE 目录树中注入 VBA 工程目录，模拟宏工作簿（仍可被 HSSFWorkbook 读取）。
     * POIFSFileSystem(File, false) 会就地修改底层文件，因此必须只对副本操作，绝不能打开 basic 本身。
     */
    static Path macro(Path dir) throws IOException {
        Path source = basic(dir);
        Path target = dir.resolve("macro.xls");
        Path work = dir.resolve("macro-work.xls");
        Files.copy(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        try (POIFSFileSystem fs = new POIFSFileSystem(target.toFile(), false)) {
            DirectoryEntry vba = fs.getRoot().createDirectory("_VBA_PROJECT_CUR");
            vba.createDirectory("VBA");
            vba.createDocument("dir", new ByteArrayInputStream(new byte[]{1, 2, 3}));
            try (OutputStream out = Files.newOutputStream(work)) {
                fs.writeFilesystem(out);
            }
        }
        Files.move(work, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        return target;
    }

    /** 加密样本：OLE 复合文档内仅含 EncryptedPackage / EncryptionInfo 流。 */
    static Path encrypted(Path dir) throws IOException {
        Path file = dir.resolve("encrypted.xls");
        try (POIFSFileSystem fs = new POIFSFileSystem()) {
            fs.getRoot().createDocument("EncryptedPackage", new ByteArrayInputStream(new byte[]{9, 9, 9}));
            fs.getRoot().createDocument("EncryptionInfo", new ByteArrayInputStream(new byte[]{1, 2}));
            try (OutputStream out = Files.newOutputStream(file)) {
                fs.writeFilesystem(out);
            }
        }
        return file;
    }

    /** 合法 OLE 复合文档但缺少 Workbook 流：HSSFWorkbook 解析失败，用于验证损坏提示保留 cause。 */
    static Path notWorkbook(Path dir) throws IOException {
        Path file = dir.resolve("not-workbook.xls");
        try (POIFSFileSystem fs = new POIFSFileSystem()) {
            fs.getRoot().createDocument("Foo", new ByteArrayInputStream(new byte[]{1, 2, 3}));
            try (OutputStream out = Files.newOutputStream(file)) {
                fs.writeFilesystem(out);
            }
        }
        return file;
    }

    /** 仅 OLE 魔数 + 垃圾字节的损坏文件。 */
    static Path corruptOle(Path dir) throws IOException {
        Path file = dir.resolve("corrupt-ole.xls");
        byte[] bytes = new byte[512];
        bytes[0] = (byte) 0xD0;
        bytes[1] = (byte) 0xCF;
        bytes[2] = 0x11;
        bytes[3] = (byte) 0xE0;
        bytes[4] = (byte) 0xA1;
        bytes[5] = (byte) 0xB1;
        bytes[6] = 0x1A;
        bytes[7] = (byte) 0xE1;
        Files.write(file, bytes);
        return file;
    }

    /** 非 OLE 文本。 */
    static Path text(Path dir) throws IOException {
        Path file = dir.resolve("text.xls");
        Files.writeString(file, "this is not an OLE workbook", StandardCharsets.UTF_8);
        return file;
    }

    /** ZIP 魔数文件（如把 xlsx 改名为 .xls），缺少 OLE 魔数。 */
    static Path zipAsXls(Path dir) throws IOException {
        Path file = dir.resolve("xlsx-as.xls");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new ZipEntry("xl/workbook.xml"));
            zip.write("<workbook/>".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return file;
    }

    static void write(HSSFWorkbook workbook, Path file) throws IOException {
        try (OutputStream out = Files.newOutputStream(file)) {
            workbook.write(out);
        }
    }
}
