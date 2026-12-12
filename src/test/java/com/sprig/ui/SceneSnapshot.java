package com.sprig.ui;

/** 仅在显式启用视觉验收时保存临时测试窗口。 */
final class SceneSnapshot {
    static void save(javafx.stage.Window stage, String name) throws Exception {
        var image = stage.getScene().snapshot(null);
        int width = (int) image.getWidth(), height = (int) image.getHeight();
        var png = new java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) png.setRGB(x, y, image.getPixelReader().getArgb(x, y));
        }
        javax.imageio.ImageIO.write(png, "png", new java.io.File("target/" + name + ".png"));
    }

}
