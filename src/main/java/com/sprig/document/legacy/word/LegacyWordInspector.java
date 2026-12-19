package com.sprig.document.legacy.word;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentInspection;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 旧版 DOC 轻量检查：OLE/宏检测、段落文本层、概览入口与摘录。pageCount 固定 -1，不编造页码。
 * 含宏的旧版 DOC 返回 activeContent=true 但允许只读；写入由适配器一律拒绝。
 */
final class LegacyWordInspector {

    private LegacyWordInspector() {
    }

    static DocumentInspection inspect(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            throw new SprigException("文件不存在或不可访问: " + (file == null ? "" : file.getFileName()));
        }
        long sizeBytes;
        try {
            sizeBytes = Files.size(file);
        } catch (IOException ex) {
            throw new SprigException("读取 DOC 文件大小失败: " + ex.getMessage(), ex);
        }
        LegacyWordContent content = LegacyWordContentReader.read(file);
        String fileName = file.getFileName() == null ? "" : file.getFileName().toString();
        return new DocumentInspection(DocumentFormat.DOC, fileName, sizeBytes, -1, content.activeContent(),
                content.hasTextLayer(), content.defaultLocation(), content.firstText(),
                warnings(content), content.generalMissing());
    }

    private static List<String> warnings(LegacyWordContent content) {
        LinkedHashSet<String> warnings = new LinkedHashSet<>();
        if (content.activeContent()) {
            warnings.add("检测到宏或活动内容（VBA/ActiveX/嵌入对象等）：旧版 DOC 仅允许只读，写入一律拒绝；读取不执行其中任何宏或脚本");
        }
        warnings.add("旧版 DOC 首期只读，写入需后续实测；如需修改请先在 Word/WPS 中另存为 DOCX");
        for (LegacyWordContent.TableData table : content.tables()) {
            if (table.merged()) {
                warnings.add("表格 " + table.number() + " 含合并单元格：按 HWPF 物理单元格顺序尽力读取，合并区域可能为空或重复");
            }
        }
        warnings.addAll(content.extractionWarnings());
        return new ArrayList<>(warnings);
    }
}
