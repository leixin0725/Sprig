package com.sprig.document.support;

import com.sprig.application.SprigException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContainerSecurityTest {

    @TempDir
    Path tempDir;

    private Path zip(String name, String... entriesAndBodies) throws IOException {
        Path file = tempDir.resolve(name);
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(file))) {
            for (int i = 0; i < entriesAndBodies.length; i += 2) {
                out.putNextEntry(new ZipEntry(entriesAndBodies[i]));
                out.write(entriesAndBodies[i + 1].getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return file;
    }

    private byte[] nestedZip(String... entriesAndBodies) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(buffer)) {
            for (int i = 0; i < entriesAndBodies.length; i += 2) {
                out.putNextEntry(new ZipEntry(entriesAndBodies[i]));
                out.write(entriesAndBodies[i + 1].getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return buffer.toByteArray();
    }

    @Test
    void allowsEmbeddedChartWorkbookButFlagsNestedMacrosOrBinaryEmbeddings() throws IOException {
        byte[] cleanWorkbook = nestedZip("xl/workbook.xml", "<workbook/>", "xl/worksheets/sheet1.xml", "<worksheet/>");
        byte[] macroWorkbook = nestedZip("xl/workbook.xml", "<workbook/>", "xl/vbaProject.bin", "macro");

        Path chartWithData = tempDir.resolve("chart-safe.pptx");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(chartWithData))) {
            out.putNextEntry(new ZipEntry("ppt/presentation.xml"));
            out.write("<presentation/>".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            out.putNextEntry(new ZipEntry("ppt/embeddings/Microsoft_Excel_Sheet1.xlsx"));
            out.write(cleanWorkbook);
            out.closeEntry();
        }
        var safe = ContainerSecurity.scanZip(chartWithData);
        assertFalse(safe.activeContent(), "普通图表内嵌 xlsx 不应被当作活动内容: " + safe.activityHits());
        assertFalse(safe.macroContent());

        Path chartWithMacro = tempDir.resolve("chart-macro.pptx");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(chartWithMacro))) {
            out.putNextEntry(new ZipEntry("ppt/presentation.xml"));
            out.write("<presentation/>".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            out.putNextEntry(new ZipEntry("ppt/embeddings/Microsoft_Excel_Sheet1.xlsx"));
            out.write(macroWorkbook);
            out.closeEntry();
        }
        assertTrue(ContainerSecurity.scanZip(chartWithMacro).activeContent());
        assertTrue(ContainerSecurity.scanZip(chartWithMacro).macroContent());

        Path oleEmbedded = tempDir.resolve("object.docx");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(oleEmbedded))) {
            out.putNextEntry(new ZipEntry("word/document.xml"));
            out.write("<document/>".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
            out.putNextEntry(new ZipEntry("word/embeddings/oleObject1.bin"));
            out.write(new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0});
            out.closeEntry();
        }
        assertTrue(ContainerSecurity.scanZip(oleEmbedded).activeContent());

        Path vba = zip("macro.docx", "word/document.xml", "<document/>", "word/vbaProject.bin", "macro");
        assertTrue(ContainerSecurity.scanZip(vba).activeContent());
        assertTrue(ContainerSecurity.scanZip(vba).macroContent());
    }

    @Test
    void rejectsXmlExternalEntitiesTraversalAndExcessiveEntries() throws IOException {
        Path doctype = zip("doctype.docx", "word/document.xml",
                "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><x>&e;</x>");
        SprigException entity = assertThrows(SprigException.class, () -> ContainerSecurity.scanZip(doctype));
        assertTrue(entity.getMessage().contains("DOCTYPE") || entity.getMessage().contains("外部实体"));

        Path traversal = zip("traversal.xlsx", "../evil.txt", "x", "xl/workbook.xml", "<workbook/>");
        SprigException path = assertThrows(SprigException.class, () -> ContainerSecurity.scanZip(traversal));
        assertTrue(path.getMessage().contains("越界"));

        Path huge = zip("entries.xlsx", "xl/workbook.xml", "<workbook/>");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(huge))) {
            for (int i = 0; i < 5001; i++) {
                out.putNextEntry(new ZipEntry("xl/a" + i + ".xml"));
                out.write("<x/>".getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        SprigException limit = assertThrows(SprigException.class, () -> ContainerSecurity.scanZip(huge));
        assertTrue(limit.getMessage().contains("5000"));
    }
}
