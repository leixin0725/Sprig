package com.sprig.ui;

import com.sprig.ui.Win32WindowBridge.User32Ex;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef.HWND;
import com.sun.jna.platform.win32.WinDef.LPARAM;
import com.sun.jna.platform.win32.WinDef.RECT;
import com.sun.jna.platform.win32.WinDef.WPARAM;
import com.sun.jna.platform.win32.WinUser;
import com.sun.jna.platform.win32.WinUser.HMONITOR;
import com.sun.jna.platform.win32.WinUser.MONITORINFO;
import javafx.application.Platform;
import javafx.geometry.Rectangle2D;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 在 Win32 物理坐标中处理跨屏移动，避免混用不同显示器的逻辑原点。 */
final class Win32WindowPlacement {
    private static final Logger LOG = LoggerFactory.getLogger(Win32WindowPlacement.class);
    private static final int WMSZ_BOTTOMRIGHT = 8;
    private final HWND hwnd;
    private final WindowSize size;
    private HMONITOR origin;
    private boolean moving;
    private boolean resizing;
    private boolean applying;
    private boolean closed;

    Win32WindowPlacement(HWND hwnd, WindowSize size) {
        this.hwnd = hwnd;
        this.size = size;
    }

    void begin() {
        origin = monitor();
        moving = false;
        resizing = false;
    }

    void moving() {
        // 从最大化下拉还原也会收到 WM_SIZING，移动手势不能覆盖用户尺寸。
        moving = true;
    }

    void sizing() {
        resizing = true;
    }

    void end() {
        HMONITOR start = origin;
        origin = null;
        boolean resized = resizing && !moving;
        // 等系统完成贴靠以及 Glass 的 DPI 更新，避免在拖动循环中反复改写窗口。
        if (start != null) Platform.runLater(() -> finish(start, resized));
    }

    void close() {
        closed = true;
    }

    private void finish(HMONITOR start, boolean resized) {
        if (closed || origin != null || User32Ex.INSTANCE.IsZoomed(hwnd) || User32Ex.INSTANCE.IsIconic(hwnd)) return;
        HMONITOR target = monitor();
        if (target == null || (!resized && start.equals(target)) || arranged()) return;
        RECT window = new RECT();
        int dpi = User32Ex.INSTANCE.GetDpiForWindow(hwnd);
        if (dpi <= 0 || !User32.INSTANCE.GetWindowRect(hwnd, window)) return;
        double scale = dpi / 96.0;
        if (resized) {
            size.remember((window.right - window.left) / scale, (window.bottom - window.top) / scale);
            return;
        }
        MONITORINFO info = monitorInfo(target);
        if (info != null) fit(window, info.rcWork, scale);
    }

    private boolean arranged() {
        try {
            return User32Ex.INSTANCE.IsWindowArranged(hwnd);
        } catch (UnsatisfiedLinkError unavailable) {
            // Windows 10 1903 以前没有贴靠查询接口。
            return false;
        }
    }

    private void fit(RECT window, RECT work, double scale) {
        var area = new Rectangle2D(work.left, work.top, work.right - work.left, work.bottom - work.top);
        var bounds = size.fit(area, window.left, window.top, scale);
        applying = true;
        try {
            if (!User32.INSTANCE.SetWindowPos(hwnd, null, (int) bounds.getMinX(), (int) bounds.getMinY(),
                    (int) bounds.getWidth(), (int) bounds.getHeight(), WinUser.SWP_NOACTIVATE | WinUser.SWP_NOZORDER)) {
                LOG.warn("跨屏调整窗口尺寸失败，目标区域 {}", bounds);
            }
        } finally {
            applying = false;
        }
    }

    void preparePosition(Pointer previous, LPARAM param) {
        boolean maximized = User32Ex.INSTANCE.IsZoomed(hwnd);
        boolean dragging = origin != null && moving;
        if (!dragging && !applying && !maximized && !arranged()) return;
        WindowPos pos = new WindowPos(new Pointer(param.longValue()));
        if ((pos.flags & (WinUser.SWP_NOMOVE | WinUser.SWP_NOSIZE)) != 0) return;
        RECT proposed = pos.bounds();
        if (maximized) {
            MONITORINFO target = forRect(proposed);
            if (target != null && !covers(proposed, target.rcWork)) {
                proposed = target.rcWork;
                pos.setBounds(proposed);
            }
        }
        // JavaFX 21.0.5（2026-12-12 实测）：GlassWindow.cpp 在 WM_SIZING 后按给定矩形
        // 选屏，否则 WinWindow.notifyMoving 会按旧逻辑尺寸放大候选区域，导致高 DPI 屏命中率不足。
        notifySizing(previous, proposed);
    }

    void syncScreenBeforeResize(Pointer previous, double outputScale) {
        if ((origin == null && !applying) || User32Ex.INSTANCE.IsIconic(hwnd)) return;
        int dpi = User32Ex.INSTANCE.GetDpiForWindow(hwnd);
        if (dpi <= 0 || dpi == Math.round(outputScale * 96)) return;
        MONITORINFO target = current();
        if (target == null) return;

        // 拖动中 Windows 已切换 DPI，Glass 可能还在等待更多窗口面积进入目标屏。
        // 在 WM_SIZE 换算逻辑尺寸前只向 Glass 提供选屏矩形，不移动系统窗口或改变鼠标锚点。
        WindowPos hint = new WindowPos();
        hint.hwnd = hwnd;
        hint.flags = WinUser.SWP_NOACTIVATE | WinUser.SWP_NOZORDER;
        hint.setBounds(target.rcWork);
        notifySizing(previous, target.rcWork);
        User32.INSTANCE.CallWindowProc(previous, hwnd, Win32WindowBridge.WM_WINDOWPOSCHANGING,
                new WPARAM(0), new LPARAM(Pointer.nativeValue(hint.getPointer())));
    }

    private void notifySizing(Pointer previous, RECT proposed) {
        proposed.write();
        User32.INSTANCE.CallWindowProc(previous, hwnd, Win32WindowBridge.WM_SIZING, new WPARAM(WMSZ_BOTTOMRIGHT),
                new LPARAM(Pointer.nativeValue(proposed.getPointer())));
    }

    static boolean covers(RECT outer, RECT work) {
        return outer.left <= work.left && outer.top <= work.top
                && outer.right >= work.right && outer.bottom >= work.bottom;
    }

    private HMONITOR monitor() {
        return User32.INSTANCE.MonitorFromWindow(hwnd, WinUser.MONITOR_DEFAULTTONEAREST);
    }

    MONITORINFO current() {
        return monitorInfo(monitor());
    }

    static MONITORINFO forRect(RECT rect) {
        return monitorInfo(User32.INSTANCE.MonitorFromRect(rect, WinUser.MONITOR_DEFAULTTONEAREST));
    }

    private static MONITORINFO monitorInfo(HMONITOR monitor) {
        if (monitor == null) return null;
        MONITORINFO info = new MONITORINFO();
        info.cbSize = info.size();
        return User32.INSTANCE.GetMonitorInfo(monitor, info).booleanValue() ? info : null;
    }

    /** WINDOWPOS 的两个句柄宽度取决于进程位数。 */
    @Structure.FieldOrder({"hwnd", "after", "x", "y", "cx", "cy", "flags"})
    public static final class WindowPos extends Structure {
        public HWND hwnd;
        public HWND after;
        public int x, y, cx, cy, flags;

        WindowPos() {}

        WindowPos(Pointer pointer) {
            super(pointer);
            read();
        }

        RECT bounds() {
            RECT rect = new RECT();
            rect.left = x;
            rect.top = y;
            rect.right = x + cx;
            rect.bottom = y + cy;
            return rect;
        }

        void setBounds(RECT rect) {
            x = rect.left;
            y = rect.top;
            cx = rect.right - x;
            cy = rect.bottom - y;
            write();
        }
    }
}
