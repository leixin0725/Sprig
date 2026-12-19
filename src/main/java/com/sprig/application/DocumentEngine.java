package com.sprig.application;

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

/**
 * 文档格式适配端口。实现只操作本地文件，不感知工作区、数据库或界面。
 * 事件、权限检查、备份、锁、版本复核与原子替换由 DocumentService 统一负责。
 */
public interface DocumentEngine {

    DocumentInspection inspect(Path file, DocumentFormat format);

    DocumentReadResult read(Path file, DocumentFormat format, DocumentReadRequest request);

    DocumentSearchResult search(Path file, DocumentFormat format, DocumentSearchRequest request);

    /**
     * 从 source（新建时可为空）生成修改后的临时文件 tempOutput；必须重新打开临时文件核对目标与关键不变量。
     *
     * @param resolvedSources 已由服务校验过的工作区源文件（PDF 合并等）
     */
    DocumentMutationDraft mutate(Path source, Path tempOutput, DocumentFormat format,
                                 DocumentMutationRequest request, List<Path> resolvedSources);

    /** 仅生成用于模型输入的图片；不得写入 UI、缓存或日志。 */
    DocumentVisualResult renderVisual(Path file, DocumentFormat format, DocumentVisualRequest request);
}
