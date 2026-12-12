package com.sprig.ui;

import com.sun.jna.platform.win32.WinDef.RECT;
import javafx.geometry.Rectangle2D;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 复现主屏 125% 与副屏 200% 的工作区差异。 */
class WindowSizeTest {
    private static final Rectangle2D PRIMARY = new Rectangle2D(0, 0, 2560, 1380);
    private static final Rectangle2D SECONDARY = new Rectangle2D(2560, 7, 2560, 1504);

    @Test
    void repeatedTripsPreserveLogicalSizeAndExcludeTaskbar() {
        WindowSize size = new WindowSize(1450, 860);
        for (int i = 0; i < 3; i++) {
            assertEquals(SECONDARY, size.fit(SECONDARY, 2700, 90, 2));
            assertEquals(new Rectangle2D(100, 80, 1813, 1075), size.fit(PRIMARY, 100, 80, 1.25));
        }
        assertEquals(1450, size.width());
        assertEquals(860, size.height());
    }

    @Test
    void manualResizeReplacesPreferredSize() {
        WindowSize size = new WindowSize(1450, 860);
        size.fit(SECONDARY, 2600, 30, 2);
        size.remember(960, 640);
        assertEquals(new Rectangle2D(1360, 580, 1200, 800), size.fit(PRIMARY, 1600, 620, 1.25));
    }

    @Test
    void constrainsOnlyOverflowingAxisWithNegativeOrigin() {
        WindowSize size = new WindowSize(1240, 760);
        var left = new Rectangle2D(-1280, -80, 1280, 752);
        assertEquals(new Rectangle2D(-1260, -80, 1240, 752), size.fit(left, -1260, -130, 1));
    }

    @Test
    void maximizedFrameMustCoverWholeWorkAreaIncludingBottom() {
        RECT work = rect(2560, 7, 5120, 1511);
        assertFalse(Win32WindowPlacement.covers(rect(2560, 7, 5120, 1387), work));
        assertTrue(Win32WindowPlacement.covers(rect(2547, -6, 5133, 1524), work));
        assertTrue(Win32WindowPlacement.covers(work, work));
    }

    private RECT rect(int left, int top, int right, int bottom) {
        RECT result = new RECT();
        result.left = left;
        result.top = top;
        result.right = right;
        result.bottom = bottom;
        return result;
    }
}
