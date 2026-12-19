package com.sprig.ui;

import javafx.scene.control.Button;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.text.Font;

import java.io.IOException;
import java.util.Properties;

/** Lucide 字体与映射来自同一版本，避免升级后码位错配。 */
public final class Icons {
    private static final Properties CODES = new Properties();
    private static final Font FONT;
    static {
        try (var map = Icons.class.getResourceAsStream("/icons/lucide.properties");
             var font = Icons.class.getResourceAsStream("/icons/lucide.ttf")) {
            CODES.load(map);
            FONT = Font.loadFont(font, 16);
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private Icons() {}

    public static int code(String name) {
        return Integer.parseInt(CODES.getProperty(name, CODES.getProperty("circle-help")), 16);
    }

    static Label glyph(String name) {
        Label label = new Label(Character.toString(code(name)));
        label.setFont(FONT);
        label.getStyleClass().add("glyph");
        return label;
    }

    static Button button(String icon, String title, Runnable action) {
        Button button = button(icon, title);
        button.setOnAction(e -> action.run());
        return button;
    }

    static Button button(String icon, String title) {
        Button button = new Button("", glyph(icon));
        button.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        button.setAccessibleText(title);
        BubbleTooltip.install(button, title);
        button.getStyleClass().add("icon");
        return button;
    }

    static void setTooltip(Button button, String title) {
        BubbleTooltip.updateText(button, title);
    }
}
