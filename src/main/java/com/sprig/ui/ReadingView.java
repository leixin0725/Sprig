package com.sprig.ui;

import com.sprig.application.WorkspaceFileService;
import javafx.application.Platform;
import javafx.beans.value.ObservableValue;
import javafx.concurrent.Worker;
import javafx.scene.control.Label;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.DragEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.text.FontSmoothingType;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import netscape.javascript.JSObject;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.events.Event;
import org.w3c.dom.events.EventListener;
import org.w3c.dom.events.EventTarget;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** 使用固定的只读页面，Java 持有 DOM 监听器，不向脚本暴露应用对象。 */
public final class ReadingView extends BorderPane {
    private static final Logger LOG = LoggerFactory.getLogger(ReadingView.class);
    private final ObservableValue<Number> outputScale = sceneProperty()
            .flatMap(scene -> scene.windowProperty()).flatMap(window -> window.outputScaleYProperty());
    private final WebEngine engine;
    private final MarkdownRenderService service;
    private final WorkspaceFileService files;
    private final String workspaceId;
    private final String relativePath;
    private final ThemeManager themes;
    private final BiConsumer<String, String> action;
    private final Consumer<ThemePalette.Resolved> themeListener = this::applyAppearance;
    private final EventListener clickListener = this::onClick;
    private record Editor(String id, String text, Consumer<String> submit) {}

    private JSObject reader;
    private Editor editor;
    private String content = "";
    private String pendingQuery;
    private boolean forceBottom;
    private boolean scheduled;
    private volatile boolean disposed;

    public ReadingView(MarkdownRenderService service, WorkspaceFileService files, String workspaceId,
                       String relativePath, ThemeManager themes, BiConsumer<String, String> action) {
        this.service = Objects.requireNonNull(service);
        this.files = Objects.requireNonNull(files);
        this.workspaceId = Objects.requireNonNull(workspaceId);
        this.relativePath = relativePath;
        this.themes = Objects.requireNonNull(themes);
        this.action = action;
        WebView web = new WebView();
        web.setFontSmoothingType(FontSmoothingType.GRAY);
        web.zoomProperty().bind(themes.readingZoom);
        web.setContextMenuEnabled(false);
        web.setMinSize(0, 0);
        web.addEventFilter(DragEvent.DRAG_DROPPED, event -> {
            if (event.getDragboard().hasFiles() || event.getDragboard().hasUrl()) {
                event.consume();
            }
        });
        setCenter(web);
        engine = web.getEngine();
        outputScale.addListener((obs, old, scale) -> applyTextScale());
        engine.setCreatePopupHandler(config -> null);
        engine.getLoadWorker().stateProperty().addListener((obs, old, state) -> onLoad(state));
        themes.addAppearanceListener(themeListener);
        engine.loadContent(service.readingDocument(themes.currentPalette()));
    }

    public static String icon(String name) {
        return "<span class=\"glyph\" aria-hidden=\"true\">&#" + Icons.code(name) + ";</span>";
    }

    public String markdown(String raw) {
        return service.renderToBodyHtml(raw);
    }

    /** 只接受应用拼装的可信结构，用户与模型文本必须先经 Markdown 渲染或 HTML 转义。 */
    public void showHtml(String html, boolean follow) {
        if (disposed || (!follow && content.equals(html))) {
            return;
        }
        content = html;
        forceBottom |= follow;
        if (reader != null && !scheduled) {
            scheduled = true;
            Platform.runLater(this::flush);
        }
    }

    /** 草稿保留在原消息位置，只有明确提交时才交给建枝用例。 */
    public void edit(String messageId, String raw, Consumer<String> submit) {
        if (disposed) {
            return;
        }
        if (editor == null) {
            editor = new Editor(messageId, raw, submit);
        }
        if (reader != null && !scheduled) {
            showEditor();
        }
    }

    private void showEditor() {
        if (!Boolean.TRUE.equals(reader.call("edit", editor.id(), editor.text()))) {
            editor = null;
        }
    }

    private void finishEdit(boolean submit) {
        if (editor == null) {
            return;
        }
        Editor previous = editor;
        Object value = reader.call("finishEdit", submit);
        if (value instanceof String text) {
            editor = null;
            if (submit && !text.isBlank()) {
                Platform.runLater(() -> {
                    if (!disposed) {
                        previous.submit().accept(text);
                    }
                });
            }
        }
    }

    public void find(String query) {
        if (reader != null) {
            reader.call("find", query);
        } else {
            pendingQuery = query;
        }
    }

    private void onLoad(Worker.State state) {
        if (disposed || (state != Worker.State.SUCCEEDED && state != Worker.State.FAILED)) {
            return;
        }
        if (state == Worker.State.SUCCEEDED && engine.executeScript("window.sprig") instanceof JSObject api) {
            reader = api;
            applyTextScale();
            ((EventTarget) engine.getDocument()).addEventListener("click", clickListener, false);
            applyAppearance(themes.currentPalette());
            flush();
        } else {
            setCenter(new Label("无法加载阅读区，请检查应用资源。"));
            LOG.error("阅读页面初始化失败", engine.getLoadWorker().getException());
        }
    }

    private void applyTextScale() {
        if (reader == null || !ReadingFonts.USE_WINDOWS_FONT) return;
        // 125% 下 WebKit 报告的 devicePixelRatio 为 2，按实际窗口缩放选择实测字号。
        var root = engine.getDocument().getDocumentElement();
        Number scale = outputScale.getValue();
        if (scale != null && scale.doubleValue() == 1.25) root.setAttribute("data-yahei-125", "");
        else root.removeAttribute("data-yahei-125");
    }

    private void applyAppearance(ThemePalette.Resolved palette) {
        if (reader != null) {
            var root = engine.getDocument().getDocumentElement();
            root.setAttribute("data-theme", palette.theme().name());
            root.setAttribute("style", palette.webStyle());
        }
    }

    private void flush() {
        scheduled = false;
        if (disposed) {
            return;
        }
        reader.call("update", content, forceBottom, relativePath == null, Character.toString(Icons.code("copy")));
        forceBottom = false;
        loadImages();
        if (editor != null && !Boolean.TRUE.equals(reader.getMember("editing"))) {
            showEditor();
        }
        if (pendingQuery != null) {
            find(pendingQuery);
            pendingQuery = null;
        }
    }

    private void loadImages() {
        var images = engine.getDocument().getElementsByTagName("img");
        Map<Element, String> pending = new LinkedHashMap<>();
        for (int i = 0; i < images.getLength(); i++) {
            Element image = (Element) images.item(i);
            if (image.hasAttribute("data-image")) {
                pending.put(image, image.getAttribute("data-image"));
                image.removeAttribute("data-image");
            }
        }
        if (!pending.isEmpty()) {
            CompletableFuture.runAsync(() -> readImages(pending));
        }
    }

    private void readImages(Map<Element, String> pending) {
        for (var entry : pending.entrySet()) {
            if (disposed) {
                return;
            }
            files.readMarkdownImage(workspaceId, relativePath, entry.getValue()).ifPresent(data ->
                    Platform.runLater(() -> {
                        if (!disposed) {
                            entry.getKey().setAttribute("src", data);
                        }
                    }));
        }
    }

    private void onClick(Event event) {
        Node node = (Node) event.getTarget();
        while (node instanceof Element element) {
            if ("button".equalsIgnoreCase(element.getTagName())) {
                if (element.hasAttribute("data-editor")) {
                    finishEdit("submit".equals(element.getAttribute("data-editor")));
                } else if ("copy-code glyph".equals(element.getAttribute("class"))) {
                    copyCode(element);
                } else if (action != null && element.hasAttribute("data-action")) {
                    String name = element.getAttribute("data-action");
                    String id = element.getAttribute("data-id");
                    Platform.runLater(() -> {
                        if (!disposed) {
                            action.accept(name, id);
                        }
                    });
                }
                return;
            }
            node = node.getParentNode();
        }
    }

    private static void copyCode(Element button) {
        Element pre = (Element) button.getParentNode();
        String code = pre.getElementsByTagName("code").item(0).getTextContent();
        ClipboardContent clipboard = new ClipboardContent();
        clipboard.putString(code);
        Clipboard.getSystemClipboard().setContent(clipboard);
    }

    public void dispose() {
        disposed = true;
        editor = null;
        themes.removeAppearanceListener(themeListener);
        if (reader != null) {
            ((EventTarget) engine.getDocument()).removeEventListener("click", clickListener, false);
            reader = null;
        }
        engine.load(null);
        setCenter(null);
    }
}
