package com.sprig.ui;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 默认强调色及其派生值只允许在 ThemePalette 中写死，样式消费方必须引用角色。 */
class UiAccentSourceTest {

    @Test
    void defaultAccentLiteralsDoNotReturnToStylesOrOtherJavaSources() throws IOException {
        for (Path path : authored(path -> path.toString().endsWith(".css")
                || path.toString().endsWith(".java") && !path.getFileName().toString().equals("ThemePalette.java"))) {
            String source = Files.readString(path).toUpperCase(Locale.ROOT);
            assertFalse(source.contains("#7A383F"), () -> path + " repeats light accent literal");
            assertFalse(source.contains("#85C7C0"), () -> path + " repeats dark accent literal");
        }
    }

    @Test
    void stylesStillUseTokenRolesForAccentDrivenPrimaryAndSelectionSurfaces() throws IOException {
        String light = Files.readString(Path.of("src/main/resources/styles/app-light.css"));
        String dark = Files.readString(Path.of("src/main/resources/styles/app-dark.css"));
        for (String css : new String[]{light, dark}) {
            assertTrue(css.contains("-fx-background-color: -sprig-primary-bg"));
            assertTrue(css.contains("-fx-text-fill: -sprig-primary-text"));
            assertTrue(css.contains("-fx-background-color: -sprig-primary-hover"));
        }
        String workbench = Files.readString(Path.of("src/main/resources/styles/workbench.css"));
        assertTrue(workbench.contains("-fx-text-fill: -sprig-on-accent;"));
        assertTrue(workbench.contains("-fx-text-fill: -sprig-on-accent-surface;"));
        assertTrue(workbench.contains(".chrome-tab-bg { -fx-fill: -fx-background;"));
        assertTrue(workbench.contains(".chrome-tab-hover {"));
        assertTrue(workbench.contains(".root:keyboard-focus .workbench-tabs:focused"));
        assertFalse(workbench.contains("\n.button.icon:focused"));
        assertFalse(workbench.contains("\n.home-row:focused"));
        assertFalse(workbench.contains("\n.composer .menu-button:focused"));
    }

    private static java.util.List<Path> authored(java.util.function.Predicate<Path> filter) throws IOException {
        try (Stream<Path> paths = Files.walk(Path.of("src/main"))) {
            return paths.filter(Files::isRegularFile).filter(filter).toList();
        }
    }
}
