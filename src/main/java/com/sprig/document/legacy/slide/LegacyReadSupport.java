package com.sprig.document.legacy.slide;

import com.sprig.application.SprigException;
import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentFragment;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import org.apache.poi.hslf.usermodel.HSLFSlideShow;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 旧版 PPT 只读概览、范围读取与字符偏移续读，预算与游标语义与 PPTX 适配器一致：
 * 整页优先，整页放不下或从页内续读时使用 {@code slide:N@offset}，已有完整页且下一页放不下时停在页边界。
 */
final class LegacyReadSupport {

    private static final String EXTRACTION = "TEXT_LAYER";

    private LegacyReadSupport() {
    }

    static DocumentReadResult read(Path file, DocumentFormat format, DocumentReadRequest request) {
        LegacyPptFile.Validated validated = LegacyPptFile.validate(file);
        try (HSLFSlideShow show = LegacyPptFile.open(file)) {
            List<LegacySlideContent.Slide> slides = LegacyContentReader.read(show);
            if (slides.isEmpty()) {
                throw new SprigException("演示文稿不包含幻灯片，无法读取");
            }
            String title = file.getFileName().toString();
            return switch (request.mode()) {
                case OVERVIEW -> overview(format, slides, title, request.maxChars());
                case RANGE -> range(format, slides, title, request);
                case CONTINUE -> continueRead(format, slides, title, request);
            };
        } catch (SprigException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new SprigException("关闭旧版 PPT 失败: " + LegacyPptFile.friendly(ex), ex);
        } catch (RuntimeException ex) {
            throw new SprigException("读取旧版 PPT 失败: " + LegacyPptFile.friendly(ex), ex);
        }
    }

    private static DocumentReadResult overview(DocumentFormat format, List<LegacySlideContent.Slide> slides,
                                               String title, int maxChars) {
        String full = LegacySlideFormatter.overviewText(title, slides);
        return sliceOverview(format, slides, title, full, 0, maxChars);
    }

    private static DocumentReadResult sliceOverview(DocumentFormat format, List<LegacySlideContent.Slide> slides,
                                                    String title, String full, int offset, int maxChars) {
        if (offset < 0 || offset > full.length()) {
            throw new SprigException("概览续读游标偏移超出范围: " + offset + "（概览共 " + full.length() + " 字符）");
        }
        String rangeLabel = "slides:1-" + slides.size();
        List<String> baseMissing = collectMissing(slides);
        if (full.length() - offset <= maxChars) {
            List<String> missing = new ArrayList<>(baseMissing);
            String coverage = "完整读取概览：" + rangeLabel + "（共 " + slides.size() + " 张）";
            return new DocumentReadResult(format, "", title, coverage, true, null,
                    List.of(new DocumentFragment(rangeLabel, full.substring(offset), EXTRACTION, missing, true)), missing);
        }
        int end = TextSlicing.safeEnd(full, offset, maxChars);
        String cursor = LegacySlideLocation.overviewCursor(end);
        List<String> missing = new ArrayList<>(baseMissing);
        missing.add("概览文本超过字符预算 " + maxChars + "，已截断；请用 continuation 继续读取概览");
        String coverage = "部分读取概览：" + rangeLabel + "（字符 " + offset + "-" + end + "，共 " + full.length()
                + " 字符），下一段自 " + cursor + " 继续";
        return new DocumentReadResult(format, "", title, coverage, false, cursor,
                List.of(new DocumentFragment(rangeLabel, full.substring(offset, end), EXTRACTION, missing, false)), missing);
    }

    private static DocumentReadResult range(DocumentFormat format, List<LegacySlideContent.Slide> slides,
                                            String title, DocumentReadRequest request) {
        LegacySlideLocation.SlideRange range = LegacySlideLocation.range(request.location(), slides.size());
        return sliceSlides(format, slides, title, range.start(), range.end(), 0, request.maxChars());
    }

    private static DocumentReadResult continueRead(DocumentFormat format, List<LegacySlideContent.Slide> slides,
                                                   String title, DocumentReadRequest request) {
        if (request.cursor().isBlank()) {
            throw new SprigException("续读模式必须提供 cursor（如 slide:2@120 或 overview@500）");
        }
        LegacySlideLocation.Cursor cursor = LegacySlideLocation.cursor(request.cursor());
        if (cursor.overview()) {
            String full = LegacySlideFormatter.overviewText(title, slides);
            return sliceOverview(format, slides, title, full, cursor.offset(), request.maxChars());
        }
        if (cursor.slide() < 1 || cursor.slide() > slides.size() || cursor.end() > slides.size()) {
            throw new SprigException("读取游标超出演示文稿: slide:" + cursor.slide() + "（共 " + slides.size() + " 张）");
        }
        return sliceSlides(format, slides, title, cursor.slide(), cursor.end(), cursor.offset(), request.maxChars());
    }

    private static DocumentReadResult sliceSlides(DocumentFormat format, List<LegacySlideContent.Slide> slides,
                                                  String title, int start, int end, int initialOffset, int maxChars) {
        List<DocumentFragment> fragments = new ArrayList<>();
        Set<String> missingAll = new LinkedHashSet<>();
        StringBuilder returned = new StringBuilder();
        String continuation = null;
        int offset = initialOffset;
        int lastCovered = start - 1;
        for (int slideNo = start; slideNo <= end; slideNo++) {
            LegacySlideContent.Slide slide = slides.get(slideNo - 1);
            String block = LegacySlideFormatter.slideText(slide);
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
                fragments.add(new DocumentFragment("slide:" + slideNo, block, EXTRACTION, slideMissing, true));
                missingAll.addAll(slideMissing);
                returned.append(block);
                lastCovered = slideNo;
                continue;
            }
            if (offset == 0 && returned.length() > 0) {
                continuation = nextCursor(start, end, slideNo, 0);
                break;
            }
            if (remaining <= 0) {
                continuation = nextCursor(start, end, slideNo, offset);
                break;
            }
            int endIndex = TextSlicing.safeEnd(block, offset, remaining);
            if (endIndex <= offset) {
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
            String location = offset == 0 ? "slide:" + slideNo : LegacySlideLocation.slideCursor(slideNo, offset);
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
        return start == end ? LegacySlideLocation.slideCursor(slideNo, offset)
                : LegacySlideLocation.slideCursor(slideNo, offset, end);
    }

    private static String coverage(int start, int lastCovered, boolean complete, String continuation) {
        String range;
        if (lastCovered <= start) {
            range = "slide:" + start;
        } else {
            range = "slides:" + start + "-" + lastCovered;
        }
        return (complete ? "完整读取 " : "部分读取 ") + range
                + (continuation == null ? "" : "，下一段自 " + continuation + " 继续");
    }

    private static List<String> collectMissing(List<LegacySlideContent.Slide> slides) {
        Set<String> missing = new LinkedHashSet<>();
        for (LegacySlideContent.Slide slide : slides) {
            missing.addAll(slide.missing());
        }
        return List.copyOf(missing);
    }
}
