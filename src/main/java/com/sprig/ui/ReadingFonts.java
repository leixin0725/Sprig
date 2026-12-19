package com.sprig.ui;

import javafx.scene.text.Font;

import java.io.IOException;

/** 阅读区离线字体。每个进程只注册一次，避免每个 WebView 内嵌整套中文字库。 */
final class ReadingFonts {
    private static final int[] WEIGHTS = {400, 500, 600, 700};
    private static boolean loaded;
    // 2026-12-19 实测 JavaFX 21.0.5 中 Font.getFamilies() 同样会固定字体缓存，须先完成 Font.loadFont()。
    static final boolean USE_WINDOWS_FONT = detectWindowsFont();

    private ReadingFonts() {}

    private static boolean detectWindowsFont() {
        load();
        return System.getProperty("os.name").startsWith("Windows")
                && Font.getFamilies().contains("Microsoft YaHei UI");
    }

    // 2026-12-12 实测 JavaFX 21.0.5 的 WebKit 首次查询时缓存字体族，须在构造首个 WebView 前完成注册。
    static synchronized void load() {
        if (loaded) return;
        for (int weight : WEIGHTS) {
            register("SprigLatin" + weight);
            register("SprigSC" + weight);
        }
        loaded = true;
    }

    private static void register(String name) {
        String path = "/reading/fonts/" + name + ".ttf";
        try (var stream = ReadingFonts.class.getResourceAsStream(path)) {
            if (stream == null || Font.loadFont(stream, Font.getDefault().getSize()) == null) {
                throw new IllegalStateException("阅读字体无法加载 " + path);
            }
        } catch (IOException e) {
            throw new IllegalStateException("读取字体失败 " + path, e);
        }
    }

    // WebKit 会在首选字体内回退到系统中文字形，显式划分字符范围才能保留中文 500 和 600 字重。
    static String css() {
        StringBuilder css = new StringBuilder();
        for (int weight : WEIGHTS) {
            String preferred = weight == 400 && USE_WINDOWS_FONT
                    ? "local(\"Microsoft YaHei UI\"), " : "";
            css.append("""
                    @font-face { font-family:Inter; font-weight:%1$s; src:local("SprigLatin%1$s");
                        unicode-range:U+0000-00FF,U+0131,U+0152-0153,U+2013-2014,U+2022,U+2026,U+20AC; }
                    @font-face { font-family:"Sprig Chinese"; font-weight:%1$s; src:%2$slocal("SprigSC%1$s"); }
                    """.formatted(Integer.toString(weight), preferred));
        }
        return css.toString();
    }
}
