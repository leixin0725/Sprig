package com.sprig.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证胶囊气泡提示框居中对齐、右边界夹紧及底部不足翻转逻辑。 */
class BubbleTooltipTest {

    @Test
    void centersBelowAnchorWhenSpaceIsSufficient() {
        var pos = BubbleTooltip.computeAnchorPosition(
                500, 546, 0, 40, 80, 30, 0, 1920, 0, 1040, 4, 6);
        assertFalse(pos.above());
        assertEquals(483, pos.x(), 0.001);
        assertEquals(44, pos.y(), 0.001);
        assertEquals(0, pos.arrowOffsetX(), 0.001);
    }

    @Test
    void clampsNearRightEdgeWhilePointingArrowAtAnchorCenter() {
        // 模拟窗口贴右边缘最大化时的关闭按钮（1874..1920）
        var pos = BubbleTooltip.computeAnchorPosition(
                1874, 1920, 0, 40, 76, 30, 0, 1920, 0, 1040, 4, 6);
        assertFalse(pos.above());
        assertEquals(1838, pos.x(), 0.001);
        // 锚点中心 1897，气泡中心 1876，偏移 +21
        assertEquals(21, pos.arrowOffsetX(), 0.001);
    }

    @Test
    void flipsAboveAnchorWhenBottomSpaceIsInsufficient() {
        var pos = BubbleTooltip.computeAnchorPosition(
                500, 540, 1000, 1036, 70, 30, 0, 1920, 0, 1040, 4, 6);
        assertTrue(pos.above());
        assertEquals(966, pos.y(), 0.001);
    }
}
