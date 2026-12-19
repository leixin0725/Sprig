package com.sprig.document.legacy.word;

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
 * 旧版 Word（DOC，Word 97-2003 二进制）只读适配器：HWPF 读取清理后的段落、基础表格与内嵌图片。
 *
 * <p>边界：仅只读；mutate 一律抛“旧版 DOC 首期只读，写入需后续实测”。含宏的 DOC 允许只读并在 inspect 中标记 activeContent=true；
 * 加密/损坏抛出中文 SprigException；无排版引擎，不编页码、不做整页截图，嵌图仅当 HWPF 能取出数据且 ImageIO 可解码时返回。</p>
 */
public final class LegacyWordAdapter implements DocumentAdapter {

    private static final Set<DocumentFormat> FORMATS = Set.of(DocumentFormat.DOC);
    private static final String READ_ONLY_MESSAGE = "旧版 DOC 首期只读，写入需后续实测";

    public LegacyWordAdapter() {
    }

    @Override
    public Set<DocumentFormat> formats() {
        return FORMATS;
    }

    @Override
    public DocumentInspection inspect(Path file, DocumentFormat format) {
        requireDocFormat(format);
        return guard("检查", () -> LegacyWordInspector.inspect(file));
    }

    @Override
    public DocumentReadResult read(Path file, DocumentFormat format, DocumentReadRequest request) {
        requireDocFormat(format);
        if (request == null) {
            throw new SprigException("缺少读取请求");
        }
        return guard("读取", () -> LegacyWordReader.read(file, request));
    }

    @Override
    public DocumentSearchResult search(Path file, DocumentFormat format, DocumentSearchRequest request) {
        requireDocFormat(format);
        if (request == null) {
            throw new SprigException("缺少检索请求");
        }
        return guard("检索", () -> LegacyWordSearcher.search(file, request));
    }

    @Override
    public DocumentMutationDraft mutate(Path source, Path tempOutput, DocumentFormat format,
                                        DocumentMutationRequest request, List<Path> resolvedSources) {
        requireDocFormat(format);
        throw new SprigException(READ_ONLY_MESSAGE);
    }

    @Override
    public DocumentVisualResult renderVisual(Path file, DocumentFormat format, DocumentVisualRequest request) {
        requireDocFormat(format);
        if (request == null) {
            throw new SprigException("缺少视觉读取请求");
        }
        return guard("渲染", () -> LegacyWordImages.render(file, request));
    }

    private static void requireDocFormat(DocumentFormat format) {
        if (format != DocumentFormat.DOC) {
            throw new SprigException("LegacyWordAdapter 仅处理 DOC 格式，收到: " + format);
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
            throw new SprigException(action + "旧版 DOC 失败: " + detail, ex);
        }
    }
}
