package com.sprig.document.pdf;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode;
import org.apache.pdfbox.cos.COSBase;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * 书签/目录解析：物理页码从 1 起，命名目标与 GoTo 动作交由 PDFBox 解析。
 * 坏目标、循环引用、过深层级与超长目录都只记录 missing，不中断整份文档读取。
 */
final class PdfOutline {

    private static final int MAX_DEPTH = 10;
    private static final int MAX_ENTRIES = 1000;

    record Bookmark(int depth, String title, int page, String problem) {
        boolean resolved() {
            return page >= 1;
        }
    }

    record Result(List<Bookmark> bookmarks, List<String> missing) {
        Result {
            bookmarks = bookmarks == null ? List.of() : List.copyOf(bookmarks);
            missing = missing == null ? List.of() : List.copyOf(missing);
        }
    }

    private PdfOutline() {
    }

    static Result read(PDDocument document) {
        List<Bookmark> bookmarks = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        PDDocumentOutline root;
        try {
            root = document.getDocumentCatalog().getDocumentOutline();
        } catch (RuntimeException ex) {
            missing.add("书签/目录解析失败：" + PdfFiles.friendly(ex));
            return new Result(List.of(), missing);
        }
        if (root == null) {
            return new Result(List.of(), missing);
        }
        Set<COSBase> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        walk(document, root, 1, visited, bookmarks, missing);
        return new Result(bookmarks, missing);
    }

    private static void walk(PDDocument document, PDOutlineNode parent, int depth, Set<COSBase> visited,
                             List<Bookmark> bookmarks, List<String> missing) {
        if (depth > MAX_DEPTH) {
            missing.add("书签目录嵌套超过 " + MAX_DEPTH + " 层，更深层未解析");
            return;
        }
        PDOutlineItem child;
        try {
            child = parent.getFirstChild();
        } catch (RuntimeException ex) {
            missing.add("书签目录读取失败：" + PdfFiles.friendly(ex));
            return;
        }
        int siblings = 0;
        while (child != null) {
            if (bookmarks.size() >= MAX_ENTRIES) {
                missing.add("书签目录超过 " + MAX_ENTRIES + " 条，其余未解析");
                return;
            }
            if (++siblings > MAX_ENTRIES) {
                missing.add("书签目录同级条目异常，已停止解析");
                return;
            }
            if (!visited.add(child.getCOSObject())) {
                missing.add("书签目录存在循环引用，已停止解析");
                return;
            }
            try {
                String title = cleanTitle(child.getTitle());
                int page = resolvePage(document, child);
                String problem = null;
                if (page < 1) {
                    problem = "书签『" + title + "』的目标页无法解析";
                    missing.add(problem);
                }
                bookmarks.add(new Bookmark(depth, title, page, problem));
                walk(document, child, depth + 1, visited, bookmarks, missing);
            } catch (RuntimeException ex) {
                missing.add("书签条目解析失败，已跳过：" + PdfFiles.friendly(ex));
            }
            try {
                child = child.getNextSibling();
            } catch (RuntimeException ex) {
                missing.add("书签目录读取失败：" + PdfFiles.friendly(ex));
                return;
            }
        }
    }

    private static int resolvePage(PDDocument document, PDOutlineItem item) {
        try {
            PDPage page = item.findDestinationPage(document);
            if (page == null) {
                return -1;
            }
            return document.getPages().indexOf(page) + 1;
        } catch (IOException | RuntimeException ex) {
            return -1;
        }
    }

    private static String cleanTitle(String raw) {
        if (raw == null) {
            return "（无标题）";
        }
        String title = raw.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').strip();
        return title.isEmpty() ? "（无标题）" : title;
    }
}
