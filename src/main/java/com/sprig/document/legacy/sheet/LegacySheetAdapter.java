package com.sprig.document.legacy.sheet;

import com.sprig.application.DocumentAdapter;
import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentInspection;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentSearchResult;
import com.sprig.domain.document.DocumentVisualRequest;
import com.sprig.domain.document.DocumentVisualResult;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * 旧版 XLS 电子表格适配器（首期只读）：OLE 魔数与宏检测后由 HSSFWorkbook 读取，
 * 支持检查/概览/范围续读/检索；任何写入请求一律以中文说明拒绝，视觉渲染不适用（DocumentFormat.XLS.visual=false）。
 */
public final class LegacySheetAdapter implements DocumentAdapter {

    private static final Set<DocumentFormat> FORMATS = Set.of(DocumentFormat.XLS);
    private static final String READ_ONLY_MESSAGE = "旧版 XLS 首期只读，写入需后续实测";

    public LegacySheetAdapter() {
    }

    @Override
    public Set<DocumentFormat> formats() {
        return FORMATS;
    }

    @Override
    public DocumentInspection inspect(Path file, DocumentFormat format) {
        requireFormat(format);
        try {
            return LegacySheetReader.inspect(file);
        } catch (SprigException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw wrap("检查", ex);
        }
    }

    @Override
    public DocumentReadResult read(Path file, DocumentFormat format, DocumentReadRequest request) {
        requireFormat(format);
        if (request == null) {
            throw new SprigException("读取请求不能为空");
        }
        try {
            return LegacySheetReader.read(file, request);
        } catch (SprigException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw wrap("读取", ex);
        }
    }

    @Override
    public DocumentSearchResult search(Path file, DocumentFormat format, DocumentSearchRequest request) {
        requireFormat(format);
        if (request == null) {
            throw new SprigException("检索请求不能为空");
        }
        try {
            return LegacySheetReader.search(file, request);
        } catch (SprigException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw wrap("检索", ex);
        }
    }

    @Override
    public DocumentMutationDraft mutate(Path source, Path tempOutput, DocumentFormat format,
                                        DocumentMutationRequest request, List<Path> resolvedSources) {
        requireFormat(format);
        throw new SprigException(READ_ONLY_MESSAGE);
    }

    @Override
    public DocumentVisualResult renderVisual(Path file, DocumentFormat format, DocumentVisualRequest request) {
        requireFormat(format);
        throw new SprigException("旧版 XLS 电子表格不支持视觉渲染（格式 visual=false）；请使用 read 或 search 读取单元格内容");
    }

    private static void requireFormat(DocumentFormat format) {
        if (format != DocumentFormat.XLS) {
            throw new SprigException("LegacySheetAdapter 仅处理 XLS，收到: " + format);
        }
    }

    private static SprigException wrap(String action, RuntimeException ex) {
        String message = ex.getMessage();
        String detail = message == null || message.isBlank() ? ex.getClass().getSimpleName() : message;
        return new SprigException(action + "旧版 XLS 失败（文件可能已损坏或已加密）: " + detail, ex);
    }
}
