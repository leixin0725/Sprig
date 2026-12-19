package com.sprig.document.ooxml.sheet;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;

/**
 * XLSX 写入调度与公共设施：create / set_cell / append_row 分派，已有文件先过活动内容与规模预算门禁，
 * 再以内存工作簿方式修改并写到临时输出；源文件始终只读。重开核对由各操作与共享的快照/压缩容器核对完成。
 */
final class XlsxMutator {

    private XlsxMutator() {
    }

    /** 已有文件的写入前置结果：容器清点、改动前压缩容器指纹与统一格式化器。 */
    record Prepared(XlsxContainer.Info container, XlsxArchiveShape.Shape archive, DataFormatter formatter) {
    }

    /** 从 InputStream 加载到内存的 XSSFWorkbook；关闭时先关工作簿再关流，避免触碰源文件。 */
    static final class Opened implements AutoCloseable {
        private final InputStream stream;
        private final XSSFWorkbook workbook;

        private Opened(InputStream stream, XSSFWorkbook workbook) {
            this.stream = stream;
            this.workbook = workbook;
        }

        XSSFWorkbook workbook() {
            return workbook;
        }

        @Override
        public void close() {
            try {
                workbook.close();
            } catch (IOException ignored) {
                // 只读输入上的关闭失败不覆盖主流程结果。
            }
            try {
                stream.close();
            } catch (IOException ignored) {
                // 同上。
            }
        }
    }

    static DocumentMutationDraft mutate(Path source, Path tempOutput, DocumentMutationRequest request) {
        String operation = request.operation() == null ? "" : request.operation().trim().toLowerCase(Locale.ROOT);
        if (source == null) {
            if (!"create".equals(operation)) {
                throw new SprigException("从空源修改仅支持 operation=create；修改已有文件必须提供 source（path）");
            }
            return XlsxWorkbookCreator.create(tempOutput, request);
        }
        if ("create".equals(operation)) {
            throw new SprigException("create 操作不应提供已有源文件（source 应为空）");
        }
        return switch (operation) {
            case "set_cell" -> XlsxCellEditor.setCell(source, tempOutput, request);
            case "append_row" -> XlsxAppendRow.appendRow(source, tempOutput, request);
            default -> throw new SprigException("XLSX 不支持该变更操作: " + request.operation()
                    + "（支持 create / set_cell / append_row）");
        };
    }

    /**
     * 已有文件写入前检查：容器安全 → 活动内容禁写 → 记录压缩容器指纹 → 流式规模统计 → 超预算拒绝。
     * 此处不打开工作簿 DOM；全部通过后才由具体操作加载小型工作簿。
     */
    static Prepared prepareExisting(Path source) {
        XlsxContainer.Info info = XlsxContainer.require(source);
        if (info.activeContent()) {
            throw new SprigException("文档包含宏、ActiveX 或嵌入活动内容（" + String.join("、", info.activityHits())
                    + "），已禁止写入: " + source.getFileName());
        }
        XlsxArchiveShape.Shape archive = XlsxArchiveShape.capture(source);
        try (XlsxReadSession session = XlsxReadSession.open(source)) {
            WorkbookScaleProbe.Scale scale = WorkbookScaleProbe.probe(session);
            if (scale.over()) {
                throw scaleExceeded(scale);
            }
        }
        return new Prepared(info, archive, new DataFormatter(Locale.ROOT));
    }

    static SprigException scaleExceeded(WorkbookScaleProbe.Scale scale) {
        return new SprigException("大表超出单次安全修改预算，请缩小目标或先拆分（工作表「" + scale.sheetName() + "」约 "
                + scale.sheetRows() + " 行、" + scale.sheetCells() + " 个单元格；单次上限 "
                + SheetXmlProbe.ROW_BUDGET + " 行、" + SheetXmlProbe.CELL_BUDGET + " 个单元格）");
    }

    static Opened openWorkbook(Path file) {
        InputStream stream = null;
        try {
            stream = Files.newInputStream(file);
            return new Opened(stream, new XSSFWorkbook(stream));
        } catch (Exception ex) {
            if (stream != null) {
                try {
                    stream.close();
                } catch (IOException ignored) {
                    // 清理失败不覆盖原始错误。
                }
            }
            throw new SprigException("无法打开 XLSX 工作簿（文件可能已损坏或不是有效 XLSX）: " + message(ex), ex);
        }
    }

    static void writeWorkbook(XSSFWorkbook workbook, Path tempOutput) {
        try (OutputStream out = Files.newOutputStream(tempOutput, StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            workbook.write(out);
        } catch (Exception ex) {
            throw new SprigException("写入临时 XLSX 失败: " + message(ex), ex);
        }
    }

    /** 重开临时输出前先做容器级校验：ZIP 结构、XML 安全与活动内容必须干净。 */
    static XlsxContainer.Info requireValidOutput(Path tempOutput) {
        XlsxContainer.Info info = XlsxContainer.require(tempOutput);
        if (info.activeContent()) {
            throw new SprigException("写入后的 XLSX 检测到活动内容（" + String.join("、", info.activityHits())
                    + "），已中止：原文件未改动");
        }
        return info;
    }

    static String message(Throwable ex) {
        String message = ex.getMessage();
        return message == null || message.isBlank() ? ex.getClass().getSimpleName() : message;
    }
}
