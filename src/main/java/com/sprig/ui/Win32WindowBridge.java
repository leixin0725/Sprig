package com.sprig.ui;

import com.sprig.domain.AppTheme;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef.HWND;
import com.sun.jna.platform.win32.WinDef.LPARAM;
import com.sun.jna.platform.win32.WinDef.LRESULT;
import com.sun.jna.platform.win32.WinDef.POINT;
import com.sun.jna.platform.win32.WinDef.RECT;
import com.sun.jna.platform.win32.WinDef.WPARAM;
import com.sun.jna.platform.win32.WinUser;
import com.sun.jna.platform.win32.WinUser.MONITORINFO;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;
import com.sun.jna.win32.W32APIOptions;
import javafx.application.Platform;
import javafx.geometry.Bounds;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.Control;
import javafx.scene.control.Label;
import javafx.scene.layout.Region;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.stage.WindowEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Windows 原生窗口桥接：为自定义顶栏提供 DWM 圆角、深浅边框、Aero Snap 与 Snap Layouts 支持。
 * 仅在 Windows 平台启用，非 Windows 或无法取得句柄时由调用方回退纯 JavaFX 实现。
 */
final class Win32WindowBridge {
    private static final Logger LOG = LoggerFactory.getLogger(Win32WindowBridge.class);

    static final int HTCLIENT = 1;
    static final int HTCAPTION = 2;
    static final int HTMAXBUTTON = 9;
    static final int HTLEFT = 10;
    static final int HTRIGHT = 11;
    static final int HTTOP = 12;
    static final int HTTOPLEFT = 13;
    static final int HTTOPRIGHT = 14;
    static final int HTBOTTOM = 15;
    static final int HTBOTTOMLEFT = 16;
    static final int HTBOTTOMRIGHT = 17;

    private static final int WM_SIZE = 0x0005;
    private static final int WM_ACTIVATE = 0x0006;
    private static final int WM_SHOWWINDOW = 0x0018;
    static final int WM_WINDOWPOSCHANGING = 0x0046;
    private static final int WM_CAPTURECHANGED = 0x0215;
    private static final int WM_ENTERSIZEMOVE = 0x0231;
    private static final int WM_EXITSIZEMOVE = 0x0232;
    static final int WM_SIZING = 0x0214;
    private static final int WM_MOVING = 0x0216;
    private static final int WM_GETMINMAXINFO = 0x0024;
    private static final int WM_NCDESTROY = 0x0082;
    private static final int WM_NCCALCSIZE = 0x0083;
    private static final int WM_NCHITTEST = 0x0084;
    private static final int WM_NCMOUSEMOVE = 0x00A0;
    private static final int WM_NCLBUTTONDOWN = 0x00A1;
    private static final int WM_NCLBUTTONUP = 0x00A2;
    private static final int WM_NCMOUSELEAVE = 0x02A2;

    private static final int DWMWA_USE_IMMERSIVE_DARK_MODE = 20;
    private static final int DWMWA_WINDOW_CORNER_PREFERENCE = 33;
    private static final int DWMWCP_ROUND = 2;

    private static final int TME_LEAVE = 0x00000002;
    private static final int TME_NONCLIENT = 0x00000010;
    private static final int HOVER_DEFAULT = 0xFFFFFFFF;
    private static final double RESIZE_BORDER_DIP = 6.0;

    private static final Map<Window, HWND> HANDLES = new WeakHashMap<>();
    private static final Map<HWND, SubclassSession> SESSIONS = new ConcurrentHashMap<>();

    private Win32WindowBridge() {}

    static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    static boolean isAttached(Window window) {
        HWND hwnd = window == null ? null : HANDLES.get(window);
        return hwnd != null && SESSIONS.containsKey(hwnd);
    }

    /** 为无边框主窗口安装原生边框样式、DWM 圆角与消息钩子；窗口未显示时自动延迟至显示后挂载。 */
    static boolean install(Stage stage, Region topBar, Button maximizeButton, Runnable onToggleMaximize,
                           Supplier<AppTheme> themeSupplier, Runnable onFallback, WindowSize size) {
        if (!isWindows() || stage == null || topBar == null || maximizeButton == null) {
            return false;
        }
        Runnable attachAction = () -> {
            if (!attach(stage, topBar, maximizeButton, onToggleMaximize, themeSupplier, size) && onFallback != null) {
                onFallback.run();
            }
        };
        if (stage.isShowing()) {
            return attach(stage, topBar, maximizeButton, onToggleMaximize, themeSupplier, size);
        }
        stage.addEventHandler(WindowEvent.WINDOW_SHOWN, event -> attachAction.run());
        return true;
    }

    /** 为任意 JavaFX Window（主窗口或原生弹窗）同步 DWM 圆角与深浅色边框。 */
    static void applyWindowTheme(Window window, AppTheme theme) {
        if (!isWindows() || window == null || !window.isShowing()) {
            return;
        }
        try {
            HWND hwnd = resolveHwnd(window);
            if (hwnd == null) return;
            applyDwmCornerAndTheme(hwnd, theme);
        } catch (Throwable error) {
            LOG.debug("同步 DWM 窗口主题属性失败", error);
        }
    }

    private static boolean attach(Stage stage, Region topBar, Button maximizeButton, Runnable onToggleMaximize,
                                  Supplier<AppTheme> themeSupplier, WindowSize size) {
        try {
            HWND hwnd = resolveHwnd(stage);
            if (hwnd == null) return false;
            upgradeWindowStyle(hwnd);
            AppTheme theme = themeSupplier == null ? AppTheme.LIGHT : themeSupplier.get();
            applyDwmCornerAndTheme(hwnd, theme);
            extendShadowFrame(hwnd);
            new SubclassSession(stage, hwnd, topBar, maximizeButton, onToggleMaximize, size).install();
            return true;
        } catch (Throwable error) {
            LOG.warn("挂载 Win32 原生窗口桥接失败，回退 JavaFX 窗口行为", error);
            return false;
        }
    }

    private static void upgradeWindowStyle(HWND hwnd) {
        long style = User32.INSTANCE.GetWindowLongPtr(hwnd, WinUser.GWL_STYLE).longValue();
        long updated = (style & ~((long) WinUser.WS_POPUP))
                | WinUser.WS_CAPTION
                | WinUser.WS_THICKFRAME
                | WinUser.WS_MINIMIZEBOX
                | WinUser.WS_MAXIMIZEBOX
                | WinUser.WS_SYSMENU;
        User32Ex.INSTANCE.SetWindowLongPtr(hwnd, WinUser.GWL_STYLE, Pointer.createConstant(updated));
        User32.INSTANCE.SetWindowPos(hwnd, null, 0, 0, 0, 0,
                WinUser.SWP_NOMOVE | WinUser.SWP_NOSIZE | WinUser.SWP_NOZORDER
                        | WinUser.SWP_FRAMECHANGED | WinUser.SWP_NOACTIVATE);
    }

    private static void applyDwmCornerAndTheme(HWND hwnd, AppTheme theme) {
        Dwmapi.INSTANCE.DwmSetWindowAttribute(
                hwnd, DWMWA_WINDOW_CORNER_PREFERENCE, new IntByReference(DWMWCP_ROUND), Integer.BYTES);
        int dark = theme == AppTheme.DARK ? 1 : 0;
        Dwmapi.INSTANCE.DwmSetWindowAttribute(
                hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE, new IntByReference(dark), Integer.BYTES);
    }

    private static void extendShadowFrame(HWND hwnd) {
        Margins margins = new Margins(0, 0, 1, 0);
        Dwmapi.INSTANCE.DwmExtendFrameIntoClientArea(hwnd, margins);
    }

    private static HWND resolveHwnd(Window window) {
        HWND cached = HANDLES.get(window);
        if (cached != null) return cached;
        if (!(window instanceof Stage stage)) {
            return findWindowByTitleToken(window);
        }
        String original = stage.getTitle();
        String token = "__sprig_hwnd_" + UUID.randomUUID() + "__";
        try {
            stage.setTitle(token);
            HWND found = findCurrentProcessWindow(token);
            if (found != null) HANDLES.put(window, found);
            return found;
        } finally {
            stage.setTitle(original == null ? "" : original);
        }
    }

    private static HWND findWindowByTitleToken(Window window) {
        if (window instanceof javafx.stage.PopupWindow) return null;
        // 非 Stage 窗口仅按已打开的当前进程顶层窗口兜底（Dialog 默认会创建 Stage）。
        return findCurrentProcessWindow(null);
    }

    private static HWND findCurrentProcessWindow(String exactTitle) {
        int currentPid = Kernel32.INSTANCE.GetCurrentProcessId();
        AtomicReference<HWND> match = new AtomicReference<>();
        User32.INSTANCE.EnumWindows((hwnd, data) -> {
            IntByReference pid = new IntByReference();
            User32.INSTANCE.GetWindowThreadProcessId(hwnd, pid);
            if (pid.getValue() != currentPid) return true;
            if (exactTitle == null) {
                match.compareAndSet(null, hwnd);
                return false;
            }
            int length = User32.INSTANCE.GetWindowTextLength(hwnd);
            if (length <= 0) return true;
            char[] buffer = new char[length + 1];
            User32.INSTANCE.GetWindowText(hwnd, buffer, buffer.length);
            if (exactTitle.equals(Native.toString(buffer))) {
                match.set(hwnd);
                return false;
            }
            return true;
        }, null);
        return match.get();
    }

    /** 单次几何命中判定所需参数，保持纯值计算以便单元测试。 */
    record PixelRect(int left, int top, int right, int bottom) {
        boolean contains(int x, int y) {
            return x >= left && x < right && y >= top && y < bottom;
        }
    }

    /** 依据窗口与顶栏控件像素矩形计算 WM_NCHITTEST 返回值。 */
    static int computeHitTest(int screenX, int screenY, PixelRect windowRect, boolean maximized,
                              boolean resizable, int resizeBorderPx, PixelRect topBarRect,
                              PixelRect maximizeButtonRect, List<PixelRect> interactiveRects) {
        if (!maximized && resizable && windowRect.contains(screenX, screenY)) {
            int edge = computeBorderHit(screenX, screenY, windowRect, resizeBorderPx);
            if (edge != HTCLIENT) return edge;
        }
        if (maximizeButtonRect != null && maximizeButtonRect.contains(screenX, screenY)) {
            return HTMAXBUTTON;
        }
        if (topBarRect != null && topBarRect.contains(screenX, screenY)) {
            for (PixelRect interactive : interactiveRects) {
                if (interactive.contains(screenX, screenY)) return HTCLIENT;
            }
            return HTCAPTION;
        }
        return HTCLIENT;
    }

    private static int computeBorderHit(int x, int y, PixelRect rect, int border) {
        boolean left = x < rect.left() + border;
        boolean right = x >= rect.right() - border;
        boolean top = y < rect.top() + border;
        boolean bottom = y >= rect.bottom() - border;
        if (top && left) return HTTOPLEFT;
        if (top && right) return HTTOPRIGHT;
        if (bottom && left) return HTBOTTOMLEFT;
        if (bottom && right) return HTBOTTOMRIGHT;
        if (left) return HTLEFT;
        if (right) return HTRIGHT;
        if (top) return HTTOP;
        if (bottom) return HTBOTTOM;
        return HTCLIENT;
    }

    static PixelRect toPhysicalRect(Bounds sceneBounds, int clientOriginX, int clientOriginY,
                                    double scaleX, double scaleY) {
        if (sceneBounds == null) return null;
        int left = clientOriginX + (int) Math.floor(sceneBounds.getMinX() * scaleX);
        int top = clientOriginY + (int) Math.floor(sceneBounds.getMinY() * scaleY);
        int right = clientOriginX + (int) Math.ceil(sceneBounds.getMaxX() * scaleX);
        int bottom = clientOriginY + (int) Math.ceil(sceneBounds.getMaxY() * scaleY);
        return new PixelRect(left, top, right, bottom);
    }

    /** 持有强引用回调以防 GC 回收，并负责在窗口销毁时恢复原 WndProc。 */
    private static final class SubclassSession implements WinUser.WindowProc {
        private final Win32WindowPlacement placement;
        private final Stage stage;
        private final HWND hwnd;
        private final Region topBar;
        private final Button maximizeButton;
        private final Runnable onToggleMaximize;
        private Pointer oldWndProc;
        private boolean maxHovered;
        private boolean maxPressed;

        SubclassSession(Stage stage, HWND hwnd, Region topBar, Button maximizeButton, Runnable onToggleMaximize, WindowSize size) {
            placement = new Win32WindowPlacement(hwnd, size);
            this.stage = stage;
            this.hwnd = hwnd;
            this.topBar = topBar;
            this.maximizeButton = maximizeButton;
            this.onToggleMaximize = onToggleMaximize;
        }

        void install() {
            SESSIONS.put(hwnd, this);
            oldWndProc = User32Ex.INSTANCE.SetWindowLongPtr(hwnd, WinUser.GWL_WNDPROC, this);
        }

        @Override
        public LRESULT callback(HWND hWnd, int uMsg, WPARAM wParam, LPARAM lParam) {
            switch (uMsg) {
                case WM_ENTERSIZEMOVE -> placement.begin();
                case WM_MOVING -> placement.moving();
                case WM_SIZING -> placement.sizing();
                case WM_EXITSIZEMOVE -> placement.end();
                case WM_SIZE -> placement.syncScreenBeforeResize(oldWndProc, stage.getOutputScaleX());
                case WM_WINDOWPOSCHANGING -> placement.preparePosition(oldWndProc, lParam);
                case WM_ACTIVATE -> {
                    if ((wParam.longValue() & 0xFFFF) == 0) clearTransientState();
                }
                case WM_CAPTURECHANGED, WM_SHOWWINDOW -> clearTransientState();
            }
            return switch (uMsg) {
                case WM_NCCALCSIZE -> handleNcCalcSize(hWnd, wParam, lParam);
                case WM_GETMINMAXINFO -> handleGetMinMaxInfo(hWnd, wParam, lParam);
                case WM_NCHITTEST -> handleNcHitTest(hWnd, lParam);
                case WM_NCMOUSEMOVE -> handleNcMouseMove(hWnd, wParam, lParam);
                case WM_NCMOUSELEAVE -> handleNcMouseLeave(hWnd, wParam, lParam);
                case WM_NCLBUTTONDOWN -> handleNcLeftButtonDown(hWnd, wParam, lParam);
                case WM_NCLBUTTONUP -> handleNcLeftButtonUp(hWnd, wParam, lParam);
                case WM_NCDESTROY -> handleDestroy(hWnd, uMsg, wParam, lParam);
                default -> User32.INSTANCE.CallWindowProc(oldWndProc, hWnd, uMsg, wParam, lParam);
            };
        }

        private LRESULT handleNcCalcSize(HWND hWnd, WPARAM wParam, LPARAM lParam) {
            if (wParam.longValue() == 0) {
                return User32.INSTANCE.CallWindowProc(oldWndProc, hWnd, WM_NCCALCSIZE, wParam, lParam);
            }
            if (User32Ex.INSTANCE.IsZoomed(hWnd)) {
                Pointer rectPtr = new Pointer(lParam.longValue());
                RECT proposed = new RECT();
                proposed.left = rectPtr.getInt(0);
                proposed.top = rectPtr.getInt(4);
                proposed.right = rectPtr.getInt(8);
                proposed.bottom = rectPtr.getInt(12);
                MONITORINFO monitor = Win32WindowPlacement.forRect(proposed);
                if (monitor != null) {
                    rectPtr.setInt(0, monitor.rcWork.left);
                    rectPtr.setInt(4, monitor.rcWork.top);
                    rectPtr.setInt(8, monitor.rcWork.right);
                    rectPtr.setInt(12, monitor.rcWork.bottom);
                }
            }
            return new LRESULT(0);
        }

        private LRESULT handleGetMinMaxInfo(HWND hWnd, WPARAM wParam, LPARAM lParam) {
            LRESULT result = User32.INSTANCE.CallWindowProc(oldWndProc, hWnd, WM_GETMINMAXINFO, wParam, lParam);
            MONITORINFO monitor = placement.current();
            if (monitor != null && lParam.longValue() != 0) {
                MinMaxInfo info = new MinMaxInfo(new Pointer(lParam.longValue()));
                info.ptMaxPosition.x = monitor.rcWork.left - monitor.rcMonitor.left;
                info.ptMaxPosition.y = monitor.rcWork.top - monitor.rcMonitor.top;
                info.ptMaxSize.x = monitor.rcWork.right - monitor.rcWork.left;
                info.ptMaxSize.y = monitor.rcWork.bottom - monitor.rcWork.top;
                double scale = dpiScale(hWnd);
                info.ptMinTrackSize.x = Math.max(info.ptMinTrackSize.x, (int) Math.round(stage.getMinWidth() * scale));
                info.ptMinTrackSize.y = Math.max(info.ptMinTrackSize.y, (int) Math.round(stage.getMinHeight() * scale));
                info.write();
            }
            return result;
        }

        private LRESULT handleNcHitTest(HWND hWnd, LPARAM lParam) {
            // 带符号 16 位解包以兼容主屏左/上方的负坐标多屏布局。
            int screenX = (short) (lParam.longValue() & 0xFFFF);
            int screenY = (short) ((lParam.longValue() >> 16) & 0xFFFF);
            RECT winRect = new RECT();
            if (!User32.INSTANCE.GetWindowRect(hWnd, winRect)) {
                return new LRESULT(HTCLIENT);
            }
            POINT origin = new POINT(0, 0);
            User32Ex.INSTANCE.ClientToScreen(hWnd, origin);
            double scale = dpiScale(hWnd);
            int borderPx = Math.max(4, (int) Math.round(RESIZE_BORDER_DIP * scale));
            PixelRect windowPx = new PixelRect(winRect.left, winRect.top, winRect.right, winRect.bottom);
            PixelRect topBarPx = nodePixelRect(topBar, origin, scale);
            PixelRect maxBtnPx = maximizeButton.isVisible() && maximizeButton.isManaged()
                    ? nodePixelRect(maximizeButton, origin, scale) : null;
            List<PixelRect> interactive = collectInteractiveRects(origin, scale);
            int hit = computeHitTest(screenX, screenY, windowPx, User32Ex.INSTANCE.IsZoomed(hWnd),
                    stage.isResizable(), borderPx, topBarPx, maxBtnPx, interactive);
            return new LRESULT(hit);
        }

        private LRESULT handleNcMouseMove(HWND hWnd, WPARAM wParam, LPARAM lParam) {
            if (wParam.intValue() == HTMAXBUTTON) {
                TrackMouseEvent track = new TrackMouseEvent(hWnd);
                User32Ex.INSTANCE.TrackMouseEvent(track);
                updateMaxButtonClasses(true, maxPressed);
                return new LRESULT(0);
            }
            updateMaxButtonClasses(false, false);
            return User32.INSTANCE.CallWindowProc(oldWndProc, hWnd, WM_NCMOUSEMOVE, wParam, lParam);
        }

        private LRESULT handleNcMouseLeave(HWND hWnd, WPARAM wParam, LPARAM lParam) {
            updateMaxButtonClasses(false, false);
            return User32.INSTANCE.CallWindowProc(oldWndProc, hWnd, WM_NCMOUSELEAVE, wParam, lParam);
        }

        private LRESULT handleNcLeftButtonDown(HWND hWnd, WPARAM wParam, LPARAM lParam) {
            if (wParam.intValue() == HTMAXBUTTON) {
                updateMaxButtonClasses(true, true);
                return new LRESULT(0);
            }
            return User32.INSTANCE.CallWindowProc(oldWndProc, hWnd, WM_NCLBUTTONDOWN, wParam, lParam);
        }

        private LRESULT handleNcLeftButtonUp(HWND hWnd, WPARAM wParam, LPARAM lParam) {
            if (wParam.intValue() == HTMAXBUTTON) {
                boolean shouldToggle = maxPressed;
                updateMaxButtonClasses(true, false);
                if (shouldToggle) Platform.runLater(onToggleMaximize);
                return new LRESULT(0);
            }
            updateMaxButtonClasses(false, false);
            return User32.INSTANCE.CallWindowProc(oldWndProc, hWnd, WM_NCLBUTTONUP, wParam, lParam);
        }

        private LRESULT handleDestroy(HWND hWnd, int uMsg, WPARAM wParam, LPARAM lParam) {
            placement.close();
            SESSIONS.remove(hWnd);
            HANDLES.remove(stage);
            Pointer previous = oldWndProc;
            if (previous != null) {
                User32Ex.INSTANCE.SetWindowLongPtr(hWnd, WinUser.GWL_WNDPROC, previous);
                oldWndProc = null;
            }
            return previous == null ? new LRESULT(0)
                    : User32.INSTANCE.CallWindowProc(previous, hWnd, uMsg, wParam, lParam);
        }

        private void clearTransientState() {
            updateMaxButtonClasses(false, false);
            Platform.runLater(BubbleTooltip::hideAll);
        }

        private void updateMaxButtonClasses(boolean hovered, boolean pressed) {
            if (maxHovered == hovered && maxPressed == pressed) return;
            maxHovered = hovered;
            maxPressed = pressed;
            Platform.runLater(() -> {
                toggleClass(maximizeButton, "nc-hover", hovered);
                toggleClass(maximizeButton, "nc-pressed", pressed);
                BubbleTooltip.setExternalHover(maximizeButton, hovered && !pressed);
            });
        }

        private static void toggleClass(Node node, String styleClass, boolean active) {
            var classes = node.getStyleClass();
            if (active && !classes.contains(styleClass)) classes.add(styleClass);
            else if (!active) classes.remove(styleClass);
        }

        private double dpiScale(HWND hWnd) {
            int dpi = User32Ex.INSTANCE.GetDpiForWindow(hWnd);
            return dpi > 0 ? dpi / 96.0 : stage.getOutputScaleX();
        }

        private List<PixelRect> collectInteractiveRects(POINT origin, double scale) {
            List<PixelRect> rects = new ArrayList<>();
            collectInteractiveChildren(topBar, origin, scale, rects);
            return rects;
        }

        private void collectInteractiveChildren(Parent parent, POINT origin, double scale, List<PixelRect> target) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                if (!child.isVisible() || !child.isManaged() || child == maximizeButton) continue;
                if (child instanceof Control && !(child instanceof Label)) {
                    PixelRect box = nodePixelRect(child, origin, scale);
                    if (box != null) target.add(box);
                } else if (child instanceof Parent nested) {
                    collectInteractiveChildren(nested, origin, scale, target);
                }
            }
        }

        private static PixelRect nodePixelRect(Node node, POINT origin, double scale) {
            if (node.getScene() == null) return null;
            Bounds bounds = node.localToScene(node.getBoundsInLocal());
            return toPhysicalRect(bounds, origin.x, origin.y, scale, scale);
        }

    }

    /** 补全 jna-platform User32 缺失的 DPI 与非客户区追踪函数签名。 */
    interface User32Ex extends User32 {
        User32Ex INSTANCE = Native.load("user32", User32Ex.class, W32APIOptions.DEFAULT_OPTIONS);

        Pointer SetWindowLongPtr(HWND hWnd, int nIndex, WinUser.WindowProc dwNewLong);
        boolean ClientToScreen(HWND hWnd, POINT lpPoint);
        boolean IsIconic(HWND hWnd);
        boolean IsWindowArranged(HWND hWnd);
        boolean IsZoomed(HWND hWnd);
        int GetDpiForWindow(HWND hWnd);
        boolean TrackMouseEvent(TrackMouseEvent lpEventTrack);
    }

    /** Windows DWM 桌面窗口管理器属性接口。 */
    private interface Dwmapi extends StdCallLibrary {
        Dwmapi INSTANCE = Native.load("dwmapi", Dwmapi.class, W32APIOptions.DEFAULT_OPTIONS);

        int DwmSetWindowAttribute(HWND hwnd, int dwAttribute, IntByReference pvAttribute, int cbAttribute);
        int DwmExtendFrameIntoClientArea(HWND hwnd, Margins pMarInset);
    }

    @Structure.FieldOrder({"cxLeftWidth", "cxRightWidth", "cyTopHeight", "cyBottomHeight"})
    public static final class Margins extends Structure {
        public int cxLeftWidth;
        public int cxRightWidth;
        public int cyTopHeight;
        public int cyBottomHeight;

        public Margins(int left, int right, int top, int bottom) {
            this.cxLeftWidth = left;
            this.cxRightWidth = right;
            this.cyTopHeight = top;
            this.cyBottomHeight = bottom;
        }
    }

    @Structure.FieldOrder({"cbSize", "dwFlags", "hwndTrack", "dwHoverTime"})
    public static final class TrackMouseEvent extends Structure {
        public int cbSize;
        public int dwFlags;
        public HWND hwndTrack;
        public int dwHoverTime;

        public TrackMouseEvent(HWND hwnd) {
            this.cbSize = size();
            this.dwFlags = TME_LEAVE | TME_NONCLIENT;
            this.hwndTrack = hwnd;
            this.dwHoverTime = HOVER_DEFAULT;
        }
    }

    @Structure.FieldOrder({"ptReserved", "ptMaxSize", "ptMaxPosition", "ptMinTrackSize", "ptMaxTrackSize"})
    public static final class MinMaxInfo extends Structure {
        public POINT ptReserved = new POINT();
        public POINT ptMaxSize = new POINT();
        public POINT ptMaxPosition = new POINT();
        public POINT ptMinTrackSize = new POINT();
        public POINT ptMaxTrackSize = new POINT();

        public MinMaxInfo(Pointer p) {
            super(p);
            read();
        }
    }
}
