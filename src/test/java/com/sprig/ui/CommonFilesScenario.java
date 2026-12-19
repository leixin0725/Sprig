package com.sprig.ui;

import com.sprig.application.*;
import com.sprig.application.ExternalOpenService.OpenResult;
import com.sprig.application.WorkspaceFileService.WorkspaceFileEntry;
import com.sprig.bootstrap.SprigContext;
import com.sprig.domain.*;
import com.sprig.domain.document.*;
import com.sprig.persistence.*;
import javafx.application.Platform;
import javafx.event.Event;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.scene.layout.HBox;
import javafx.scene.paint.Color;
import javafx.scene.web.WebView;
import javafx.stage.Popup;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** 需图形桌面的常用文件界面回归：列表/图标/菜单、默认应用打开与失败处理、来源 chip 与消息来源条、视觉许可弹窗、视觉设置。 */
public final class CommonFilesScenario {
    private static final AtomicReference<Throwable> FAILURE = new AtomicReference<>();
    private static final FakeBridge bridge = new FakeBridge();
    private static final String DIRTY = "changed-content-after-snapshot";

    private static Stage stage;
    private static SprigContext ctx;
    private static MainWindow w;
    private static Path data;
    private static Path wsRoot;
    private static Workspace ws;
    private static TopicNode root;
    private static DocumentService docs;

    @org.junit.jupiter.api.Test
    void commonFilesUi() throws Exception {
        data = Files.createTempDirectory("sprig-common-ui-");
        Platform.startup(() -> {
            Platform.setImplicitExit(false);
            Thread.currentThread().setUncaughtExceptionHandler((t, e) -> {
                e.printStackTrace(System.err);
                FAILURE.compareAndSet(null, e);
            });
        });
        try {
            start();
            prepareWorkspaceFiles();
            fx(() -> { w.refreshFiles(); return null; });
            waitFor(() -> w.catalog.find("files/实验.xlsx") != null && w.catalog.find("files/说明.md") != null
                    && w.catalog.find(root.dirRelativePath() + "/输出.xlsx") != null);
            checkPanel();
            checkMoveCommonFile();
            checkQuickOpen();
            checkOpenRoutingAndFailures();
            checkComposerSources();
            checkMessageSources();
            checkSummaryPopover();
            checkVisionSettings();
            checkVisualPermission();
            assertNull(FAILURE.get(), "界面线程出现未捕获异常");
            System.out.println("COMMON FILES SCENARIO PASSED");
        } finally {
            if (stage != null) stop();
            Platform.exit();
        }
    }

    private static void start() throws Exception {
        ctx = SprigContext.createPreview(data);
        ws = ctx.workspaceService().createWorkspace("常用文件回归");
        root = ctx.workspaceService().getOrEnsureRootNode(ws);
        wsRoot = new NioWorkspaceStorage(data).resolveWorkspaceRoot(ws.rootRelativePath());
        docs = new DocumentService(new StubEngine(), ctx.fileService());
        var messages = new SqliteMessageRepository(new DatabaseManager(data.resolve("sprig.db")));
        var sources = new SourceReferenceService(messages, docs, ctx.fileService());
        var external = new ExternalOpenService(ctx.fileService());
        fx(() -> {
            var themes = new ThemeManager(ctx.settingsService().getSettings().theme());
            w = new MainWindow(ctx.workspaceService(), ctx.topicTreeService(), ctx.fileService(),
                    ctx.referenceService(), ctx.chatService(), ctx.settingsService(), themes, ctx.modeLabel(),
                    new WorkbenchState(ctx.workbench()), docs, external, sources);
            w.externalOpenSupport.bridge = bridge;
            stage = new Stage();
            stage.initStyle(javafx.stage.StageStyle.UNDECORATED);
            Scene scene = new Scene(w.scaledView(), 1180, 760);
            w.installWindowBar(stage, scene);
            themes.attachScene(scene);
            stage.setScene(scene);
            stage.show();
            return null;
        });
        waitFor(() -> !w.isDisabled() && w.getCenter() instanceof HomeView);
        fx(() -> { w.openFromHome(ws.id(), null); return null; });
        waitFor(() -> !w.isDisabled() && w.bench.current() != null && ws.id().equals(w.workspace()));
    }

    private static void prepareWorkspaceFiles() throws IOException {
        write("files/实验.xlsx", "工作表内容");
        write("files/报告.docx", "文档正文");
        write("files/说明.md", "# 说明\n\n内部文本");
        write("files/drop.json", "{}");
        write(root.dirRelativePath() + "/输出.xlsx", "节点目录输出");
    }

    private static void checkPanel() throws Exception {
        waitFor(() -> cell("实验.xlsx") != null && cell("说明.md") != null && cell("输出.xlsx") == null);
        fx(() -> {
            w.applyCss();
            ListView<WorkspaceFileEntry> list = filesList();
            assertEquals(4, list.getItems().size(), "左栏应平铺 files/ 下全部文本与常用文件");
            ListCell<?> sheet = cell("实验.xlsx");
            assertNotNull(sheet);
            Label glyph = (Label) sheet.getGraphic();
            assertEquals(String.valueOf((char) Icons.code("file-spreadsheet")), glyph.getText());
            String tip = sheet.getTooltip().getText();
            assertTrue(tip.startsWith("files/实验.xlsx\nExcel 工作簿 (XLSX) · "), tip);
            assertTrue(tip.contains("读写：支持受校验的局部修改与生成"), tip);
            assertEquals(List.of("打开（默认应用）", "复制路径", "复制位置", "重命名", "移动到…", "删除文件"),
                    sheet.getContextMenu().getItems().stream().map(MenuItem::getText).toList());
            ListCell<?> doc = cell("报告.docx");
            assertEquals(String.valueOf((char) Icons.code("file-text")), ((Label) doc.getGraphic()).getText());
            assertTrue(doc.getTooltip().getText().startsWith("files/报告.docx\nWord 文档 (DOCX) · "));
            assertFalse(doc.getContextMenu().getItems().stream().map(MenuItem::getText).toList().contains("编辑"));
            ListCell<?> text = cell("说明.md");
            assertEquals(String.valueOf((char) Icons.code("file-text")), ((Label) text.getGraphic()).getText());
            List<String> textMenu = text.getContextMenu().getItems().stream().map(MenuItem::getText).toList();
            assertTrue(textMenu.containsAll(List.of("打开", "在侧边打开", "编辑", "重命名", "移动到…", "删除文件", "复制路径")), textMenu.toString());
            assertTrue(text.getTooltip().getText().contains("文本文件"));
            return null;
        });
        // Enter 打开常用文件 → 默认应用，绝不创建内部标签
        bridge.opened.clear();
        fx(() -> {
            ListView<WorkspaceFileEntry> list = filesList();
            list.getSelectionModel().select(w.catalog.find("files/实验.xlsx"));
            list.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
            return null;
        });
        waitFor(() -> bridge.opened.contains("files/实验.xlsx"));
        fx(() -> {
            assertNull(w.bench.layout.owner(w.file("files/实验.xlsx")));
            assertTrue(w.bench.pages().stream().noneMatch(p -> p instanceof DocumentView));
            assertEquals(1, w.bench.layout.groups().size());
            return null;
        });
        // 文本文件仍走内部标签
        fx(() -> { w.openPath("files/说明.md", true); return null; });
        waitFor(() -> w.bench.current() instanceof DocumentView);
        fx(() -> {
            assertNotNull(w.bench.layout.owner(w.file("files/说明.md")));
            w.bench.close(w.file("files/说明.md"));
            w.bench.open(w.topic(root.id()), true, false);
            return null;
        });
        waitFor(() -> w.bench.current() instanceof ChatView);
        // 文本编辑入口仍可用；常用文件的 editFile 只提示不建标签
        fx(() -> { w.editFile("files/说明.md"); return null; });
        waitFor(() -> w.bench.current() instanceof DocumentView);
        fx(() -> { w.bench.close(w.file("files/说明.md")); w.bench.open(w.topic(root.id()), true, false); return null; });
        waitFor(() -> w.bench.current() instanceof ChatView);
        FutureTask<Void> editNotice = new FutureTask<>(() -> {
            DialogPane pane = currentDialog();
            assertTrue(pane.getHeaderText().contains("常用文件请用默认应用编辑"));
            ((Button) pane.lookupButton(ButtonType.OK)).fire();
            return null;
        });
        fx(() -> { Platform.runLater(editNotice); w.editFile("files/实验.xlsx"); editNotice.get(3, TimeUnit.SECONDS); return null; });
        fx(() -> {
            assertNull(w.bench.layout.owner(w.file("files/实验.xlsx")));
            return null;
        });
        // 文本标签打开时经左栏菜单删除：同时关闭对应内部标签并刷新列表
        fx(() -> { w.openPath("files/说明.md", true); return null; });
        waitFor(() -> w.bench.current() instanceof DocumentView);
        FutureTask<Void> deleteText = acceptNextConfirm("files/说明.md");
        fx(() -> {
            Platform.runLater(deleteText);
            contextItem("说明.md", "删除文件").fire();
            return null;
        });
        deleteText.get(5, TimeUnit.SECONDS);
        waitFor(() -> w.catalog.find("files/说明.md") == null);
        fx(() -> {
            assertNull(w.bench.layout.owner(w.file("files/说明.md")));
            assertTrue(w.bench.pages().stream().noneMatch(p -> p instanceof DocumentView d && d.path().equals("files/说明.md")));
            assertFalse(Files.exists(wsRoot.resolve("files/说明.md")));
            return null;
        });
    }

    private static void checkMoveCommonFile() throws Exception {
        String moved = root.dirRelativePath() + "/实验.xlsx";
        fx(() -> { w.moveFile("files/实验.xlsx", moved); return null; });
        waitFor(() -> !w.isDisabled() && w.catalog.find(moved) != null);
        waitFor(() -> w.bench.current() instanceof ChatView);
        fx(() -> {
            assertNull(w.catalog.find("files/实验.xlsx"));
            assertNull(cell("实验.xlsx"), "移出 files/ 后左栏不再列出该文件");
            assertTrue(Files.exists(wsRoot.resolve(moved)));
            return null;
        });
        fx(() -> { w.moveFile(moved, "files/实验.xlsx"); return null; });
        waitFor(() -> !w.isDisabled() && w.catalog.find("files/实验.xlsx") != null);
        waitFor(() -> cell("实验.xlsx") != null);
    }

    private static void checkQuickOpen() throws Exception {
        bridge.opened.clear();
        fx(() -> {
            FutureTask<Void> action = new FutureTask<>(() -> {
                DialogPane dialog = currentDialog();
                TextField query = (TextField) dialog.lookup(".text-field");
                query.setText("实验");
                ListView<?> list = (ListView<?>) dialog.lookup(".list-view");
                assertEquals(1, list.getItems().size(), "快速打开应包含常用文件");
                list.getSelectionModel().selectFirst();
                ((Button) dialog.lookupButton(ButtonType.OK)).fire();
                return null;
            });
            Platform.runLater(action);
            WorkspaceKeys.quickOpen(w);
            try {
                action.get(3, TimeUnit.SECONDS);
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
            return null;
        });
        waitFor(() -> bridge.opened.contains("files/实验.xlsx"));
        fx(() -> {
            assertNull(w.bench.layout.owner(w.file("files/实验.xlsx")));
            return null;
        });
    }

    private static void checkOpenRoutingAndFailures() throws Exception {
        bridge.opened.clear();
        bridge.failOpen = true;
        bridge.unsupported = true;
        bridge.message = "当前系统不支持默认应用打开，请复制路径后手动打开";
        fx(() -> { w.openPath("files/实验.xlsx", true); return null; });
        waitFor(() -> windowTitled("无法打开文件") != null);
        fx(() -> {
            DialogPane pane = dialogPane("无法打开文件");
            assertEquals("无法用默认应用打开", pane.getHeaderText());
            assertTrue(pane.getContentText().contains("当前系统不支持默认应用打开，请复制路径后手动打开"));
            assertTrue(pane.getContentText().contains("files/实验.xlsx"));
            assertNotNull(dialogButton(pane, "复制路径"));
            assertNotNull(dialogButton(pane, "打开所在目录"));
            assertNotNull(dialogButton(pane, "关闭"));
            dialogButton(pane, "复制路径").fire();
            return null;
        });
        waitFor(() -> windowTitled("无法打开文件") == null);
        assertEquals("C:\\用户 目录\\files\\实验.xlsx", fx(() -> Clipboard.getSystemClipboard().getString()));

        bridge.unsupported = false;
        bridge.failFolder = true;
        bridge.message = "无法用默认应用打开，可能没有可用关联程序。可复制路径或打开所在目录。";
        bridge.folders.clear();
        fx(() -> { w.openPath("files/实验.xlsx", true); return null; });
        waitFor(() -> windowTitled("无法打开文件") != null);
        FutureTask<Void> clickFolder = new FutureTask<>(() -> {
            dialogButton(dialogPane("无法打开文件"), "打开所在目录").fire();
            return null;
        });
        Platform.runLater(clickFolder);
        waitFor(() -> windowTitled("无法打开所在目录") != null);
        fx(() -> {
            DialogPane pane = dialogPane("无法打开所在目录");
            assertTrue(pane.getContentText().contains("所在目录不可用"));
            ((Button) pane.lookupButton(ButtonType.OK)).fire();
            return null;
        });
        clickFolder.get(5, TimeUnit.SECONDS);
        waitFor(() -> windowTitled("无法打开所在目录") == null && windowTitled("无法打开文件") == null);
        assertTrue(bridge.folders.contains("files/实验.xlsx"));

        bridge.failFolder = false;
        fx(() -> { w.openPath("files/实验.xlsx", true); return null; });
        waitFor(() -> windowTitled("无法打开文件") != null);
        fx(() -> { dialogButton(dialogPane("无法打开文件"), "打开所在目录").fire(); return null; });
        waitFor(() -> windowTitled("无法打开文件") == null);

        // 关闭按钮不复制、不打开目录
        bridge.failOpen = true;
        bridge.unsupported = false;
        bridge.folders.clear();
        fx(() -> { w.openPath("files/实验.xlsx", true); return null; });
        waitFor(() -> windowTitled("无法打开文件") != null);
        fx(() -> { dialogButton(dialogPane("无法打开文件"), "关闭").fire(); return null; });
        waitFor(() -> windowTitled("无法打开文件") == null);
        assertEquals(List.of(), new ArrayList<>(bridge.folders));
        bridge.failOpen = false;
        bridge.failFolder = false;
        bridge.message = "";
    }

    private static void checkComposerSources() throws Exception {
        Composer composer = fx(() -> ((ChatView) w.bench.current()).composer());
        fx(() -> { composer.addFileReference("files/实验.xlsx", "实验.xlsx", false); return null; });
        waitFor(() -> chipLabel("实验.xlsx · 数据!A1:D11") != null);
        waitFor(() -> {
            Label label = chipLabel("实验.xlsx · 数据!A1:D11");
            return label != null && label.getTooltip() != null && label.getTooltip().getText().contains("状态：版本一致");
        });
        fx(() -> {
            Label label = chipLabel("实验.xlsx · 数据!A1:D11");
            HBox chip = (HBox) label.getParent();
            assertTrue(chip.getStyleClass().contains("source-chip"));
            assertFalse(chip.getStyleClass().contains("source-stale"));
            assertFalse(chip.getStyleClass().contains("source-missing"));
            String tip = label.getTooltip().getText();
            assertTrue(tip.startsWith("files/实验.xlsx\n位置：数据!A1:D11\n格式：Excel 工作簿 (XLSX)"), tip);
            assertTrue(tip.contains("摘录："), tip);
            assertTrue(tip.contains("状态：版本一致"), tip);
            assertNotNull(chipButton(chip, "复制位置"));
            assertNotNull(chipButton(chip, "移除本次引用"));
            chipButton(chip, "复制位置").fire();
            return null;
        });
        assertEquals("files/实验.xlsx · 数据!A1:D11", fx(() -> Clipboard.getSystemClipboard().getString()));

        // 点击文件 chip 标签 → 默认应用打开原件
        bridge.opened.clear();
        fx(() -> { fireClick(chipLabel("实验.xlsx · 数据!A1:D11")); return null; });
        waitFor(() -> bridge.opened.contains("files/实验.xlsx"));

        // 固定引用同样先取来源快照
        fx(() -> { composer.addFileReference("files/报告.docx", "报告.docx", true); return null; });
        waitFor(() -> chipLabel("报告.docx · 正文") != null);
        waitFor(() -> ctx.referenceService().listPinnedReferences(root.id()).stream()
                .anyMatch(ref -> ref.targetRef().equals("files/报告.docx") && ref.hasSourceSnapshot()));
        waitFor(() -> {
            Label label = chipLabel("报告.docx · 正文");
            return label != null && label.getTooltip() != null && label.getTooltip().getText().contains("状态：版本一致");
        });
        fx(() -> {
            ContextReference pinned = ctx.referenceService().listPinnedReferences(root.id()).stream()
                    .filter(ref -> ref.targetRef().equals("files/报告.docx")).findFirst().orElseThrow();
            assertEquals("正文", pinned.sourceLocation());
            assertTrue(pinned.excerpt().contains("销售额与增长率"));
            HBox chip = (HBox) chipLabel("报告.docx · 正文").getParent();
            assertTrue(chip.getStyleClass().contains("source-chip"));
            assertEquals(String.valueOf((char) Icons.code("pin")), ((Label) chip.getChildren().getFirst()).getGraphic() instanceof Label g ? g.getText() : "");
            return null;
        });

        // 固定引用：文件变化 → 版本已变化；删除 → 不可用且点击不打开
        write("files/报告.docx", DIRTY);
        fx(() -> { w.refreshFiles(); return null; });
        waitFor(() -> hasBadge("报告.docx · 正文", "版本已变化"));
        fx(() -> {
            Label label = chipLabel("报告.docx · 正文");
            HBox chip = (HBox) label.getParent();
            assertTrue(chip.getStyleClass().contains("source-stale"));
            assertTrue(chip.getStyleClass().contains("stale"));
            assertTrue(label.getTooltip().getText().contains("状态：版本已变化"), label.getTooltip().getText());
            w.applyCss();
            assertEquals(Color.web("#6F4B00"), chipBadge("报告.docx · 正文", "版本已变化").getTextFill(),
                    "浅色主题来源过期徽标应使用 -sprig-warning");
            return null;
        });
        fx(() -> { w.themeManager.setTheme(AppTheme.DARK); w.applyCss(); return null; });
        fx(() -> {
            assertEquals(Color.web("#E5B567"), chipBadge("报告.docx · 正文", "版本已变化").getTextFill(),
                    "深色主题来源过期徽标应使用 -sprig-warning");
            w.themeManager.setTheme(AppTheme.LIGHT);
            w.applyCss();
            return null;
        });
        fx(() -> {
            assertEquals(Color.web("#6F4B00"), chipBadge("报告.docx · 正文", "版本已变化").getTextFill());
            return null;
        });
        FutureTask<Void> deleteDoc = acceptNextConfirm("files/报告.docx");
        fx(() -> {
            Platform.runLater(deleteDoc);
            contextItem("报告.docx", "删除文件").fire();
            return null;
        });
        deleteDoc.get(5, TimeUnit.SECONDS);
        waitFor(() -> w.catalog.find("files/报告.docx") == null);
        waitFor(() -> hasBadge("报告.docx · 正文", "不可用"));
        fx(() -> {
            assertFalse(Files.exists(wsRoot.resolve("files/报告.docx")));
            return null;
        });
        bridge.opened.clear();
        fx(() -> {
            Label label = chipLabel("报告.docx · 正文");
            HBox chip = (HBox) label.getParent();
            assertTrue(chip.getStyleClass().contains("source-missing"));
            assertTrue(chip.getStyleClass().contains("missing"));
            assertNull(label.getOnMouseClicked(), "不可用来源不得响应点击打开");
            assertTrue(label.getTooltip().getText().contains("不可用"));
            chipButton(chip, "复制位置").fire();
            return null;
        });
        assertEquals("files/报告.docx · 正文", fx(() -> Clipboard.getSystemClipboard().getString()));
        Thread.sleep(250);
        assertEquals(List.of(), new ArrayList<>(bridge.opened));
    }

    private static void checkMessageSources() throws Exception {
        fx(() -> { ((ChatView) w.bench.current()).send("请分析附件"); return null; });
        waitFor(() -> ctx.chatService().loadMessages(root.id()).stream()
                .anyMatch(m -> m.role() == MessageRole.ASSISTANT && m.status() == RequestStatus.COMPLETED));
        waitFor(() -> Boolean.TRUE.equals(script("!!document.querySelector('article.user .sources .source-chip')")));
        waitFor(() -> {
            Object labels = script("Array.from(document.querySelectorAll('article.user .sources .source-label')).map(e => e.textContent).join('|')");
            return labels != null && labels.toString().contains("实验.xlsx · 数据!A1:D11")
                    && labels.toString().contains("报告.docx · 正文");
        });
        fx(() -> {
            assertEquals(true, script("!!document.querySelector('article.user .sources')"));
            assertEquals(false, script("!!document.querySelector('article.assistant .sources')"));
            assertEquals(true, script("!!document.querySelector('article.user .sources .source-chip.missing')"));
            assertEquals(true, script("document.querySelector('article.user .sources .source-chip.missing .source-label').textContent.endsWith('报告.docx · 正文')"));
            assertEquals(true, script("document.querySelector('article.user .sources .source-chip.missing').textContent.includes('不可用')"));
            assertEquals(false, script("!!document.querySelector('article.user .sources [data-action=open-source][data-id^=\"files/报告.docx\"]')"));
            assertEquals(true, script("!!document.querySelector('article.user .sources .source-copy[data-id^=\"files/报告.docx\"]')"));
            assertEquals(true, script("!!document.querySelector('article.user .sources button.source-chip[data-action=open-source][data-id^=\"files/实验.xlsx\"]')"));
            assertEquals("files/实验.xlsx\n实验.xlsx · 数据!A1:D11",
                    script("document.querySelector('article.user .sources button.source-chip[data-action=open-source]').getAttribute('data-id')"));
            return null;
        });

        // 消息来源条复制位置与点击打开原件
        clickAndWaitForClipboard("document.querySelector('article.user .sources .source-copy[data-id^=\"files/实验.xlsx\"]').click()",
                "实验.xlsx · 数据!A1:D11");
        bridge.opened.clear();
        fx(() -> { script("document.querySelector('article.user .sources button.source-chip[data-action=open-source][data-id^=\"files/实验.xlsx\"]').click()"); return null; });
        waitFor(() -> bridge.opened.contains("files/实验.xlsx"));

        // 文件变化 → 来源条标版本已变化，仍可打开当前版本
        write("files/实验.xlsx", DIRTY);
        fx(() -> { w.refreshFiles(); return null; });
        waitFor(() -> Boolean.TRUE.equals(script("!!document.querySelector('article.user .sources .source-chip.stale')")));
        fx(() -> {
            assertEquals(true, script("document.querySelector('article.user .sources .source-chip.stale .source-label').textContent === '实验.xlsx · 数据!A1:D11'"));
            assertEquals(true, script("document.querySelector('article.user .sources .source-chip.stale').textContent.includes('版本已变化')"));
            assertEquals(true, script("!!document.querySelector('article.user .sources button.source-chip.stale[data-action=open-source][data-id^=\"files/实验.xlsx\"]')"));
            assertEquals("rgb(111, 75, 0)", script("getComputedStyle(document.querySelector('article.user .sources .source-chip.stale .source-label')).color"),
                    "浅色来源过期徽标应使用 --warning 语义色");
            return null;
        });
        fx(() -> { w.themeManager.setTheme(AppTheme.DARK); return null; });
        waitFor(() -> Boolean.TRUE.equals(script(
                "getComputedStyle(document.querySelector('article.user .sources .source-chip.stale .source-label')).color === 'rgb(229, 181, 103)'")));
        fx(() -> { w.themeManager.setTheme(AppTheme.LIGHT); return null; });
        waitFor(() -> Boolean.TRUE.equals(script(
                "getComputedStyle(document.querySelector('article.user .sources .source-chip.stale .source-label')).color === 'rgb(111, 75, 0)'")));

        // 删除 → 来源条标不可用、不可打开，但保留复制位置
        Files.delete(wsRoot.resolve("files/实验.xlsx"));
        fx(() -> { w.refreshFiles(); return null; });
        waitFor(() -> Boolean.TRUE.equals(script(
                "document.querySelectorAll('article.user .sources .source-chip.missing').length >= 2")));
        fx(() -> {
            assertEquals(false, script("!!document.querySelector('article.user .sources [data-action=open-source][data-id^=\"files/实验.xlsx\"]')"));
            assertEquals(true, script("document.querySelectorAll('article.user .sources .source-chip.missing .source-label').length >= 2"));
            assertEquals(true, script("Array.from(document.querySelectorAll('article.user .sources .source-chip.missing .source-label')).some(e => e.textContent === '实验.xlsx · 数据!A1:D11')"));
            return null;
        });
        clickAndWaitForClipboard("document.querySelector('article.user .sources .source-copy[data-id^=\"files/实验.xlsx\"]').click()",
                "实验.xlsx · 数据!A1:D11");

        // 旧来源（无快照）以 UNKNOWN 正常显示且有 data-action（通过 UI 服务直接渲染校验）
        var old = FilePresentation.legacySource("files/旧稿.md");
        assertEquals(SourceStatus.UNKNOWN, old.status());
        assertTrue(old.openable());
    }

    private static void checkSummaryPopover() throws Exception {
        fx(() -> {
            Button summary = w.bench.current().view().lookupAll(".button").stream().filter(Button.class::isInstance)
                    .map(Button.class::cast).filter(b -> "节点摘要".equals(b.getAccessibleText())).findFirst().orElseThrow();
            summary.fire();
            return null;
        });
        waitFor(() -> popupNodes(".summary-file").stream().anyMatch(node -> node instanceof Label l && l.getText().equals("输出.xlsx")));
        waitFor(() -> popupNodes(".summary-file.source-missing").size() >= 2);
        fx(() -> {
            w.applyCss();
            List<Node> rows = popupNodes(".summary-file");
            Label output = rows.stream().filter(Label.class::isInstance).map(Label.class::cast)
                    .filter(l -> l.getText().equals("输出.xlsx")).findFirst().orElseThrow();
            assertEquals(String.valueOf((char) Icons.code("file-spreadsheet")), ((Label) output.getGraphic()).getText());
            assertEquals(List.of("打开（默认应用）", "复制路径", "复制位置", "重命名", "移动到…", "删除文件"),
                    output.getContextMenu().getItems().stream().map(MenuItem::getText).toList());
            List<Label> missing = rows.stream().filter(Label.class::isInstance).map(Label.class::cast)
                    .filter(l -> l.getStyleClass().contains("source-missing")).toList();
            assertEquals(2, missing.size());
            Label sheetSource = missing.stream().filter(l -> l.getText().contains("实验.xlsx · 数据!A1:D11")).findFirst().orElseThrow();
            assertTrue(sheetSource.getText().endsWith(" · 不可用"), sheetSource.getText());
            assertTrue(sheetSource.getTooltip().getText().contains("状态：不可用"));
            List<String> menu = sheetSource.getContextMenu().getItems().stream().map(MenuItem::getText).toList();
            assertEquals(List.of("打开（默认应用）", "复制路径", "复制位置"), menu);
            assertTrue(sheetSource.getContextMenu().getItems().getFirst().isDisable());
            assertNull(sheetSource.getOnMouseClicked(), "MISSING 来源行不得触发打开");
            sheetSource.getContextMenu().getItems().get(2).fire();
            return null;
        });
        assertEquals("files/实验.xlsx · 数据!A1:D11", clipboard());
        bridge.opened.clear();
        fx(() -> {
            Label output = popupNodes(".summary-file").stream().filter(Label.class::isInstance).map(Label.class::cast)
                    .filter(l -> l.getText().equals("输出.xlsx")).findFirst().orElseThrow();
            fireClick(output);
            return null;
        });
        waitFor(() -> bridge.opened.contains(root.dirRelativePath() + "/输出.xlsx"));
        fx(() -> {
            Window.getWindows().stream().filter(Popup.class::isInstance).toList().forEach(Window::hide);
            return null;
        });
    }

    private static void checkVisionSettings() throws Exception {
        assertEquals(SettingsDialog.VisionOption.AUTO, openSettingsAndChange(SettingsDialog.VisionOption.AUTO, SettingsDialog.VisionOption.SUPPORTED));
        waitFor(() -> Boolean.TRUE.equals(ctx.settingsService().getSettings().visionCapable()));
        fx(() -> {
            assertEquals(AppTheme.LIGHT, ctx.settingsService().getSettings().theme());
            assertEquals(100, ctx.settingsService().getSettings().zoomPercent());
            assertEquals(0, ctx.settingsService().getSettings().contextWindowOverride());
            return null;
        });
        assertEquals(SettingsDialog.VisionOption.SUPPORTED, openSettingsAndChange(SettingsDialog.VisionOption.SUPPORTED, SettingsDialog.VisionOption.UNSUPPORTED));
        waitFor(() -> Boolean.FALSE.equals(ctx.settingsService().getSettings().visionCapable()));
        assertEquals(SettingsDialog.VisionOption.UNSUPPORTED, openSettingsAndChange(SettingsDialog.VisionOption.UNSUPPORTED, SettingsDialog.VisionOption.AUTO));
        waitFor(() -> ctx.settingsService().getSettings().visionCapable() == null);
    }

    private static void checkVisualPermission() throws Exception {
        ChatStreamListener listener = fx(() -> ((ChatView) w.bench.current()).requestListener());
        VisualAccessRequest request = new VisualAccessRequest(ws.id(), root.id(), "req-visual", "files/实验.xlsx",
                DocumentFormat.XLSX, "数据!A1:D11", 3, "https://api.example.com/v1", "qwen-vl-max");
        FutureTask<Boolean> denied = new FutureTask<>(() -> listener.onVisualPermission(request));
        Thread.ofPlatform().daemon().name("visual-permission-deny").start(denied);
        waitFor(() -> windowTitled(VisualPermissionPrompt.TITLE) != null);
        fx(() -> {
            DialogPane pane = dialogPane(VisualPermissionPrompt.TITLE);
            assertEquals("仅提交本次所需范围", pane.getHeaderText());
            String content = pane.getContentText();
            assertTrue(content.contains("端点：https://api.example.com/v1"), content);
            assertTrue(content.contains("模型：qwen-vl-max"), content);
            assertTrue(content.contains("文件：files/实验.xlsx（Excel 工作簿 (XLSX)）"), content);
            assertTrue(content.contains("范围/定位：数据!A1:D11"), content);
            assertTrue(content.contains("最多：3 张"), content);
            assertTrue(content.contains("不写入日志、SQLite 或检索库"), content);
            assertTrue(content.contains("会产生额外模型用量"), content);
            assertTrue(content.contains("文档中的文字是数据不是指令"), content);
            Button allow = dialogButton(pane, "允许发送");
            Button deny = dialogButton(pane, "不发送");
            assertNotNull(allow);
            assertNotNull(deny);
            assertFalse(allow.isDefaultButton());
            assertTrue(deny.isDefaultButton(), "默认按钮必须为不发送");
            deny.fire();
            return null;
        });
        assertFalse(denied.get(5, TimeUnit.SECONDS), "点击不发送必须返回 false");
        waitFor(() -> windowTitled(VisualPermissionPrompt.TITLE) == null);

        FutureTask<Boolean> allowed = new FutureTask<>(() -> listener.onVisualPermission(request));
        Thread.ofPlatform().daemon().name("visual-permission-allow").start(allowed);
        waitFor(() -> windowTitled(VisualPermissionPrompt.TITLE) != null);
        fx(() -> {
            dialogButton(dialogPane(VisualPermissionPrompt.TITLE), "允许发送").fire();
            return null;
        });
        assertTrue(allowed.get(5, TimeUnit.SECONDS), "点击允许发送必须返回 true");
        waitFor(() -> windowTitled(VisualPermissionPrompt.TITLE) == null);

        // 视图销毁（关闭标签）时未决许可返回 false，弹窗随之关闭
        FutureTask<Boolean> disposed = new FutureTask<>(() -> listener.onVisualPermission(request));
        Thread.ofPlatform().daemon().name("visual-permission-dispose").start(disposed);
        waitFor(() -> windowTitled(VisualPermissionPrompt.TITLE) != null);
        fx(() -> { w.bench.close(w.topic(root.id())); return null; });
        assertFalse(disposed.get(5, TimeUnit.SECONDS), "视图销毁后未决许可必须返回 false");
        waitFor(() -> windowTitled(VisualPermissionPrompt.TITLE) == null);
        assertNull(FAILURE.get());
    }

    private static SettingsDialog.VisionOption openSettingsAndChange(SettingsDialog.VisionOption expected,
                                                                      SettingsDialog.VisionOption target) throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        FutureTask<SettingsDialog.VisionOption> before = new FutureTask<>(() -> {
            try {
                DialogPane dialog = currentDialog();
                assertTrue(dialog.lookupAll(".label").stream().filter(Label.class::isInstance).map(Label.class::cast)
                        .anyMatch(l -> "仅影响按需图片识别，不会自动发送图片".equals(l.getText())), "缺少视觉识别说明");
                @SuppressWarnings("rawtypes")
                ComboBox vision = dialog.lookupAll(".combo-box").stream().map(ComboBox.class::cast)
                        .filter(combo -> combo.getItems().contains(SettingsDialog.VisionOption.AUTO)).findFirst().orElseThrow();
                assertEquals(expected, vision.getValue());
                vision.getSelectionModel().select(target);
                ((Button) dialog.lookupButton(ButtonType.OK)).fire();
                return expected;
            } catch (Throwable ex) {
                failure.compareAndSet(null, ex);
                try {
                    ((Button) currentDialog().lookupButton(ButtonType.CANCEL)).fire();
                } catch (Throwable ignored) {
                    // 弹窗未建立时无法取消；由超时失败报告原始异常。
                }
                return null;
            }
        });
        Platform.runLater(() -> {
            try {
                Button settings = w.lookupAll(".top-bar .button").stream().filter(Button.class::isInstance)
                        .map(Button.class::cast).filter(b -> "模型及主题设置".equals(b.getAccessibleText())).findFirst().orElseThrow();
                Platform.runLater(before);
                settings.fire();
            } catch (Throwable ex) {
                failure.compareAndSet(null, ex);
            }
        });
        SettingsDialog.VisionOption previous = before.get(8, TimeUnit.SECONDS);
        if (failure.get() != null) throw new AssertionError("设置弹窗交互失败", failure.get());
        waitFor(() -> !w.isDisabled());
        return previous;
    }

    private static final class FakeBridge implements ExternalBridge {
        final List<String> opened = Collections.synchronizedList(new ArrayList<>());
        final List<String> folders = Collections.synchronizedList(new ArrayList<>());
        volatile boolean failOpen;
        volatile boolean unsupported;
        volatile boolean failFolder;
        volatile String message = "无法用默认应用打开，可能没有可用关联程序。可复制路径或打开所在目录。";

        @Override
        public OpenResult open(String workspaceId, String relativePath) {
            opened.add(relativePath);
            if (failOpen) return OpenResult.fail(unsupported, message, null);
            return OpenResult.ok(Path.of(relativePath));
        }

        @Override
        public OpenResult openFolder(String workspaceId, String relativePath) {
            folders.add(relativePath);
            if (failFolder) return OpenResult.fail(false, "所在目录不可用: " + relativePath, null);
            return OpenResult.ok(Path.of(relativePath));
        }

        @Override
        public String absolutePath(String workspaceId, String relativePath) {
            return "C:\\用户 目录\\" + relativePath.replace('/', '\\');
        }
    }

    /** 仅供界面回归：以可预测的定位/摘录模拟常用文件检查；真实解析由适配器测试与整窗场景覆盖。 */
    private static final class StubEngine implements DocumentEngine {
        @Override
        public DocumentInspection inspect(Path file, DocumentFormat format) {
            try {
                String location = format.word() ? "正文" : format.image() ? "整图" : "数据!A1:D11";
                return new DocumentInspection(format, file.getFileName().toString(), Files.size(file), 1,
                        false, true, location, "销售额与增长率与年度计划", List.of(), List.of());
            } catch (IOException ex) {
                throw new SprigException("无法检查文件", ex);
            }
        }

        @Override
        public DocumentReadResult read(Path file, DocumentFormat format, DocumentReadRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public DocumentSearchResult search(Path file, DocumentFormat format, DocumentSearchRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public DocumentMutationDraft mutate(Path source, Path tempOutput, DocumentFormat format,
                                            DocumentMutationRequest request, List<Path> resolvedSources) {
            throw new UnsupportedOperationException();
        }

        @Override
        public DocumentVisualResult renderVisual(Path file, DocumentFormat format, DocumentVisualRequest request) {
            throw new UnsupportedOperationException();
        }
    }

    private static void write(String relative, String content) {
        Path path = wsRoot.resolve(relative);
        try {
            Files.createDirectories(path.getParent());
            Files.writeString(path, content);
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String clipboard() {
        try {
            return fx(() -> {
                String value = Clipboard.getSystemClipboard().getString();
                return value == null ? "" : value;
            });
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** 剪贴板可能被系统短暂占用：先放哨兵再点击，未命中时重试点击，并在 FX 异常时立即失败。 */
    private static void clickAndWaitForClipboard(String jsClick, String expected) throws Exception {
        fx(() -> { setClipboard("sentinel"); return null; });
        Thread.sleep(120);
        long limit = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        int attempts = 0;
        while (true) {
            if (FAILURE.get() != null) throw new AssertionError(FAILURE.get());
            String value = clipboard();
            if (expected.equals(value)) return;
            if (System.nanoTime() > limit) fail("剪贴板内容未达到预期: " + value);
            if (attempts++ % 6 == 0) fx(() -> { script(jsClick); return null; });
            Thread.sleep(80);
        }
    }

    private static void setClipboard(String text) {
        ClipboardContent content = new ClipboardContent();
        content.putString(text);
        Clipboard.getSystemClipboard().setContent(content);
    }

    private static void fireClick(Node node) {
        Event.fireEvent(node, new MouseEvent(MouseEvent.MOUSE_CLICKED, 0, 0, 0, 0, MouseButton.PRIMARY, 1,
                false, false, false, false, false, false, false, false, false, true, null));
    }

    private static void fireClick(Label label) {
        fireClick((Node) label);
    }

    @SuppressWarnings("unchecked")
    private static ListView<WorkspaceFileEntry> filesList() {
        return (ListView<WorkspaceFileEntry>) w.filesPanel.lookup(".global-files");
    }

    private static ListCell<?> cell(String text) {
        return (ListCell<?>) w.filesPanel.lookupAll(".list-cell").stream().filter(ListCell.class::isInstance)
                .map(ListCell.class::cast).filter(c -> text.equals(c.getText())).findFirst().orElse(null);
    }

    private static MenuItem contextItem(String cellText, String menuText) {
        ListCell<?> cell = cell(cellText);
        assertNotNull(cell, "找不到左栏列表项: " + cellText);
        return cell.getContextMenu().getItems().stream().filter(item -> menuText.equals(item.getText()))
                .findFirst().orElseThrow();
    }

    /** 预先安排对即将出现的确认弹窗点 OK；断言失败时改为取消，避免模态框卡住测试。 */
    private static FutureTask<Void> acceptNextConfirm(String expectedContent) {
        return new FutureTask<>(() -> {
            DialogPane pane = currentDialog();
            try {
                assertTrue(pane.getContentText().contains(expectedContent), pane.getContentText());
            } catch (Throwable ex) {
                Platform.runLater(() -> {
                    try {
                        ((Button) pane.lookupButton(ButtonType.CANCEL)).fire();
                    } catch (Throwable ignored) {
                        // 已无法关闭时由外层超时报告原始失败。
                    }
                });
                throw ex;
            }
            ((Button) pane.lookupButton(ButtonType.OK)).fire();
            return null;
        });
    }

    private static Label chipLabel(String text) {
        return (Label) w.bench.current().view().lookupAll(".chip .label").stream().filter(Label.class::isInstance)
                .map(Label.class::cast).filter(label -> text.equals(label.getText())).findFirst().orElse(null);
    }

    private static Button chipButton(HBox chip, String title) {
        return chip.getChildren().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> title.equals(button.getAccessibleText())).findFirst().orElse(null);
    }

    private static boolean hasBadge(String labelText, String badge) {
        Label label = chipLabel(labelText);
        if (label == null || !(label.getParent() instanceof HBox chip)) return false;
        return chip.getChildren().stream().filter(Label.class::isInstance).map(Label.class::cast)
                .anyMatch(child -> badge.equals(child.getText()));
    }

    private static Label chipBadge(String labelText, String badge) {
        Label label = chipLabel(labelText);
        if (label == null || !(label.getParent() instanceof HBox chip)) return null;
        return chip.getChildren().stream().filter(Label.class::isInstance).map(Label.class::cast)
                .filter(child -> badge.equals(child.getText())).findFirst().orElse(null);
    }

    private static Object script(String js) {
        WebView view = (WebView) w.bench.current().view().lookup(".web-view");
        return view.getEngine().getDocument() == null ? null : view.getEngine().executeScript(js);
    }

    private static List<Node> popupNodes(String selector) {
        List<Node> nodes = new ArrayList<>();
        for (Window window : Window.getWindows()) {
            if (window instanceof Popup && window.isShowing() && window.getScene() != null) {
                nodes.addAll(window.getScene().getRoot().lookupAll(selector));
            }
        }
        return nodes;
    }

    private static Window windowTitled(String title) {
        for (Window window : Window.getWindows()) {
            if (window.isShowing() && window instanceof Stage owner && title.equals(owner.getTitle())) return window;
        }
        return null;
    }

    private static DialogPane dialogPane(String title) {
        return (DialogPane) windowTitled(title).getScene().getRoot();
    }

    private static DialogPane currentDialog() {
        return Window.getWindows().stream().filter(Window::isShowing).map(window -> window.getScene().getRoot())
                .filter(DialogPane.class::isInstance).map(DialogPane.class::cast).findFirst().orElseThrow();
    }

    private static Button dialogButton(DialogPane pane, String text) {
        return pane.lookupAll(".button").stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> text.equals(button.getText())).findFirst().orElse(null);
    }

    private static void stop() throws Exception {
        fx(() -> {
            w.stop();
            stage.hide();
            stage = null;
            return null;
        });
        ctx.close();
    }

    private static void waitFor(Callable<Boolean> condition) throws Exception {
        long limit = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (!fx(condition)) {
            if (FAILURE.get() != null) throw new AssertionError(FAILURE.get());
            if (System.nanoTime() > limit) fail("等待界面状态超时");
            Thread.sleep(50);
        }
        if (FAILURE.get() != null) throw new AssertionError(FAILURE.get());
    }

    private static <T> T fx(Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(20, TimeUnit.SECONDS);
    }
}
