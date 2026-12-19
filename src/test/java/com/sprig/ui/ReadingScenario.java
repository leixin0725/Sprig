package com.sprig.ui;

import javafx.application.Platform;
import javafx.concurrent.Worker;
import javafx.scene.Scene;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import javafx.stage.Stage;
import netscape.javascript.JSObject;
import org.junit.jupiter.api.Test;

import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** 在实际 JavaFX WebKit 中验证离线资源、增量更新和精确选区。 */
class ReadingScenario {
    private WebEngine engine;
    private Stage stage;

    @Test
    void readingLifecycle() throws Exception {
        Platform.startup(() -> Platform.setImplicitExit(false));
        var service = new MarkdownRenderService();
        try {
            fx(() -> {
                ReadingFonts.load();
                var web = new WebView();
                engine = web.getEngine();
                stage = new Stage();
                stage.setScene(new Scene(web, 1120, 550));
                stage.show();
                engine.loadContent(service.readingDocument(MarkdownRenderService.Theme.DARK));
                return null;
            });
            until(() -> engine.getLoadWorker().getState() == Worker.State.SUCCEEDED);
            fx(() -> {
                var api = assertInstanceOf(JSObject.class, engine.executeScript("window.sprig"));
                String md = """
                        ## 复习这件事：你缺的不是资料，而是行动
                        🎯 模拟自测（推荐） **中文 Bold** 🗺️ ⚠️ 👨‍👩‍👧‍👦 👍🏽

                        先通读笔记，再做一组练习。弄清当前进度到哪儿了。 `files/数值分析第1章.md`

                        #### 四级标题 · LaTeX
                        欧拉公式 $e^{i\\pi}+1=0$ 和 \\(a^2+b^2=c^2\\)

                        $$
                        \\int_0^1 x^2\\,dx = \\frac{1}{3}
                        $$

                        \\[\\begin{pmatrix}1&2\\\\3&4\\end{pmatrix}\\]
                        """;
                api.call("update", service.renderToBodyHtml(md), false, false, "");
                assertEquals(true, js("getComputedStyle(document.querySelector('p code')).fontFamily.includes('Sprig Chinese')"));
                assertEquals(5, js("document.querySelectorAll('.sprig-emoji').length"));
                assertEquals(4, js("document.querySelectorAll('.katex').length"),
                        () -> js("document.querySelector('main').innerText").toString());
                assertEquals("600", js("getComputedStyle(document.querySelector('h2')).fontWeight"));
                assertEquals("500", js("getComputedStyle(document.querySelector('h4')).fontWeight"));
                js("""
                        var range = document.createRange(), paras = document.querySelectorAll('p');
                        range.setStart(paras[0], 0);
                        range.setEnd(paras[1].firstChild, 6);
                        getSelection().addRange(range);
                        """);
                return null;
            });
            until(() -> Boolean.TRUE.equals(js("document.querySelectorAll('#selection-layer i').length > 4")));
            fx(() -> {
                assertEquals(true, js("""
                        [...document.querySelectorAll('#selection-layer i')].every(mark => {
                            const r = mark.getBoundingClientRect();
                            return r.left >= 119 && r.right < 800 && r.height < 35;
                        })
                        """));
                if (Boolean.getBoolean("sprig.test.snapshot")) SceneSnapshot.save(stage, "reading-check");
                js("""
                        var copied, copyEvent = new Event('copy', {cancelable:true});
                        Object.defineProperty(copyEvent, 'clipboardData', {value:{
                            setData: (type, value) => copied = value
                        }});
                        document.dispatchEvent(copyEvent);
                        """);
                assertTrue(js("copied").toString().contains("👨‍👩‍👧‍👦"));
                js("sprig.find('pi')");
                js("document.dispatchEvent(copyEvent)");
                assertEquals("$e^{i\\pi}+1=0$", js("copied"));
                assertEquals(true, js("getSelection().toString().length > 0"));
                String samples = System.getProperty("sprig.test.samples");
                if (samples != null) checkSamples(service, java.nio.file.Path.of(samples));
                return null;
            });
            verifyRenderedFontWeights();
        } finally {
            fx(() -> { if (stage != null) stage.close(); return null; });
            Platform.exit();
        }
    }

    private void checkSamples(MarkdownRenderService service, java.nio.file.Path samples) throws Exception {
        var api = (JSObject) js("window.sprig");
        for (String site : java.util.List.of("AAEL", "Nessum")) {
            String md = java.nio.file.Files.readString(samples.resolve(site).resolve("else/Markdown渲染样式总览.md"));
            var palette = ThemePalette.resolve(site.equals("AAEL")
                    ? com.sprig.domain.AppTheme.LIGHT : com.sprig.domain.AppTheme.DARK, (String) null);
            js("document.documentElement.setAttribute('style','" + palette.webStyle() + "')");
            js("document.documentElement.dataset.theme='" + palette.theme().name() + "'");
            api.call("update", service.renderToBodyHtml(md), false, false, "");
            assertEquals(6, js("new Set([...document.querySelectorAll('h1,h2,h3,h4,h5,h6')].map(h=>h.tagName)).size"));
            assertEquals(true, js("document.querySelectorAll('.katex').length >= 2"));
            assertEquals(true, js("document.documentElement.scrollWidth <= innerWidth"));
        }
    }

    // 仅断言 getComputedStyle().fontWeight 无法发现随包字体被回退，须校验实际渲染墨水量单调递增。
    private void verifyRenderedFontWeights() throws Exception {
        fx(() -> {
            js("""
                    window.__weightProbeReady = false;
                    const box = document.createElement('div');
                    box.id = 'weight-probe';
                    box.style.cssText = 'position:fixed;inset:0;background:#000;color:#fff;z-index:9999;padding:12px;margin:0;';
                    const add = (id, family, weight, text) => {
                        const row = document.createElement('div');
                        const span = document.createElement('span');
                        span.id = id;
                        span.textContent = text;
                        span.style.cssText = `display:inline-block;font-family:${family};font-weight:${weight};font-size:24px;line-height:1.2;padding:2px 6px;margin:2px;font-style:normal;`;
                        row.append(span);
                        box.append(row);
                    };
                    for (const w of [400, 500, 600, 700]) add('zh-' + w, '"Sprig Chinese"', w, '标题加粗测试');
                    for (const w of [400, 500, 600, 700]) add('en-' + w, 'Inter', w, 'Heading Bold');
                    document.body.append(box);
                    requestAnimationFrame(() => requestAnimationFrame(() => window.__weightProbeReady = true));
                    """);
            return null;
        });
        until(() -> Boolean.TRUE.equals(js("window.__weightProbeReady")));
        fx(() -> {
            try {
                var scene = stage.getScene();
                var image = scene.snapshot(null);
                assertStrictlyIncreasingWeights("zh", image, scene);
                assertStrictlyIncreasingWeights("en", image, scene);
            } finally {
                js("document.getElementById('weight-probe')?.remove();");
            }
            return null;
        });
    }

    private void assertStrictlyIncreasingWeights(String prefix, javafx.scene.image.WritableImage image, Scene scene) {
        double sx = image.getWidth() / scene.getWidth();
        double sy = image.getHeight() / scene.getHeight();
        var reader = image.getPixelReader();
        int[] weights = {400, 500, 600, 700};
        double[] inks = new double[weights.length];
        for (int i = 0; i < weights.length; i++) {
            String[] r = js("""
                    (() => {
                        const b = document.getElementById('%s-%d').getBoundingClientRect();
                        return [b.left, b.top, b.right, b.bottom].join(',');
                    })()
                    """.formatted(prefix, weights[i])).toString().split(",");
            int x0 = Math.max(0, (int) Math.floor(Double.parseDouble(r[0]) * sx));
            int y0 = Math.max(0, (int) Math.floor(Double.parseDouble(r[1]) * sy));
            int x1 = Math.min((int) image.getWidth(), (int) Math.ceil(Double.parseDouble(r[2]) * sx));
            int y1 = Math.min((int) image.getHeight(), (int) Math.ceil(Double.parseDouble(r[3]) * sy));
            double sum = 0;
            for (int y = y0; y < y1; y++) {
                for (int x = x0; x < x1; x++) {
                    sum += ((reader.getArgb(x, y) >> 8) & 0xff) / 255.0;
                }
            }
            inks[i] = sum;
        }
        String summary = String.format("%s inks: 400=%.1f, 500=%.1f, 600=%.1f, 700=%.1f",
                prefix, inks[0], inks[1], inks[2], inks[3]);
        for (int i = 1; i < inks.length; i++) {
            assertTrue(inks[i] > inks[i - 1], summary);
        }
    }

    private Object js(String expression) {
        return engine.executeScript(expression);
    }

    private static void until(Callable<Boolean> condition) throws Exception {
        for (int i = 0; i < 150; i++) {
            if (fx(condition)) return;
            Thread.sleep(50);
        }
        fail("阅读区未达到预期状态");
    }

    private static <T> T fx(Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(15, TimeUnit.SECONDS);
    }
}
