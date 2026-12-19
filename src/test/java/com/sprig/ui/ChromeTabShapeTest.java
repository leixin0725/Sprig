package com.sprig.ui;

import javafx.scene.shape.ArcTo;
import javafx.scene.shape.ClosePath;
import javafx.scene.shape.MoveTo;
import javafx.scene.shape.PathElement;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证 Chrome 式激活标签单路径几何的对称性、外扩弧向与小尺寸安全夹紧。 */
class ChromeTabShapeTest {

    @Test
    void buildsSymmetricClosedOutwardBottomCornerPath() {
        List<PathElement> elements = ChromeTabShape.buildFillPath(180, 38, 4, 8);
        assertEquals(9, elements.size());

        MoveTo start = assertInstanceOf(MoveTo.class, elements.getFirst());
        assertEquals(0, start.getX(), 0.001);
        assertEquals(38, start.getY(), 0.001);

        ArcTo bottomLeft = assertInstanceOf(ArcTo.class, elements.get(1));
        assertEquals(8, bottomLeft.getX(), 0.001);
        assertEquals(30, bottomLeft.getY(), 0.001);
        assertFalse(bottomLeft.isSweepFlag());

        ArcTo topLeft = assertInstanceOf(ArcTo.class, elements.get(3));
        assertEquals(16, topLeft.getX(), 0.001);
        assertEquals(4, topLeft.getY(), 0.001);
        assertTrue(topLeft.isSweepFlag());

        ArcTo topRight = assertInstanceOf(ArcTo.class, elements.get(5));
        assertEquals(172, topRight.getX(), 0.001);
        assertEquals(12, topRight.getY(), 0.001);
        assertTrue(topRight.isSweepFlag());

        ArcTo bottomRight = assertInstanceOf(ArcTo.class, elements.get(7));
        assertEquals(180, bottomRight.getX(), 0.001);
        assertEquals(38, bottomRight.getY(), 0.001);
        assertFalse(bottomRight.isSweepFlag());

        assertInstanceOf(ClosePath.class, elements.getLast());
    }

    @Test
    void clampsRadiusAndHandlesDegenerateBoundsSafely() {
        assertTrue(ChromeTabShape.buildFillPath(0, 38, 4, 8).isEmpty());
        assertTrue(ChromeTabShape.buildFillPath(120, 0, 4, 8).isEmpty());
        assertEquals(5, ChromeTabShape.effectiveRadius(20, 40, 4, 12), 0.001);
        assertEquals(4, ChromeTabShape.effectiveRadius(120, 12, 4, 12), 0.001);
        List<PathElement> focus = ChromeTabShape.buildFocusPath(120, 38, 4, 8);
        assertEquals(9, focus.size());
        assertEquals(4, focus.stream().filter(ArcTo.class::isInstance).count());
        assertTrue(ChromeTabShape.buildFocusPath(1, 38, 4, 8).isEmpty());
    }
}
