package com.sprig.ui;

import com.sprig.ui.Win32WindowBridge.PixelRect;
import javafx.geometry.BoundingBox;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.sprig.ui.Win32WindowBridge.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** 验证 Win32 命中判定与 DPI/多屏物理坐标换算。 */
class Win32WindowBridgeTest {

    private static final PixelRect WINDOW = new PixelRect(100, 100, 1100, 800);
    private static final PixelRect TOP_BAR = new PixelRect(100, 100, 1100, 144);
    private static final PixelRect MAX_BUTTON = new PixelRect(1010, 106, 1052, 138);
    private static final List<PixelRect> INTERACTIVE = List.of(
            new PixelRect(140, 106, 360, 138),  // 工作区下拉框
            new PixelRect(968, 106, 1010, 138), // 最小化按钮
            new PixelRect(1052, 106, 1094, 138) // 关闭按钮
    );

    @Test
    void detectsResizeBordersAndCornersWhenRestored() {
        assertEquals(HTTOPLEFT, hit(101, 101, false));
        assertEquals(HTTOPRIGHT, hit(1098, 102, false));
        assertEquals(HTBOTTOMLEFT, hit(102, 798, false));
        assertEquals(HTBOTTOMRIGHT, hit(1098, 798, false));
        assertEquals(HTLEFT, hit(101, 300, false));
        assertEquals(HTRIGHT, hit(1097, 300, false));
        assertEquals(HTTOP, hit(500, 102, false));
        assertEquals(HTBOTTOM, hit(500, 797, false));
    }

    @Test
    void disablesBorderResizeAndKeepsTopEdgeUsableWhenMaximized() {
        PixelRect full = new PixelRect(0, 0, 1920, 1032);
        PixelRect bar = new PixelRect(0, 0, 1920, 44);
        PixelRect maxBtn = new PixelRect(1830, 4, 1872, 36);
        List<PixelRect> controls = List.of(new PixelRect(1872, 4, 1916, 36));

        assertEquals(HTCAPTION, computeHitTest(500, 0, full, true, true, 6, bar, maxBtn, controls));
        assertEquals(HTMAXBUTTON, computeHitTest(1850, 10, full, true, true, 6, bar, maxBtn, controls));
        assertEquals(HTCLIENT, computeHitTest(1900, 10, full, true, true, 6, bar, maxBtn, controls));
    }

    @Test
    void distinguishesCaptionMaximizeButtonAndInteractiveControls() {
        assertEquals(HTCAPTION, hit(550, 120, false));
        assertEquals(HTMAXBUTTON, hit(1030, 120, false));
        assertEquals(HTCLIENT, hit(200, 120, false));
        assertEquals(HTCLIENT, hit(980, 120, false));
        assertEquals(HTCLIENT, hit(1070, 120, false));
        assertEquals(HTCLIENT, hit(550, 300, false));
    }

    @Test
    void mapsSceneBoundsAcrossNegativeMultiMonitorAndHiDpi() {
        PixelRect scaled = toPhysicalRect(new BoundingBox(10, 4, 40, 32), -1920, 0, 1.5, 1.5);
        assertEquals(new PixelRect(-1905, 6, -1845, 54), scaled);
    }

    private static int hit(int x, int y, boolean maximized) {
        return computeHitTest(x, y, WINDOW, maximized, true, 6, TOP_BAR, MAX_BUTTON, INTERACTIVE);
    }
}
