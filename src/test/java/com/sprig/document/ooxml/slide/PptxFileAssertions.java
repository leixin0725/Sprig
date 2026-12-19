package com.sprig.document.ooxml.slide;

import org.apache.poi.sl.usermodel.Placeholder;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFGraphicFrame;
import org.apache.poi.xslf.usermodel.XSLFGroupShape;
import org.apache.poi.xslf.usermodel.XSLFNotes;
import org.apache.poi.xslf.usermodel.XSLFPictureShape;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xslf.usermodel.XSLFTableCell;
import org.apache.poi.xslf.usermodel.XSLFTableRow;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextRun;
import org.apache.poi.xslf.usermodel.XSLFTextShape;

import java.awt.geom.Rectangle2D;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 变异测试的独立 POI 状态核对与 ZIP 摘要（不复用生产核对代码），避免测试类超过 500 行。 */
final class PptxFileAssertions {

    private PptxFileAssertions() {
    }

    static List<List<String>> descriptions(Path file) throws IOException {
        try (XMLSlideShow show = new XMLSlideShow(Files.newInputStream(file))) {
            List<List<String>> slides = new ArrayList<>();
            for (XSLFSlide slide : show.getSlides()) {
                List<String> shapes = new ArrayList<>();
                for (XSLFShape shape : slide.getShapes()) {
                    shapes.add(describe(shape));
                }
                slides.add(shapes);
            }
            return slides;
        }
    }

    private static String describe(XSLFShape shape) {
        if (shape instanceof XSLFTextShape text) {
            return "TEXT:" + text.getText();
        }
        if (shape instanceof XSLFTable table) {
            StringBuilder builder = new StringBuilder("TABLE:");
            for (XSLFTableRow row : table.getRows()) {
                for (XSLFTableCell cell : row.getCells()) {
                    builder.append(cell.getText()).append('\u001f');
                }
            }
            return builder.toString();
        }
        if (shape instanceof XSLFGroupShape group) {
            StringBuilder builder = new StringBuilder("GROUP:");
            for (XSLFShape child : group.getShapes()) {
                if (child instanceof XSLFTextShape text) {
                    builder.append(text.getText()).append('\u001f');
                }
            }
            return builder.toString();
        }
        if (shape instanceof XSLFPictureShape picture) {
            return "PIC:" + picture.getPictureData().getFileName() + ":" + picture.getAnchor();
        }
        if (shape instanceof XSLFGraphicFrame frame && frame.hasChart()) {
            return "CHART:" + frame.getChart().getCTChart().xmlText();
        }
        return shape.getClass().getSimpleName();
    }

    static void assertOnlyTextChanged(List<List<String>> before, List<List<String>> after,
                                      int slideOneBased, int shapeOneBased, String expectedNewText) {
        assertEquals(before.size(), after.size());
        for (int s = 0; s < before.size(); s++) {
            assertEquals(before.get(s).size(), after.get(s).size());
            for (int k = 0; k < before.get(s).size(); k++) {
                if (s + 1 == slideOneBased && k + 1 == shapeOneBased) {
                    assertEquals("TEXT:" + expectedNewText, after.get(s).get(k));
                } else {
                    assertEquals(before.get(s).get(k), after.get(s).get(k),
                            "非目标形状不得变化: slide " + (s + 1) + " shape " + (k + 1));
                }
            }
        }
    }

    static List<String> anchors(Path file) throws IOException {
        try (XMLSlideShow show = new XMLSlideShow(Files.newInputStream(file))) {
            List<String> slides = new ArrayList<>();
            for (XSLFSlide slide : show.getSlides()) {
                List<String> shapes = new ArrayList<>();
                for (XSLFShape shape : slide.getShapes()) {
                    shapes.add(anchorText(shape));
                }
                slides.add(String.join("|", shapes));
            }
            return slides;
        }
    }

    private static String anchorText(XSLFShape shape) {
        Rectangle2D anchor = null;
        if (shape instanceof XSLFTextShape text) anchor = text.getAnchor();
        else if (shape instanceof XSLFTable table) anchor = table.getAnchor();
        else if (shape instanceof XSLFGroupShape group) anchor = group.getAnchor();
        else if (shape instanceof XSLFPictureShape picture) anchor = picture.getAnchor();
        else if (shape instanceof XSLFGraphicFrame frame) anchor = frame.getAnchor();
        if (anchor == null) {
            return "null";
        }
        return Math.round(anchor.getX() * 100) + "," + Math.round(anchor.getY() * 100) + ","
                + Math.round(anchor.getWidth() * 100) + "," + Math.round(anchor.getHeight() * 100);
    }

    static String anchorOf(Path file, int slideOneBased, int shapeOneBased) throws IOException {
        try (XMLSlideShow show = new XMLSlideShow(Files.newInputStream(file))) {
            return anchorText(show.getSlides().get(slideOneBased - 1).getShapes().get(shapeOneBased - 1));
        }
    }

    static String shapeText(Path file, int slideOneBased, int shapeOneBased) throws IOException {
        try (XMLSlideShow show = new XMLSlideShow(Files.newInputStream(file))) {
            XSLFShape shape = show.getSlides().get(slideOneBased - 1).getShapes().get(shapeOneBased - 1);
            assertTrue(shape instanceof XSLFTextShape, "shape " + shapeOneBased + " should be text");
            return ((XSLFTextShape) shape).getText();
        }
    }

    static int paragraphCount(Path file, int slideOneBased, int shapeOneBased) throws IOException {
        try (XMLSlideShow show = new XMLSlideShow(Files.newInputStream(file))) {
            XSLFTextShape shape = (XSLFTextShape) show.getSlides().get(slideOneBased - 1).getShapes().get(shapeOneBased - 1);
            return shape.getTextParagraphs().size();
        }
    }

    static String rPrXml(Path file, int slideOneBased, int shapeOneBased, int nonEmptyRunIndex) throws IOException {
        try (XMLSlideShow show = new XMLSlideShow(Files.newInputStream(file))) {
            XSLFTextShape shape = (XSLFTextShape) show.getSlides().get(slideOneBased - 1).getShapes().get(shapeOneBased - 1);
            List<XSLFTextRun> runs = new ArrayList<>();
            for (XSLFTextParagraph paragraph : shape.getTextParagraphs()) {
                for (XSLFTextRun run : paragraph.getTextRuns()) {
                    if (run.getRawText() != null && !run.getRawText().isEmpty()) {
                        runs.add(run);
                    }
                }
            }
            XSLFTextRun run = runs.get(nonEmptyRunIndex);
            return run.getRPr(false) == null ? "" : run.getRPr(false).xmlText();
        }
    }

    static String notesText(Path file, int slideOneBased) throws IOException {
        try (XMLSlideShow show = new XMLSlideShow(Files.newInputStream(file))) {
            XSLFSlide slide = show.getSlides().get(slideOneBased - 1);
            XSLFNotes notes = slide.getNotes();
            if (notes == null) {
                return "";
            }
            for (XSLFShape shape : notes.getShapes()) {
                if (shape instanceof XSLFTextShape text && text.getPlaceholder() == Placeholder.BODY) {
                    return text.getText();
                }
            }
            return "";
        }
    }

    static String text(XSLFSlide slide, Placeholder placeholder) {
        for (XSLFShape shape : slide.getShapes()) {
            if (shape instanceof XSLFTextShape text && text.getPlaceholder() == placeholder) {
                return text.getText();
            }
        }
        throw new AssertionError("no placeholder " + placeholder);
    }

    static XSLFTextShape body(XSLFSlide slide) {
        for (XSLFShape shape : slide.getShapes()) {
            if (shape instanceof XSLFTextShape text && text.getPlaceholder() == Placeholder.CONTENT) {
                return text;
            }
        }
        throw new AssertionError("no content placeholder");
    }

    static void assertPackageInvariants(Path source, Path output) throws IOException {
        assertEquals(entryNames(source), entryNames(output), "ZIP 条目集合应不变");
        assertTrue(digests(source, name -> name.startsWith("ppt/media/"))
                .equals(digests(output, name -> name.startsWith("ppt/media/"))), "媒体内容摘要应不变");
        assertTrue(digests(source, name -> name.endsWith(".rels"))
                .equals(digests(output, name -> name.endsWith(".rels"))), "关系内容摘要应不变");
        assertTrue(digests(source, name -> name.startsWith("ppt/charts/"))
                .equals(digests(output, name -> name.startsWith("ppt/charts/"))), "图表部件内容摘要应不变");
    }

    private static java.util.Set<String> entryNames(Path file) throws IOException {
        java.util.Set<String> names = new TreeSet<>();
        try (ZipFile zip = new ZipFile(file.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (!entry.isDirectory()) {
                    names.add(entry.getName());
                }
            }
        }
        return names;
    }

    private static Map<String, String> digests(Path file, Predicate<String> filter) throws IOException {
        Map<String, String> result = new TreeMap<>();
        try (ZipFile zip = new ZipFile(file.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory() || !filter.test(entry.getName())) {
                    continue;
                }
                try (InputStream in = zip.getInputStream(entry)) {
                    result.put(entry.getName(), hex(in.readAllBytes()));
                }
            }
        }
        return result;
    }

    static String hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
