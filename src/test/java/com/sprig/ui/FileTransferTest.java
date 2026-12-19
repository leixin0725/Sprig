package com.sprig.ui;

import com.sprig.application.WorkspaceFileService;
import javafx.stage.FileChooser.ExtensionFilter;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FileTransferTest {
    private static final List<String> MACROS = List.of(
            ".docm", ".dotm", ".xlsm", ".xltm", ".xlsb", ".xlam", ".xla",
            ".pptm", ".potm", ".ppsm", ".ppam", ".ppa", ".odm");

    @Test
    void defaultFilterCoversAllManageableExtensionsAndNeverOffersMacros() {
        List<ExtensionFilter> filters = FileTransfer.extensionFilters();
        assertEquals(3, filters.size());
        ExtensionFilter all = filters.getFirst();
        assertEquals("支持的文件（文本与常用文档）", all.getDescription());
        List<String> patterns = all.getExtensions();
        for (String extension : WorkspaceFileService.MANAGEABLE_EXTENSIONS) {
            assertTrue(patterns.contains("*" + extension), "缺少可管理扩展: " + extension);
        }
        for (String extension : List.of(".txt", ".md", ".pdf", ".docx", ".doc", ".xlsx", ".xls",
                ".pptx", ".ppt", ".odt", ".ods", ".odp", ".png", ".jpg", ".jpeg", ".gif", ".bmp", ".webp")) {
            assertTrue(patterns.contains("*" + extension), "缺少常用类型: " + extension);
        }
        for (String macro : MACROS) {
            assertEquals(WorkspaceFileService.MANAGEABLE_EXTENSIONS.stream().noneMatch(macro::equalsIgnoreCase), true,
                    "MANAGEABLE_EXTENSIONS 不应包含宏扩展: " + macro);
            for (ExtensionFilter filter : filters) {
                assertFalse(filter.getExtensions().stream().anyMatch(pattern -> pattern.equalsIgnoreCase("*" + macro)),
                        filter.getDescription() + " 不得包含宏扩展 " + macro);
            }
        }
        assertTrue(patterns.containsAll(filters.get(1).getExtensions()), "全部过滤器应覆盖文本过滤器");
        assertTrue(patterns.containsAll(filters.get(2).getExtensions()), "全部过滤器应覆盖文档过滤器");
        assertTrue(filters.get(1).getExtensions().contains("*.md"));
        assertTrue(filters.get(2).getExtensions().contains("*.xlsx"));
        assertTrue(patterns.stream().noneMatch(pattern -> pattern.toLowerCase().matches(".*\\.(docm|xlsm|pptm)")));
    }
}
