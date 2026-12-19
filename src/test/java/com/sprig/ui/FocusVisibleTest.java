package com.sprig.ui;

import javafx.scene.input.KeyCode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证键盘导航焦点键判定。 */
class FocusVisibleTest {

    @Test
    void detectsKeyboardNavigationKeys() {
        for (KeyCode code : new KeyCode[]{
                KeyCode.TAB, KeyCode.UP, KeyCode.DOWN, KeyCode.LEFT, KeyCode.RIGHT,
                KeyCode.HOME, KeyCode.END, KeyCode.PAGE_UP, KeyCode.PAGE_DOWN}) {
            assertTrue(FocusVisible.isNavigationKey(code), code::name);
        }
    }

    @Test
    void ignoresNonNavigationKeysAndNull() {
        assertFalse(FocusVisible.isNavigationKey(null));
        for (KeyCode code : new KeyCode[]{KeyCode.A, KeyCode.ENTER, KeyCode.ESCAPE, KeyCode.SPACE, KeyCode.SHIFT}) {
            assertFalse(FocusVisible.isNavigationKey(code), code::name);
        }
    }
}
