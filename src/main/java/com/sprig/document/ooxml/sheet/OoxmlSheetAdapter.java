package com.sprig.document.ooxml.sheet;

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
 * XLSX 电子表格适配器：检查/概览/范围续读/检索全部走 XSSFReader 事件流，不加载整本 DOM；
 * 新建、单格改写、追加行在规模预算内加载内存工作簿，写后重开逐项核对并保留旁路资产。
 * 不执行宏、公式或外部链接；视觉渲染不适用于表格（DocumentFormat.XLSX.visual=false）。
 */
public final class OoxmlSheetAdapter implements DocumentAdapter {

    private static final Set<DocumentFormat> FORMATS = Set.of(DocumentFormat.XLSX);

    public OoxmlSheetAdapter() {
    }

    @Override
    public Set<DocumentFormat> formats() {
        return FORMATS;
    }

    @Override
    public DocumentInspection inspect(Path file, DocumentFormat format) {
        requireFormat(format);
        try {
            return XlsxSheetReader.inspect(file);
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
            return XlsxSheetReader.read(file, request);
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
            return XlsxSheetReader.search(file, request);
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
        if (request == null) {
            throw new SprigException("变更请求不能为空");
        }
        if (tempOutput == null) {
            throw new SprigException("缺少临时输出文件路径，无法写入 XLSX");
        }
        try {
            return XlsxMutator.mutate(source, tempOutput, request);
        } catch (SprigException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw wrap("修改", ex);
        }
    }

    @Override
    public DocumentVisualResult renderVisual(Path file, DocumentFormat format, DocumentVisualRequest request) {
        requireFormat(format);
        throw new SprigException("XLSX 电子表格不支持视觉渲染（格式 visual=false）；请使用 read 或 search 读取单元格内容");
    }

    private static void requireFormat(DocumentFormat format) {
        if (format != DocumentFormat.XLSX) {
            throw new SprigException("OoxmlSheetAdapter 仅处理 XLSX，收到: " + format);
        }
    }

    private static SprigException wrap(String action, RuntimeException ex) {
        String message = ex.getMessage();
        String detail = message == null || message.isBlank() ? ex.getClass().getSimpleName() : message;
        return new SprigException(action + " XLSX 失败（文件可能已损坏或不是有效 XLSX）: " + detail, ex);
    }
}
