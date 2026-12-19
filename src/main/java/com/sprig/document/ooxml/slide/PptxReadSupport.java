package com.sprig.document.ooxml.slide;

import com.sprig.application.SprigException;
import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentFragment;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import org.apache.poi.xslf.usermodel.XMLSlideShow;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * PPTX 概览、范围读取与字符偏移续读。整页优先：一页能完整放下时不会拆开；整页超过预算或从页内游标续读时
 * 使用 {@code slide:N@offset} 游标；若已有完整页且剩余预算放不下下一页，则停在页边界并返回 {@code slide:N@0}。
 * 所有正文长度之和不超过 {@code request.maxChars}。
 */
final class PptxReadSupport {

    private static final String EXTRACTION = "TEXT_LAYER";

    private PptxReadSupport() {
    }

    static DocumentReadResult read(Path file, DocumentFormat format, DocumentReadRequest request) {
        PptxContainer.Validated validated = PptxContainer.validate(file);
        try (XMLSlideShow show = PptxContainer.openValidated(file, validated)) {
            List<PptxSlideContent.Slide> slides = PptxContentReader.read(show);
            if (slides.isEmpty()) {
                throw new SprigException("演示文稿不包含幻灯片，无法读取");
            }
            String title = file.getFileName().toString();
            return switch (request.mode()) {
                case OVERVIEW -> overview(format, slides, title, request.maxChars());
                case RANGE -> range(format, slides, title, request);
                case CONTINUE -> continueRead(format, slides, title, request);
            };
        } catch (RuntimeException ex) {
            if (ex instanceof SprigException sprig) {
                throw sprig;
            }
            throw new SprigException("读取 PPTX 失败: " + PptxContainer.friendly(ex), ex);
        } catch (java.io.IOException ex) {
            throw new SprigException("关闭 PPTX 失败: " + PptxContainer.friendly(ex), ex);
        }
    }

    private static DocumentReadResult overview(DocumentFormat format, List<PptxSlideContent.Slide> slides,
                                               String title, int maxChars) {
        String full = PptxSlideFormatter.overviewText(title, slides);
        return sliceOverview(format, slides, title, full, 0, maxChars);
    }

    private static DocumentReadResult sliceOverview(DocumentFormat format, List<PptxSlideContent.Slide> slides,
                                                    String title, String full, int offset, int maxChars) {
        if (offset < 0 || offset > full.length()) {
            throw new SprigException("概览续读游标偏移超出范围: " + offset + "（概览共 " + full.length() + " 字符）");
        }
        String rangeLabel = "slides:1-" + slides.size();
        List<String> baseMissing = collectMissing(slides);
        if (full.length() - offset <= maxChars) {
            String body = full.substring(offset);
            List<String> missing = new ArrayList<>(baseMissing);
            String coverage = "完整读取概览：" + rangeLabel + "（共 " + slides.size() + " 张）";
            return new DocumentReadResult(format, "", title, coverage, true, null,
                    List.of(new DocumentFragment(rangeLabel, body, EXTRACTION, missing, true)), missing);
        }
        int end = TextSlicing.safeEnd(full, offset, maxChars);
        String body = full.substring(offset, end);
        String cursor = SlideLocation.overviewCursor(end);
        List<String> missing = new ArrayList<>(baseMissing);
        missing.add("概览文本超过字符预算 " + maxChars + "，已截断；请用 continuation 继续读取概览");
        String coverage = "部分读取概览：" + rangeLabel + "（字符 " + offset + "-" + end + "，共 " + full.length()
                + " 字符），下一段自 " + cursor + " 继续";
        return new DocumentReadResult(format, "", title, coverage, false, cursor,
                List.of(new DocumentFragment(rangeLabel, body, EXTRACTION, missing, false)), missing);
    }

    private static DocumentReadResult range(DocumentFormat format, List<PptxSlideContent.Slide> slides,
                                            String title, DocumentReadRequest request) {
        SlideLocation.SlideRange range = SlideLocation.range(request.location(), slides.size());
        return sliceSlides(format, slides, title, range.start(), range.end(), 0, request.maxChars());
    }

    private static DocumentReadResult continueRead(DocumentFormat format, List<PptxSlideContent.Slide> slides,
                                                   String title, DocumentReadRequest request) {
        if (request.cursor().isBlank()) {
            throw new SprigException("续读模式必须提供 cursor（如 slide:2@120 或 overview@500）");
        }
        SlideLocation.Cursor cursor = SlideLocation.cursor(request.cursor());
        if (cursor.overview()) {
            String full = PptxSlideFormatter.overviewText(title, slides);
            return sliceOverview(format, slides, title, full, cursor.offset(), request.maxChars());
        }
        if (cursor.slide() < 1 || cursor.slide() > slides.size() || cursor.end() > slides.size()) {
            throw new SprigException("读取游标超出演示文稿: slide:" + cursor.slide() + "（共 " + slides.size() + " 张）");
        }
        return sliceSlides(format, slides, title, cursor.slide(), cursor.end(), cursor.offset(), request.maxChars());
    }

    private static DocumentReadResult sliceSlides(DocumentFormat format, List<PptxSlideContent.Slide> slides,
                                                  String title, int start, int end, int initialOffset, int maxChars) {
        List<DocumentFragment> fragments = new ArrayList<>();
        Set<String> missingAll = new LinkedHashSet<>();
        StringBuilder returned = new StringBuilder();
        String continuation = null;
        int offset = initialOffset;
        int lastCovered = start - 1;
        for (int slideNo = start; slideNo <= end; slideNo++) {
            PptxSlideContent.Slide slide = slides.get(slideNo - 1);
            String block = PptxSlideFormatter.slideText(slide);
            if (offset > block.length()) {
                throw new SprigException("读取游标偏移 " + offset + " 超出第 " + slideNo + " 张幻灯片内容长度 "
                        + block.length() + "，无法续读");
            }
            if (offset == block.length()) {
                offset = 0;
                lastCovered = slideNo;
                continue;
            }
            int remaining = maxChars - returned.length();
            if (offset == 0 && block.length() <= remaining) {
                List<String> slideMissing = new ArrayList<>(slide.missing());
                fragments.add(new DocumentFragment("slide:" + slideNo, block, EXTRACTION,
                        slideMissing, true));
                missingAll.addAll(slideMissing);
                returned.append(block);
                lastCovered = slideNo;
                continue;
            }
            if (offset == 0 && returned.length() > 0) {
                // 整页优先：已返回完整页时，不在剩余预算里硬塞下一页的片段，停在页边界。
                continuation = nextCursor(start, end, slideNo, 0);
                break;
            }
            if (remaining <= 0) {
                continuation = nextCursor(start, end, slideNo, offset);
                break;
            }
            int endIndex = TextSlicing.safeEnd(block, offset, remaining);
            if (endIndex <= offset) {
                // 极端情况下安全切分无法前进（代理对边界），回退到下一页或报错，避免死循环。
                if (returned.length() == 0 && offset == 0) {
                    throw new SprigException("第 " + slideNo + " 张幻灯片内容无法按当前字符预算切分");
                }
                continuation = nextCursor(start, end, slideNo, offset);
                break;
            }
            String body = block.substring(offset, endIndex);
            boolean pageDone = endIndex >= block.length();
            List<String> slideMissing = new ArrayList<>(slide.missing());
            if (!pageDone) {
                slideMissing.add("第 " + slideNo + " 张幻灯片内容超出字符预算，已截断；请按 continuation 继续读取");
            }
            String location = offset == 0 ? "slide:" + slideNo : SlideLocation.slideCursor(slideNo, offset);
            fragments.add(new DocumentFragment(location, body, EXTRACTION, slideMissing, pageDone));
            missingAll.addAll(slideMissing);
            returned.append(body);
            lastCovered = slideNo;
            if (!pageDone) {
                continuation = nextCursor(start, end, slideNo, endIndex);
                break;
            }
            offset = 0;
        }
        boolean complete = continuation == null;
        if (!complete) {
            missingAll.add("本次返回受字符预算或页边界限制，剩余内容请用 continuation 继续读取");
        }
        String coverage = coverage(start, lastCovered, complete, continuation);
        return new DocumentReadResult(format, "", title, coverage, complete, continuation,
                List.copyOf(fragments), List.copyOf(missingAll));
    }

    /** 单页范围续读沿用 slide:N@offset；多页范围在未到结束页前附带 !结束页，避免续读越过原请求范围。 */
    private static String nextCursor(int start, int end, int slideNo, int offset) {
        return start == end ? SlideLocation.slideCursor(slideNo, offset)
                : SlideLocation.slideCursor(slideNo, offset, end);
    }

    private static String coverage(int start, int lastCovered, boolean complete, String continuation) {
        String range;
        if (lastCovered < start) {
            range = "slide:" + start;
        } else if (lastCovered == start) {
            range = "slide:" + start;
        } else {
            range = "slides:" + start + "-" + lastCovered;
        }
        String prefix = complete ? "完整读取 " : "部分读取 ";
        return prefix + range + (continuation == null ? "" : "，下一段自 " + continuation + " 继续");
    }

    private static List<String> collectMissing(List<PptxSlideContent.Slide> slides) {
        Set<String> missing = new LinkedHashSet<>();
        for (PptxSlideContent.Slide slide : slides) {
            missing.addAll(slide.missing());
        }
        return List.copyOf(missing);
    }
}
