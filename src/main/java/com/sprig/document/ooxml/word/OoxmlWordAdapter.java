package com.sprig.document.ooxml.word;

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
import java.util.function.Supplier;

/**
 * Word（DOCX）适配器：只读概览/范围/续读/检索、新建、唯一 run 文本片段替换、简单表格单元格替换、内嵌图片视觉输入。
 *
 * <p>写入边界：拒绝加密、宏/ActiveX/嵌入对象、修订与复杂结构；只把改动的 word/document.xml 换入源 ZIP，
 * 其余条目逐字节保留，并在写入临时文件后重新用 POI 打开核对目标与不变量。DOCX 无排版引擎，不编页码、不做整页截图。</p>
 */
public final class OoxmlWordAdapter implements DocumentAdapter {

    private static final Set<DocumentFormat> FORMATS = Set.of(DocumentFormat.DOCX);

    public OoxmlWordAdapter() {
    }

    @Override
    public Set<DocumentFormat> formats() {
        return FORMATS;
    }

    @Override
    public DocumentInspection inspect(Path file, DocumentFormat format) {
        requireDocxFormat(format);
        return guard("检查", () -> WordInspector.inspect(file));
    }

    @Override
    public DocumentReadResult read(Path file, DocumentFormat format, DocumentReadRequest request) {
        requireDocxFormat(format);
        if (request == null) {
            throw new SprigException("缺少读取请求");
        }
        return guard("读取", () -> WordReader.read(file, request));
    }

    @Override
    public DocumentSearchResult search(Path file, DocumentFormat format, DocumentSearchRequest request) {
        requireDocxFormat(format);
        if (request == null) {
            throw new SprigException("缺少检索请求");
        }
        return guard("检索", () -> WordSearcher.search(file, request));
    }

    @Override
    public DocumentMutationDraft mutate(Path source, Path tempOutput, DocumentFormat format,
                                        DocumentMutationRequest request, List<Path> resolvedSources) {
        requireDocxFormat(format);
        return guard("修改", () -> WordMutator.mutate(source, tempOutput, request, resolvedSources));
    }

    @Override
    public DocumentVisualResult renderVisual(Path file, DocumentFormat format, DocumentVisualRequest request) {
        requireDocxFormat(format);
        if (request == null) {
            throw new SprigException("缺少视觉读取请求");
        }
        return guard("渲染", () -> WordImages.render(file, request));
    }

    private static void requireDocxFormat(DocumentFormat format) {
        if (format != DocumentFormat.DOCX) {
            throw new SprigException("OoxmlWordAdapter 仅处理 DOCX 格式，收到: " + format);
        }
    }

    private static <T> T guard(String action, Supplier<T> work) {
        try {
            return work.get();
        } catch (SprigException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            String detail = ex.getMessage() == null || ex.getMessage().isBlank()
                    ? ex.getClass().getSimpleName() : ex.getMessage();
            throw new SprigException(action + " DOCX 失败: " + detail, ex);
        }
    }
}
