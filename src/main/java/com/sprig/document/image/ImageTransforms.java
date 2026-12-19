package com.sprig.document.image;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;

/** 图片几何变换：裁剪、顺时针旋转、缩放与透明/白底转换；结果为内存 BufferedImage。 */
final class ImageTransforms {

    private ImageTransforms() {
    }

    static BufferedImage crop(BufferedImage source, int x, int y, int width, int height, boolean alpha) {
        BufferedImage target = canvas(width, height, alpha);
        Graphics2D graphics = target.createGraphics();
        try {
            drawHints(graphics);
            graphics.drawImage(source, 0, 0, width, height, x, y, x + width, y + height, null);
        } finally {
            graphics.dispose();
        }
        return target;
    }

    static BufferedImage rotateClockwise(BufferedImage source, int degrees, boolean alpha) {
        int width = source.getWidth();
        int height = source.getHeight();
        boolean swap = degrees == 90 || degrees == 270;
        int targetWidth = swap ? height : width;
        int targetHeight = swap ? width : height;
        BufferedImage target = canvas(targetWidth, targetHeight, alpha);
        Graphics2D graphics = target.createGraphics();
        try {
            drawHints(graphics);
            AffineTransform transform = new AffineTransform();
            if (degrees == 90) {
                transform.translate(height, 0);
                transform.rotate(Math.PI / 2);
            } else if (degrees == 180) {
                transform.translate(width, height);
                transform.rotate(Math.PI);
            } else if (degrees == 270) {
                transform.translate(0, width);
                transform.rotate(-Math.PI / 2);
            }
            graphics.drawImage(source, transform, null);
        } finally {
            graphics.dispose();
        }
        return target;
    }

    static BufferedImage resize(BufferedImage source, int width, int height, boolean alpha) {
        BufferedImage target = canvas(width, height, alpha);
        Graphics2D graphics = target.createGraphics();
        try {
            drawHints(graphics);
            graphics.drawImage(source, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }
        return target;
    }

    /** 在不超过 maxPixels 的前提下按比例缩小；返回新图，调用方负责判断是否变化。 */
    static BufferedImage resizeToFit(BufferedImage source, long maxPixels) {
        int width = source.getWidth();
        int height = source.getHeight();
        long pixels = (long) width * height;
        if (pixels <= maxPixels) {
            return source;
        }
        double scale = Math.sqrt((double) maxPixels / pixels);
        int targetWidth = Math.max(1, (int) Math.floor(width * scale));
        int targetHeight = Math.max(1, (int) Math.floor(height * scale));
        while ((long) targetWidth * targetHeight > maxPixels) {
            if (targetWidth >= targetHeight && targetWidth > 1) {
                targetWidth--;
            } else if (targetHeight > 1) {
                targetHeight--;
            } else {
                break;
            }
        }
        return resize(source, targetWidth, targetHeight, source.getColorModel().hasAlpha());
    }

    static BufferedImage convertType(BufferedImage source, boolean alpha) {
        if (alpha && source.getType() == BufferedImage.TYPE_INT_ARGB) {
            return source;
        }
        if (!alpha && source.getType() == BufferedImage.TYPE_INT_RGB) {
            return source;
        }
        BufferedImage target = canvas(source.getWidth(), source.getHeight(), alpha);
        Graphics2D graphics = target.createGraphics();
        try {
            drawHints(graphics);
            graphics.drawImage(source, 0, 0, null);
        } finally {
            graphics.dispose();
        }
        return target;
    }

    private static BufferedImage canvas(int width, int height, boolean alpha) {
        BufferedImage image = new BufferedImage(width, height,
                alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        if (!alpha) {
            Graphics2D graphics = image.createGraphics();
            try {
                graphics.setColor(Color.WHITE);
                graphics.fillRect(0, 0, width, height);
            } finally {
                graphics.dispose();
            }
        }
        return image;
    }

    private static void drawHints(Graphics2D graphics) {
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        graphics.setRenderingHint(RenderingHints.KEY_DITHERING, RenderingHints.VALUE_DITHER_ENABLE);
    }
}
