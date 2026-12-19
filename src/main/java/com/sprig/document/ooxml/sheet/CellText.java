package com.sprig.document.ooxml.sheet;

import com.sprig.document.support.TextSlicing;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;

import java.util.Locale;

/**
 * 单元格文本协议：全部行内文本按单行转义，公式单元格固定写作
 * {@code C2: 60 [公式 =SUM(B2:B5)，缓存结果来自上次保存，可能失效]}，非公式单元格追加类型标记以便区分文本与数字。
 */
public final class CellText {

    /** 提取方式标记：单元格显示值 + 公式原文 + 缓存值，全部来自文件本体，不执行公式。 */
    public static final String EXTRACTION = "SHEET_CELL_VALUES";

    private CellText() {
    }

    /** 数字/日期格式化结果；日期由单元格数字格式判定，不依赖 1904 日期系统以外的启发式。 */
    public record NumberDisplay(String display, CellView.Kind kind) {
    }

    public static NumberDisplay numberDisplay(DataFormatter formatter, double value, int formatIndex,
                                              String formatString, boolean date1904) {
        String fmt = formatString == null || formatString.isEmpty() ? "General" : formatString;
        boolean date = DateUtil.isADateFormat(formatIndex, fmt);
        String display;
        try {
            display = date1904
                    ? formatter.formatRawCellContents(value, formatIndex, fmt, true)
                    : formatter.formatRawCellContents(value, formatIndex, fmt);
        } catch (RuntimeException ex) {
            display = Double.toString(value);
        }
        return new NumberDisplay(display, date ? CellView.Kind.DATE : CellView.Kind.NUMBER);
    }

    public static String render(CellView cell) {
        return render(cell, null, false);
    }

    /**
     * @param mergedRange 该单元格所在合并区（A1:B2）或 null
     * @param mergeMaster 是否为合并区左上角主单元格
     */
    public static String render(CellView cell, String mergedRange, boolean mergeMaster) {
        StringBuilder sb = new StringBuilder();
        sb.append(cell.ref()).append(": ").append(escape(cell.display()));
        if (cell.kind() == CellView.Kind.FORMULA) {
            sb.append(" [公式 ").append(formulaDisplay(cell.formula())).append("，");
            if (cell.hasCached()) {
                sb.append("缓存结果来自上次保存，可能失效");
                String suffix = switch (cell.cachedKind() == null ? CellView.Kind.TEXT : cell.cachedKind()) {
                    case TEXT -> "；缓存结果类型：文本";
                    case DATE -> "；缓存结果类型：日期";
                    case BOOLEAN -> "；缓存结果类型：布尔";
                    case ERROR -> "；缓存结果类型：错误值";
                    default -> "";
                };
                sb.append(suffix);
            } else {
                sb.append("无缓存结果，可能失效");
            }
            sb.append("]");
        } else {
            sb.append(" [").append(kindLabel(cell.kind())).append("]");
        }
        if (mergedRange != null && !mergedRange.isBlank()) {
            if (mergeMaster) {
                sb.append(" [合并 ").append(mergedRange).append("]");
            } else {
                sb.append(" [属于合并区 ").append(mergedRange).append("]");
            }
        }
        return sb.toString();
    }

    public static String formulaDisplay(String rawFormula) {
        String raw = rawFormula == null ? "" : rawFormula.trim();
        if (raw.startsWith("=")) {
            return raw;
        }
        return "=" + raw;
    }

    public static String kindLabel(CellView.Kind kind) {
        return switch (kind) {
            case TEXT -> "文本";
            case NUMBER -> "数字";
            case DATE -> "日期";
            case BOOLEAN -> "布尔";
            case ERROR -> "错误值";
            case FORMULA -> "公式";
        };
    }

    /** 转义换行、制表符与控制字符，保证一行正文对应工作表中的一行。 */
    public static String escape(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length() + 8);
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            switch (ch) {
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (ch < 0x20) {
                        sb.append(' ');
                    } else {
                        sb.append(ch);
                    }
                }
            }
        }
        return sb.toString();
    }

    /**
     * 检索摘录：包含显示值与公式标注；超长时围绕首个匹配位置截取，尽量让关键词保留在摘录内。
     */
    public static String excerpt(CellView cell, String keyword, int maxLength) {
        String rendered = render(cell);
        return excerpt(rendered, keyword, maxLength);
    }

    public static String excerpt(String rendered, String keyword, int maxLength) {
        int limit = Math.max(8, maxLength);
        if (rendered.length() <= limit) {
            return rendered;
        }
        String needle = keyword == null ? "" : keyword.toLowerCase(Locale.ROOT);
        int match = needle.isEmpty() ? -1 : rendered.toLowerCase(Locale.ROOT).indexOf(needle);
        if (match < 0 || needle.length() > limit - 2) {
            return TextSlicing.clip(rendered, limit);
        }
        int room = limit - 2; // 两侧省略号
        int context = room - needle.length();
        int start = Math.max(0, match - context / 3);
        int end = Math.min(rendered.length(), start + room);
        start = Math.max(0, end - room);
        if (start > 0 && Character.isLowSurrogate(rendered.charAt(start))) {
            start--;
        }
        if (end < rendered.length() && Character.isHighSurrogate(rendered.charAt(end - 1))) {
            end--;
        }
        String piece = rendered.substring(start, end);
        return (start > 0 ? "…" : "") + piece + (end < rendered.length() ? "…" : "");
    }
}
