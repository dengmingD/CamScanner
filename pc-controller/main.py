"""PocketScan PC 控制器（PySide6）。

在 PC 上实时查看并操作手机上的 PocketScan（com.example.pocketscan）。

两种预览模式：
- scrcpy（默认）：手机端 H.264 硬件编码，实测 ~30fps、延迟 30-70ms，
  鼠标/键盘直接控制手机（scrcpy 原生输入），低延迟首选。
- screencap（备选）：ADB 抓帧轮询，实测仅 2.8fps，仅用于 scrcpy 不可用时。

手机 App 无需改动、无需内嵌控制接口。
运行：python main.py [序列号]
"""

from __future__ import annotations

import ctypes
import os
import subprocess
import sys
import time
from ctypes import wintypes
from datetime import datetime
from pathlib import Path

from PySide6.QtCore import (
    Qt, QObject, QThread, Signal, Slot, QTimer, QRectF, QPoint, QPointF,
)
from PySide6.QtGui import (
    QImage, QPixmap, QPainter, QColor, QPen, QFont, QShortcut, QKeySequence,
)
from PySide6.QtWidgets import (
    QApplication, QMainWindow, QWidget, QLabel, QPushButton, QComboBox,
    QVBoxLayout, QHBoxLayout, QGroupBox, QSplitter, QTextEdit,
    QFileDialog, QMessageBox, QStatusBar, QSizePolicy,
)

from adb_client import AdbClient, AdbError, find_scrcpy

SCRCPY_WINDOW_TITLE = "POCKETSCAN_PC_EMBED"

# Win32 键盘钩子（Esc / F11 切换专注模式）
VK_ESCAPE = 0x1B
VK_F11 = 0x7A
WM_KEYDOWN = 0x0100
WM_SYSKEYDOWN = 0x0104
WH_KEYBOARD_LL = 13
WH_MOUSE_LL = 14


class KBDLLHOOKSTRUCT(ctypes.Structure):
    _fields_ = [
        ("vkCode", wintypes.DWORD),
        ("scanCode", wintypes.DWORD),
        ("flags", wintypes.DWORD),
        ("time", wintypes.DWORD),
        ("dwExtraInfo", ctypes.c_size_t),
    ]


class FocusHotkeys(QObject):
    """用 Win32 低级键盘钩子捕获 Esc / F11。

    scrcpy 窗口属于另一个进程，点过预览后键盘焦点会在它身上，
    QShortcut 收不到按键。这个钩子只在控制器（或它启动的 scrcpy 进程）
    处于前台时才吞掉 Esc/F11，不影响其它窗口。
    """

    activated = Signal(str)

    def __init__(self, is_active):
        super().__init__()
        self._is_active = is_active
        self._hook = None
        self._proc_ref = None
        self.installed = False

    def install(self) -> None:
        u = ctypes.windll.user32
        hook_proc = ctypes.WINFUNCTYPE(
            ctypes.c_ssize_t, ctypes.c_int, ctypes.c_void_p, ctypes.c_void_p)
        u.SetWindowsHookExW.argtypes = [
            ctypes.c_int, hook_proc, ctypes.c_void_p, wintypes.DWORD]
        u.SetWindowsHookExW.restype = ctypes.c_void_p
        u.CallNextHookEx.argtypes = [
            ctypes.c_void_p, ctypes.c_int, ctypes.c_void_p, ctypes.c_void_p]
        u.CallNextHookEx.restype = ctypes.c_ssize_t
        u.UnhookWindowsHookEx.argtypes = [ctypes.c_void_p]
        u.UnhookWindowsHookEx.restype = wintypes.BOOL

        def proc(nCode, wParam, lParam):
            try:
                if nCode >= 0 and wParam in (WM_KEYDOWN, WM_SYSKEYDOWN):
                    kb = ctypes.cast(lParam, ctypes.POINTER(KBDLLHOOKSTRUCT)).contents
                    if kb.vkCode in (VK_ESCAPE, VK_F11) and self._is_active():
                        if QApplication.activeModalWidget() is None:
                            self.activated.emit(
                                "esc" if kb.vkCode == VK_ESCAPE else "f11")
                            return 1  # 不再转发给手机或其它窗口
            except Exception:
                pass
            return u.CallNextHookEx(self._hook, nCode, wParam, lParam)

        self._proc_ref = hook_proc(proc)  # 必须保持引用，否则回调会被回收
        self._hook = u.SetWindowsHookExW(WH_KEYBOARD_LL, self._proc_ref, None, 0)
        self.installed = bool(self._hook)

    def uninstall(self) -> None:
        if self._hook:
            ctypes.windll.user32.UnhookWindowsHookEx(self._hook)
            self._hook = None


# Win32 鼠标钩子（Ctrl+滚轮缩放 / 放大后左键拖拽平移）
WM_MOUSEMOVE = 0x0200
WM_LBUTTONDOWN = 0x0201
WM_LBUTTONUP = 0x0202
WM_MOUSEWHEEL = 0x020A
VK_CONTROL = 0x11
MOUSEEVENTF_MOVE = 0x0001
MOUSEEVENTF_LEFTDOWN = 0x0002
MOUSEEVENTF_LEFTUP = 0x0004


class MSLLHOOKSTRUCT(ctypes.Structure):
    _fields_ = [
        ("pt", wintypes.POINT),
        ("mouseData", wintypes.DWORD),
        ("flags", wintypes.DWORD),
        ("time", wintypes.DWORD),
        ("dwExtraInfo", ctypes.c_size_t),
    ]


class MouseHooks(QObject):
    """捕获预览区上的 Ctrl+滚轮和拖拽。

    scrcpy 嵌入窗口属于另一个进程，Qt 收不到它的鼠标事件；这里只在
    控制器前台、且指针位于预览区时拦截，其它窗口完全不受影响。
    """

    wheel = Signal(int, int, int)       # wheel_delta, screen_x, screen_y
    pan_start = Signal(int, int)
    pan_move = Signal(int, int)
    pan_end = Signal()

    def __init__(self, is_target, can_pan):
        super().__init__()
        self._is_target = is_target
        self._can_pan = can_pan
        self._panning = False
        self._synthetic = False  # 合成捏合手势时跳过自己的钩子
        self._hook = None
        self._proc_ref = None
        self.installed = False

    def install(self) -> None:
        u = ctypes.windll.user32
        hook_proc = ctypes.WINFUNCTYPE(
            ctypes.c_ssize_t, ctypes.c_int, ctypes.c_void_p, ctypes.c_void_p)
        u.SetWindowsHookExW.argtypes = [
            ctypes.c_int, hook_proc, ctypes.c_void_p, wintypes.DWORD]
        u.SetWindowsHookExW.restype = ctypes.c_void_p
        u.CallNextHookEx.argtypes = [
            ctypes.c_void_p, ctypes.c_int, ctypes.c_void_p, ctypes.c_void_p]
        u.CallNextHookEx.restype = ctypes.c_ssize_t
        u.UnhookWindowsHookEx.argtypes = [ctypes.c_void_p]
        u.UnhookWindowsHookEx.restype = wintypes.BOOL
        # GetKeyState 只看当前线程队列；scrcpy 子窗口抢焦点时拿不到 Ctrl，
        # 必须用 GetAsyncKeyState 读硬件状态。
        u.GetAsyncKeyState.argtypes = [ctypes.c_int]
        u.GetAsyncKeyState.restype = ctypes.c_short

        def proc(nCode, wParam, lParam):
            try:
                if nCode >= 0 and not self._synthetic:
                    ms = ctypes.cast(lParam, ctypes.POINTER(MSLLHOOKSTRUCT)).contents
                    x, y = ms.pt.x, ms.pt.y
                    if wParam == WM_MOUSEWHEEL:
                        ctrl = bool(u.GetAsyncKeyState(VK_CONTROL) & 0x8000)
                        if ctrl and self._is_target(x, y):
                            delta = ctypes.c_short((ms.mouseData >> 16) & 0xFFFF).value
                            self.wheel.emit(delta, x, y)
                            return 1
                    elif self._panning:
                        if wParam == WM_MOUSEMOVE:
                            self.pan_move.emit(x, y)
                            return 1
                        if wParam == WM_LBUTTONUP:
                            self._panning = False
                            self.pan_end.emit()
                            return 1
                    elif wParam == WM_LBUTTONDOWN and self._can_pan() and self._is_target(x, y):
                        # Ctrl+左键拖动交给 scrcpy 的原生捏合手势，不能被平移逻辑吞掉
                        ctrl = bool(u.GetAsyncKeyState(VK_CONTROL) & 0x8000)
                        if not ctrl:
                            self._panning = True
                            self.pan_start.emit(x, y)
                            return 1
            except Exception:
                pass
            return u.CallNextHookEx(self._hook, nCode, wParam, lParam)

        self._proc_ref = hook_proc(proc)
        self._hook = u.SetWindowsHookExW(WH_MOUSE_LL, self._proc_ref, None, 0)
        self.installed = bool(self._hook)

    def uninstall(self) -> None:
        if self._hook:
            ctypes.windll.user32.UnhookWindowsHookEx(self._hook)
            self._hook = None


# ---------------- scrcpy 嵌入控件 ----------------
class ScrcpyEmbed(QWidget):
    """把 scrcpy 的 SDL 窗口真正嵌入本控件（单窗口）。

    关键：scrcpy 窗口默认是 WS_POPUP 顶层窗口，直接 SetParent 会被 Windows
    还原成顶层。必须先清掉 WS_POPUP/WS_CAPTION/WS_THICKFRAME、加上 WS_CHILD，
    再 SetParent 到本控件的原生句柄上，才能稳定成为子窗口。
    """

    started = Signal(str)
    stopped = Signal()

    GWL_STYLE = -16
    WS_CHILD = 0x40000000
    WS_POPUP = 0x80000000
    WS_CAPTION = 0x00C00000
    WS_THICKFRAME = 0x00040000

    def __init__(self, serial: str, fps: int, target_h: int = 0, parent=None):
        super().__init__(parent)
        self.serial = serial
        self.fps = fps
        # 专注模式指定目标物理高度（scrcpy client ≈ 请求值×2/3）；
        # 0 表示按 widget 高度自动算。
        self.target_h = target_h
        # PC 端预览缩放/平移（逻辑像素），用于 Ctrl+滚轮放大和拖拽查看
        self.zoom = 1.0
        self.pan = QPointF(0, 0)
        self.proc: subprocess.Popen | None = None
        self.hwnd = None
        self._poll = QTimer(self)
        self._poll.timeout.connect(self._attach)
        self._poll.setInterval(250)
        self._retries = 0
        self.setStyleSheet("background:#101014;")
        self.setSizePolicy(QSizePolicy.Expanding, QSizePolicy.Expanding)
        self.setAttribute(Qt.WA_NativeWindow, True)

        # 修正 ctypes 签名：窗口样式是 32 位无符号，默认 int 会溢出报错
        u = ctypes.windll.user32
        u.GetWindowLongW.argtypes = [ctypes.c_void_p, ctypes.c_int]
        u.GetWindowLongW.restype = ctypes.c_uint32
        u.SetWindowLongW.argtypes = [ctypes.c_void_p, ctypes.c_int, ctypes.c_uint32]
        u.SetWindowLongW.restype = ctypes.c_uint32

    def start(self) -> None:
        scrcpy = find_scrcpy()
        if not scrcpy:
            raise AdbError("未找到 scrcpy，请在 D:\\work\\apps\\scrcpy 安装 2.7 版")

        # scrcpy 按视频比例渲染，窗口多出的部分是黑边。
        # 用控件的「物理像素」尺寸（Qt 逻辑尺寸 × devicePixelRatio），否则 scrcpy
        # 的渲染缓冲会偏小、画面被缩小显示。本机 DPI 144% → ratio=1.5。
        ratio = self.devicePixelRatioF()
        # 固定竖屏，画面比例 1200/2670≈0.45。
        # 实测 scrcpy 在 DPI 144% 下把 --window-height 当逻辑像素，
        # client ≈ 请求值 × 2/3。
        h = self.target_h if self.target_h else int(max(400, self.height()) * ratio)
        w = int(h * (1200 / 2670))
        args = [
            scrcpy, "-s", self.serial,
            "--max-fps", str(self.fps),
            "-b", "4M",
            "--window-title", SCRCPY_WINDOW_TITLE,
            "--window-borderless",
            "--window-width", str(w),
            "--window-height", str(h),
        ]
        self.proc = subprocess.Popen(args, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        self._retries = 0
        self._poll.start()

    def _attach(self) -> None:
        self._retries += 1
        u = ctypes.windll.user32
        self.hwnd = u.FindWindowW(None, SCRCPY_WINDOW_TITLE)
        if not self.hwnd:
            if self._retries > 24:
                self._poll.stop()
                self.stopped.emit()
            return

        # 顶层窗口 -> 子窗口：先改样式，再 SetParent，顺序不能反
        style = u.GetWindowLongW(self.hwnd, self.GWL_STYLE)
        child_style = (
            (style & ~self.WS_POPUP & ~self.WS_CAPTION & ~self.WS_THICKFRAME)
            | self.WS_CHILD
        )
        u.SetWindowLongW(self.hwnd, self.GWL_STYLE, ctypes.c_uint32(child_style))
        u.SetParent(self.hwnd, int(self.winId()))
        u.ShowWindow(self.hwnd, 5)  # SW_SHOW
        self._poll.stop()
        if u.GetParent(self.hwnd) == int(self.winId()):
            self.started.emit("scrcpy 已嵌入主窗口（单窗口）")
        else:
            self.started.emit("scrcpy 已启动（嵌入可能未生效）")
        QTimer.singleShot(120, self._resize_child)
        QTimer.singleShot(600, self._resize_child)  # SDL  Completed 后再校一次尺寸

    def set_view(self, zoom: float, pan: QPointF) -> None:
        self.zoom = zoom
        self.pan = QPointF(pan)
        self._resize_child()

    def _resize_child(self) -> None:
        if not self.hwnd:
            return
        # 关键：Qt 的 width()/height() 是逻辑像素，但嵌入的 scrcpy 子窗口用物理像素
        # 坐标系（本机 DPI 144%，ratio=1.5）。必须乘 devicePixelRatio，否则窗口
        # 只有逻辑尺寸那么点物理像素，画面被缩小显示在 widget 左上角。
        ratio = self.devicePixelRatioF()
        phys_w = max(1, int(self.width() * ratio))
        phys_h = max(1, int(self.height() * ratio))
        w = max(1, int(phys_w * self.zoom))
        h = max(1, int(phys_h * self.zoom))
        max_x = (w - phys_w) / 2
        max_y = (h - phys_h) / 2
        px = max(-max_x, min(max_x, self.pan.x() * ratio))
        py = max(-max_y, min(max_y, self.pan.y() * ratio))
        x = int((phys_w - w) / 2 + px)
        y = int((phys_h - h) / 2 + py)
        ctypes.windll.user32.MoveWindow(self.hwnd, x, y, w, h, True)

    def resizeEvent(self, event) -> None:
        super().resizeEvent(event)
        if self.hwnd:
            self._resize_child()

    def stop(self) -> None:
        self._poll.stop()
        if self.proc and self.proc.poll() is None:
            self.proc.terminate()
            try:
                self.proc.wait(3)
            except subprocess.TimeoutExpired:
                self.proc.kill()
                self.proc.wait(2)
        # 不要 SetParent(hwnd, 0)：那会把窗口变回顶层，进程未死时就是一个
        # 游离的小窗口（专注模式双画面就是这么来的）。直接杀进程，窗口随之销毁。
        self.hwnd = None
        self.stopped.emit()


# ---------------- 抓帧备选模式 ----------------
class ScreenView(QLabel):
    tapped = Signal(int, int)
    doubleTapped = Signal(int, int)
    swiped = Signal(int, int, int, int, int)
    wheelRequest = Signal(int, QPointF)   # delta, 控件内坐标
    panDelta = Signal(QPointF)
    zoomDrag = Signal(float)              # Ctrl+拖动，screencap 模式下的捏合替代

    def __init__(self, parent=None):
        super().__init__(parent)
        self.setAlignment(Qt.AlignTop | Qt.AlignHCenter)
        self.setMinimumSize(320, 640)
        self.setSizePolicy(QSizePolicy.Expanding, QSizePolicy.Expanding)
        self.setStyleSheet("background:#101014; border:1px solid #333;")
        self.setText("scrcpy 模式下不显示此画面")
        self.device_w = 1200
        self.device_h = 2670
        self._img_w = 0
        self._img_h = 0
        self._shown: QImage | None = None
        self._display_rect = QRectF()
        self.zoom = 1.0
        self.pan = QPointF(0, 0)
        self._panning = False
        self._pan_last = None
        self._ctrl_zoom_y = None
        self._ctrl_zoom_start = 1.0
        self._press = None
        self._last = None
        self._line = None
        self._pending_tap = None
        self._tap_timer = QTimer(self)
        self._tap_timer.setSingleShot(True)
        self._tap_timer.timeout.connect(self._emit_pending_tap)

    def _emit_pending_tap(self) -> None:
        pos = self._pending_tap
        self._pending_tap = None
        if pos:
            self.tapped.emit(*pos)

    def set_view(self, zoom: float, pan: QPointF) -> None:
        self.zoom = zoom
        self.pan = QPointF(pan)
        self._refresh_pixmap()

    def set_image(self, image: QImage) -> None:
        self._shown = image
        self._img_w, self._img_h = image.width(), image.height()
        self._refresh_pixmap()

    def _refresh_pixmap(self) -> None:
        if self._shown is None:
            return
        base = self._base_rect()
        if not base.width() or not base.height():
            return
        w, h = base.width() * self.zoom, base.height() * self.zoom
        x = base.x() + (base.width() - w) / 2 + self.pan.x()
        y = base.y() + (base.height() - h) / 2 + self.pan.y()
        self._display_rect = QRectF(x, y, w, h)
        scaled = self._shown.scaled(
            max(1, int(w)), max(1, int(h)), Qt.IgnoreAspectRatio, Qt.SmoothTransformation)
        self.setPixmap(QPixmap.fromImage(scaled))

    def resizeEvent(self, event) -> None:
        super().resizeEvent(event)
        self._refresh_pixmap()

    def _base_rect(self) -> QRectF:
        if not self._img_w or not self._img_h:
            return QRectF()
        scale = min((self.width() - 4) / self._img_w, (self.height() - 4) / self._img_h)
        w, h = self._img_w * scale, self._img_h * scale
        return QRectF((self.width() - w) / 2, (self.height() - h) / 2, w, h)

    def _image_rect(self) -> QRectF:
        return self._display_rect if self._display_rect.width() else self._base_rect()

    def _to_device(self, pos) -> tuple[int, int]:
        r = self._image_rect()
        if not r.width() or not r.height():
            return 0, 0
        x = int((pos.x() - r.x()) / r.width() * self.device_w)
        y = int((pos.y() - r.y()) / r.height() * self.device_h)
        return max(0, min(self.device_w, x)), max(0, min(self.device_h, y))

    def wheelEvent(self, event) -> None:
        # Ctrl+滚轮统一由 MainWindow 的低级鼠标钩子处理（直接缩放 App 画面）
        super().wheelEvent(event)

    def mousePressEvent(self, event) -> None:
        if event.button() != Qt.LeftButton or self._shown is None:
            return
        if event.modifiers() & Qt.ControlModifier:
            # Ctrl+拖动：screencap 模式下的捏合替代（上拖放大、下拖缩小）
            self._ctrl_zoom_y = event.position().y()
            self._ctrl_zoom_start = self.zoom
            event.accept()
            return
        if self.zoom > 1.001:
            self._panning = True
            self._pan_last = event.position()
            event.accept()
            return
        self._press = self._to_device(event.position())
        self._last = self._press

    def mouseMoveEvent(self, event) -> None:
        if self._ctrl_zoom_y is not None:
            dy = self._ctrl_zoom_y - event.position().y()
            self.zoomDrag.emit(max(1.0, min(5.0, self._ctrl_zoom_start * (1 + dy / 250))))
            event.accept()
            return
        if self._panning:
            if self._pan_last is not None:
                d = event.position() - self._pan_last
                self.panDelta.emit(QPointF(d.x(), d.y()))
            self._pan_last = event.position()
            event.accept()
            return
        if self._press and self._last:
            cur = self._to_device(event.position())
            if abs(cur[0] - self._press[0]) + abs(cur[1] - self._press[1]) > 12:
                self._line = (*self._press, *cur)
                self.update()
            self._last = cur

    def mouseReleaseEvent(self, event) -> None:
        if self._ctrl_zoom_y is not None:
            self._ctrl_zoom_y = None
            event.accept()
            return
        if self._panning:
            self._panning = False
            self._pan_last = None
            event.accept()
            return
        if not self._press or self._shown is None:
            return
        start, end = self._press, self._to_device(event.position())
        self._press = self._last = self._line = None
        self.update()
        if abs(end[0] - start[0]) + abs(end[1] - start[1]) < 16:
            # 延迟发单击，给双击留判定窗口（App 双击触发自动对焦）
            if self._tap_timer.isActive() and self._pending_tap:
                px, py = self._pending_tap
                if abs(px - start[0]) + abs(py - start[1]) < 40:
                    self._tap_timer.stop()
                    self._pending_tap = None
                    self.doubleTapped.emit(*start)
                    return
            self._pending_tap = start
            self._tap_timer.start(260)
        else:
            self.swiped.emit(*start, *end, 350)

    def paintEvent(self, event) -> None:
        super().paintEvent(event)
        if self._line:
            p = QPainter(self)
            r = self._image_rect()
            scale = r.width() / self.device_w if self.device_w else 1
            x1, y1, x2, y2 = self._line
            p.setPen(QPen(QColor(255, 90, 90), 3))
            p.drawLine(r.x() + x1 * scale, r.y() + y1 * scale,
                       r.x() + x2 * scale, r.y() + y2 * scale)


class CaptureThread(QThread):
    frame = Signal(object)
    failed = Signal(str)

    def __init__(self, client: AdbClient, interval_ms: int = 100):
        super().__init__()
        self.client = client
        self.interval = interval_ms
        self._running = True

    def stop(self) -> None:
        self._running = False

    def run(self) -> None:
        fails = 0
        while self._running:
            try:
                raw = self.client.screencap()
                img = QImage.fromData(raw)
                if img.isNull():
                    img = QImage.fromData(raw.replace(b"\r\n", b"\n"))
                if img.isNull():
                    raise AdbError("screencap 无法解码")
                fails = 0
                self.frame.emit(img)
            except Exception as exc:
                fails += 1
                self.failed.emit(str(exc))
                if fails >= 3:
                    break
            self.msleep(self.interval)


# ---------------- 主窗口 ----------------
class MainWindow(QMainWindow):
    def __init__(self):
        super().__init__()
        self.setWindowTitle("PocketScan PC 控制器 — scrcpy / ADB")
        self.resize(1280, 1000)

        serial = sys.argv[1] if len(sys.argv) > 1 else None
        self.client = AdbClient(serial=serial)
        self.client.on_command = self.log_command
        self.scrcpy: ScrcpyEmbed | None = None
        self.capture: CaptureThread | None = None
        self.mode = "scrcpy"
        self.focus_mode = False
        self.saved_dir = Path(__file__).resolve().parent / "downloads"

        # 预览视图缩放/平移（与 App 手势无关，纯 PC 端查看用）
        self.view_zoom = 1.0
        self.view_pan = QPointF(0, 0)
        self._pan_last_screen = None
        self._last_wheel_ts = 0.0
        # Ctrl+滚轮 -> App 拍摄页缩放滑块（App 内 ×1–×5）
        self._app_zoom = 1.0

        self._build_ui()
        self._connect_signals()
        self._refresh_device()
        self._on_mode_changed()

        # Esc / F11 切换专注模式：Qt 快捷键兜底 + Win32 钩子覆盖 scrcpy 抢焦点的情况
        self._last_hotkey = 0.0
        self.hotkeys = FocusHotkeys(self._app_has_focus)
        self.hotkeys.activated.connect(self._on_hotkey, Qt.QueuedConnection)
        self.hotkeys.install()
        self.shortcut_esc = QShortcut(QKeySequence("Esc"), self)
        self.shortcut_esc.activated.connect(lambda: self._on_hotkey("esc"))
        self.shortcut_f11 = QShortcut(QKeySequence("F11"), self)
        self.shortcut_f11.activated.connect(lambda: self._on_hotkey("f11"))

        # Ctrl+滚轮 / 拖拽平移：scrcpy 子窗口抢焦点时也能收到
        self.mouse_hooks = MouseHooks(self._is_over_preview, self._can_pan_view)
        self.mouse_hooks.wheel.connect(self._on_mouse_wheel, Qt.QueuedConnection)
        self.mouse_hooks.pan_start.connect(self._on_pan_start, Qt.QueuedConnection)
        self.mouse_hooks.pan_move.connect(self._on_pan_move, Qt.QueuedConnection)
        self.mouse_hooks.pan_end.connect(self._on_pan_end, Qt.QueuedConnection)
        self.mouse_hooks.install()
        self.statusBar().showMessage(
            "Ctrl+滚轮=App画面缩放 · 拖拽平移 · Ctrl+拖动捏合 · 双击对焦", 6000)

    def _build_ui(self) -> None:
        root = QWidget()
        self.setCentralWidget(root)
        layout = QHBoxLayout(root)
        splitter = QSplitter(Qt.Horizontal)
        layout.addWidget(splitter)

        left = QWidget()
        lv = QVBoxLayout(left)
        lv.setContentsMargins(6, 6, 6, 6)
        self.preview_area = QWidget()
        pa = QVBoxLayout(self.preview_area)
        pa.setContentsMargins(0, 0, 0, 0)
        self.embed_host = QWidget()
        self.embed_host.setStyleSheet("background:#101014;")
        self._embed_layout = QVBoxLayout(self.embed_host)
        self._embed_layout.setContentsMargins(0, 0, 0, 0)
        self.fallback_view = ScreenView()
        pa.addWidget(self.embed_host)
        pa.addWidget(self.fallback_view)
        lv.addWidget(self.preview_area, 1)
        splitter.addWidget(left)

        right = QWidget()
        rv = QVBoxLayout(right)
        rv.setContentsMargins(6, 6, 6, 6)
        splitter.addWidget(right)
        self.right_panel = right  # 专注模式下隐藏

        dev = QGroupBox("设备")
        d = QVBoxLayout(dev)
        row = QHBoxLayout()
        row.addWidget(QLabel("序列号:"))
        self.dev_combo = QComboBox()
        row.addWidget(self.dev_combo, 1)
        self.btn_refresh = QPushButton("刷新")
        row.addWidget(self.btn_refresh)
        d.addLayout(row)
        self.lbl_status = QLabel("状态: 未连接")
        self.lbl_info = QLabel("屏幕: -")
        self.lbl_info.setWordWrap(True)
        d.addWidget(self.lbl_status)
        d.addWidget(self.lbl_info)
        rv.addWidget(dev)

        cap = QGroupBox("实时预览")
        c = QVBoxLayout(cap)
        r1 = QHBoxLayout()
        r1.addWidget(QLabel("模式:"))
        self.mode_combo = QComboBox()
        self.mode_combo.addItems(["scrcpy (低延迟 ~30fps)", "screencap (备选 ~3fps)"])
        r1.addWidget(self.mode_combo, 1)
        c.addLayout(r1)
        r2 = QHBoxLayout()
        self.btn_capture = QPushButton("开始预览")
        r2.addWidget(self.btn_capture)
        r2.addWidget(QLabel("帧率"))
        self.fps_combo = QComboBox()
        self.fps_combo.addItems(["60", "30", "20", "15", "10", "5"])
        self.fps_combo.setCurrentText("60")
        r2.addWidget(self.fps_combo)
        self.btn_snapshot = QPushButton("截图存盘")
        r2.addWidget(self.btn_snapshot)
        c.addLayout(r2)
        r3 = QHBoxLayout()
        self.btn_focus = QPushButton("专注模式（画面最大化）")
        self.btn_focus.setCheckable(True)
        r3.addWidget(self.btn_focus)
        c.addLayout(r3)
        r4 = QHBoxLayout()
        self.lbl_gestures = QLabel(
            "双击对焦 · Ctrl+滚轮=App画面缩放 · 拖拽平移 · Ctrl+拖动捏合(App)")
        self.lbl_gestures.setWordWrap(True)
        r4.addWidget(self.lbl_gestures)
        c.addLayout(r4)
        rv.addWidget(cap)

        act = QGroupBox("快捷操作（scrcpy 模式下可直接在左侧画面操作）")
        a = QVBoxLayout(act)
        g1 = QHBoxLayout()
        self.btn_launch = QPushButton("启动 PocketScan")
        self.btn_stop = QPushButton("强制停止")
        g1.addWidget(self.btn_launch)
        g1.addWidget(self.btn_stop)
        a.addLayout(g1)
        g2 = QHBoxLayout()
        self.btn_back = QPushButton("返回")
        self.btn_home = QPushButton("主页")
        self.btn_recents = QPushButton("多任务")
        g2.addWidget(self.btn_back)
        g2.addWidget(self.btn_home)
        g2.addWidget(self.btn_recents)
        a.addLayout(g2)
        g3 = QHBoxLayout()
        self.btn_fab = QPushButton("新建扫描(FAB)")
        self.btn_shutter = QPushButton("拍照键")
        g3.addWidget(self.btn_fab)
        g3.addWidget(self.btn_shutter)
        a.addLayout(g3)
        g4 = QHBoxLayout()
        self.btn_wake = QPushButton("唤醒屏幕")
        self.btn_sleep = QPushButton("息屏")
        g4.addWidget(self.btn_wake)
        g4.addWidget(self.btn_sleep)
        a.addLayout(g4)
        rv.addWidget(act)

        files = QGroupBox("文件拉取")
        f = QVBoxLayout(files)
        f1 = QHBoxLayout()
        self.btn_list = QPushButton("列出扫描页")
        self.btn_pull_all = QPushButton("全部下载")
        self.btn_db = QPushButton("下载数据库")
        f1.addWidget(self.btn_list)
        f1.addWidget(self.btn_pull_all)
        f1.addWidget(self.btn_db)
        f.addLayout(f1)
        self.lbl_files = QLabel("尚未列出")
        self.lbl_files.setWordWrap(True)
        f.addWidget(self.lbl_files)
        rv.addWidget(files)

        log = QGroupBox("ADB 命令日志")
        lg = QVBoxLayout(log)
        self.log = QTextEdit()
        self.log.setReadOnly(True)
        self.log.setFont(QFont("Consolas", 9))
        lg.addWidget(self.log)
        rv.addWidget(log, 1)

        self.splitter = splitter
        self.setStatusBar(QStatusBar())

        # 专注模式下右侧面板被隐藏，给一个贴在预览区左上角的退出按钮。
        # 用独立的 Tool 窗口，避免被嵌入式 scrcpy 原生子窗口盖住。
        self.exit_focus_btn = QPushButton("退出专注 ×", None)
        self.exit_focus_btn.setWindowFlags(
            Qt.Tool | Qt.FramelessWindowHint | Qt.WindowStaysOnTopHint)
        self.exit_focus_btn.setAttribute(Qt.WA_TranslucentBackground, True)
        self.exit_focus_btn.setFixedSize(100, 32)
        self.exit_focus_btn.setStyleSheet(
            "QPushButton { background: rgba(20,20,24,190); color:#fff;"
            " border:1px solid #666; border-radius:6px; font-size:12px; }"
            " QPushButton:hover { background: rgba(70,70,80,230); }")
        self.exit_focus_btn.clicked.connect(lambda: self.btn_focus.setChecked(False))
        self.exit_focus_btn.hide()

    def _connect_signals(self) -> None:
        self.btn_refresh.clicked.connect(self._refresh_device)
        self.dev_combo.currentTextChanged.connect(self._on_serial_changed)
        self.mode_combo.currentIndexChanged.connect(self._on_mode_changed)
        self.btn_capture.clicked.connect(self._toggle_capture)
        self.btn_snapshot.clicked.connect(self._snapshot)
        self.btn_focus.toggled.connect(self._on_focus_toggled)
        self.fallback_view.tapped.connect(self._on_tap)
        self.fallback_view.doubleTapped.connect(self._on_double_tap)
        self.fallback_view.swiped.connect(self._on_swipe)
        self.fallback_view.wheelRequest.connect(self._on_view_wheel)
        self.fallback_view.panDelta.connect(self._on_pan_delta)
        self.fallback_view.zoomDrag.connect(self._set_view_zoom)

        self.btn_launch.clicked.connect(self._safe(self.client.start_pocketscan, "启动"))
        self.btn_stop.clicked.connect(self._safe(self.client.stop_pocketscan, "停止"))
        self.btn_back.clicked.connect(self._safe(lambda: self.client.keyevent(self.client.KEY_BACK), "返回"))
        self.btn_home.clicked.connect(self._safe(lambda: self.client.keyevent(self.client.KEY_HOME), "主页"))
        self.btn_recents.clicked.connect(self._safe(lambda: self.client.keyevent(self.client.KEY_RECENTS), "多任务"))
        self.btn_fab.clicked.connect(self._on_fab)
        self.btn_shutter.clicked.connect(self._safe(lambda: self.client.keyevent(self.client.KEY_CAMERA), "拍照键"))
        self.btn_wake.clicked.connect(self._safe(self.client.wake, "唤醒"))
        self.btn_sleep.clicked.connect(self._safe(lambda: self.client.keyevent(self.client.KEY_SLEEP), "息屏"))

        self.btn_list.clicked.connect(self._list_files)
        self.btn_pull_all.clicked.connect(self._pull_all)
        self.btn_db.clicked.connect(self._pull_db)

    def _safe(self, fn, label: str):
        def wrapper():
            try:
                fn()
                self.statusBar().showMessage(f"{label}: 完成", 3000)
            except Exception as exc:
                QMessageBox.warning(self, f"{label}失败", str(exc))
        return wrapper

    @Slot(str, bool, str)
    def log_command(self, cmd: str, ok: bool, preview: str) -> None:
        ts = datetime.now().strftime("%H:%M:%S")
        short = cmd.replace(self.client.adb, "adb")
        if len(short) > 110:
            short = short[:110] + "…"
        color = "#6cc46c" if ok else "#e06c6c"
        self.log.append(f'<span style="color:{color}">[{ts}] {"OK" if ok else "ERR"}</span> {short}')

    # ---------- 设备 ----------
    def _refresh_device(self) -> None:
        try:
            devices = self.client.devices()
            cur = self.dev_combo.currentText()
            self.dev_combo.blockSignals(True)
            self.dev_combo.clear()
            self.dev_combo.addItems(devices)
            if cur in devices:
                self.dev_combo.setCurrentText(cur)
            self.dev_combo.blockSignals(False)
            if devices:
                self.client.connect(self.dev_combo.currentText())
                w, h = self.client.screen_size()
                self.fallback_view.device_w, self.fallback_view.device_h = w, h
                self.lbl_status.setText(f"状态: 已连接 {self.client.serial}")
                self.lbl_info.setText(f"屏幕: {w}×{h} / 电量: {self.client.battery_level()}")
            else:
                self.lbl_status.setText("状态: 无设备（检查 USB 调试授权）")
        except Exception as exc:
            self.lbl_status.setText(f"状态: 错误 {exc}")

    def _on_serial_changed(self, serial: str) -> None:
        if serial and self.capture is None and self.scrcpy is None:
            self.client.connect(serial)

    def _on_mode_changed(self) -> None:
        self.mode = "scrcpy" if self.mode_combo.currentIndex() == 0 else "screencap"
        self.embed_host.setVisible(self.mode == "scrcpy")
        self.fallback_view.setVisible(self.mode == "screencap")
        self._apply_view_transform()
        if self.btn_capture.text() == "停止预览":
            self._toggle_capture()

    # ---------- 预览 ----------
    def _toggle_capture(self) -> None:
        if self.scrcpy or self.capture:
            if self.scrcpy:
                self.scrcpy.stop()
                self._embed_layout.removeWidget(self.scrcpy)
                self.scrcpy.setParent(None)
                self.scrcpy.deleteLater()
                self.scrcpy = None
            if self.capture:
                self.capture.stop()
                self.capture.wait(3000)
                self.capture = None
            self.btn_capture.setText("开始预览")
            return
        try:
            serial = self.dev_combo.currentText() or None
            self.client.connect(serial)
            self.client.wake()
            if self.mode == "scrcpy":
                self._apply_view_layout()
                # 专注模式：让 scrcpy 缓冲填满屏幕高度。
                # client ≈ 请求×2/3，请求 = 屏幕物理高度/(2/3) ≈ 屏幕高×1.5。
                # 实测：请求 height≈1333 时 client≈1278，正好填满专注窗口物理高度。
                target_h = 1333 if self.focus_mode else 0
                self.scrcpy = ScrcpyEmbed(self.client.serial,
                                          int(self.fps_combo.currentText()),
                                          target_h=target_h)
                self.embed_host.layout().addWidget(self.scrcpy)
                self.scrcpy.set_view(self.view_zoom, self.view_pan)
                self.scrcpy.started.connect(lambda m: self.statusBar().showMessage(m, 5000))
                self.scrcpy.stopped.connect(lambda: self.statusBar().showMessage("scrcpy 启动失败", 5000))
                self.scrcpy.start()
            else:
                self.capture = CaptureThread(self.client, max(50, 1000 // int(self.fps_combo.currentText())))
                self.capture.frame.connect(self.fallback_view.set_image)
                self.capture.failed.connect(lambda m: self.statusBar().showMessage(f"抓帧失败: {m}", 4000))
                self.capture.start()
            self.btn_capture.setText("停止预览")
        except Exception as exc:
            QMessageBox.warning(self, "预览失败", str(exc))

    @Slot()
    def _snapshot(self) -> None:
        try:
            raw = self.client.screencap()
            image = QImage.fromData(raw)
            if image.isNull():
                image = QImage.fromData(raw.replace(b"\r\n", b"\n"))
            path, _ = QFileDialog.getSaveFileName(
                self, "保存截图", str(self.saved_dir / f"phone_{datetime.now():%Y%m%d_%H%M%S}.png"),
                "PNG (*.png)")
            if path:
                image.save(path)
                self.statusBar().showMessage(f"已保存 {path}", 4000)
        except Exception as exc:
            QMessageBox.warning(self, "截图失败", str(exc))

    @Slot(int, int)
    def _on_tap(self, x: int, y: int) -> None:
        try:
            self.client.tap(x, y)
            self.statusBar().showMessage(f"点击 ({x}, {y})", 2000)
        except Exception as exc:
            self.statusBar().showMessage(str(exc), 5000)

    def _on_double_tap(self, x: int, y: int) -> None:
        # scrcpy 模式由 scrcpy 原生转发双击；这里只处理 screencap 备选模式。
        try:
            self.client.double_tap(x, y)
            self.statusBar().showMessage(f"双击对焦 ({x}, {y})", 2000)
        except Exception as exc:
            self.statusBar().showMessage(str(exc), 5000)

    @Slot(int, int, int, int, int)
    def _on_swipe(self, x1, y1, x2, y2, duration) -> None:
        try:
            self.client.swipe(x1, y1, x2, y2, duration)
        except Exception as exc:
            self.statusBar().showMessage(str(exc), 5000)

    def _on_fab(self) -> None:
        bx, by = 985 / 1200, 2473 / 2670
        self._on_tap(int(self.fallback_view.device_w * bx),
                     int(self.fallback_view.device_h * by))

    # ---------- 文件 ----------
    def _list_files(self) -> None:
        try:
            files = self.client.list_app_files("files/pages")
            self._pages = files
            total = sum(f["size"] for f in files) / 1024 / 1024
            self.lbl_files.setText(f"共 {len(files)} 页，约 {total:.1f} MB（点击『全部下载』保存）")
        except Exception as exc:
            QMessageBox.warning(self, "列出失败", f"{exc}\n（debug 包才允许 run-as）")

    def _pull_all(self) -> None:
        if not getattr(self, "_pages", None):
            self._list_files()
        if not getattr(self, "_pages", None):
            return
        target = QFileDialog.getExistingDirectory(self, "选择保存目录", str(self.saved_dir))
        if not target:
            return
        saved = failed = 0
        for item in self._pages:
            try:
                self.client.pull_app_file(item["path"], Path(target) / item["name"])
                saved += 1
            except Exception:
                failed += 1
        self.lbl_files.setText(f"已下载 {saved} 个，失败 {failed} 个 → {target}")

    def _pull_db(self) -> None:
        target = QFileDialog.getExistingDirectory(self, "选择保存目录", str(self.saved_dir))
        if not target:
            return
        try:
            files = self.client.pull_database(target)
            self.lbl_files.setText("数据库已保存: " + ", ".join(files))
        except Exception as exc:
            QMessageBox.warning(self, "下载失败", str(exc))

    def _apply_view_layout(self) -> None:
        """调整预览区比例：普通模式竖屏窄栏，专注模式预览独占整个窗口。"""
        self.right_panel.show()
        avail_h = max(1, self.splitter.height())
        # 竖屏画面宽高比 0.45，让预览区贴着这个比例，画面才能填满不留大黑边。
        # 专注模式也保持这个比例（居中竖条），否则宽屏窗口配竖屏缓冲会裁掉画面。
        target_w = int(avail_h * 0.46) + 20
        if self.focus_mode:
            self.right_panel.hide()
            target_w = max(360, min(target_w, self.splitter.width()))
        else:
            target_w = max(360, min(target_w, self.splitter.width() // 2))
        self.splitter.setSizes([target_w, self.splitter.width() - target_w])

    def _restart_preview(self) -> None:
        """先彻底停掉 scrcpy（含进程与窗口），延时后再按新尺寸重启。"""
        if not self.scrcpy:
            return
        self._toggle_capture()  # 停止：stop() 已确保进程被杀、窗口随之销毁
        # 等布局稳定再启动：最大化/还原后 splitter 需要约 1s 才把 widget 高度
        # 撑到最终值，过早启动会让 scrcpy 按旧的小尺寸建缓冲（画面就大不了）。
        QTimer.singleShot(1200, self._start_preview_only)

    def _start_preview_only(self) -> None:
        """只负责启动预览（假设当前处于停止态）。"""
        if self.scrcpy or self.capture:
            return
        try:
            serial = self.dev_combo.currentText() or None
            self.client.connect(serial)
            self.client.wake()
            if self.mode == "scrcpy":
                self._apply_view_layout()
                # 专注模式：让 scrcpy 缓冲填满屏幕高度。
                # client ≈ 请求×2/3，请求 = 屏幕物理高度/(2/3) ≈ 屏幕高×1.5。
                # 实测：请求 height≈1333 时 client≈1278，正好填满专注窗口物理高度。
                target_h = 1333 if self.focus_mode else 0
                self.scrcpy = ScrcpyEmbed(self.client.serial,
                                          int(self.fps_combo.currentText()),
                                          target_h=target_h)
                self.embed_host.layout().addWidget(self.scrcpy)
                self.scrcpy.set_view(self.view_zoom, self.view_pan)
                self.scrcpy.started.connect(
                    lambda m: self.statusBar().showMessage(m, 5000))
                self.scrcpy.stopped.connect(
                    lambda: self.statusBar().showMessage("scrcpy 启动失败", 5000))
                self.scrcpy.start()
            self.btn_capture.setText("停止预览")
        except Exception as exc:
            QMessageBox.warning(self, "预览失败", str(exc))

    # ---------- 预览缩放 / 平移 ----------
    def _current_view_host(self) -> QWidget:
        return self.embed_host if self.mode == "scrcpy" else self.fallback_view

    def _screen_to_logical(self, sx: int, sy: int) -> QPoint:
        # 低级鼠标钩子拿到的是物理像素，Qt 的 mapFromGlobal 用逻辑像素。
        # 本机 DPI 144%（ratio=1.5），不换算会导致预览区命中判定永远失败。
        ratio = self.devicePixelRatioF() or 1.0
        return QPoint(int(sx / ratio), int(sy / ratio))

    def _is_over_preview(self, sx: int, sy: int) -> bool:
        # 只要指针在预览区就处理 Ctrl+滚轮，不强依赖前台窗口判断：
        # scrcpy 子窗口抢焦点时 GetForegroundWindow 不一定是控制器进程。
        if QApplication.activeModalWidget():
            return False
        host = self._current_view_host()
        logical = self._screen_to_logical(sx, sy)
        if host.rect().contains(host.mapFromGlobal(logical)):
            return True
        # 兜底：控件被布局/缩放影响时，只要还在主窗口范围内也算命中
        return self.rect().contains(self.mapFromGlobal(logical))

    def _can_pan_view(self) -> bool:
        if QApplication.activeModalWidget():
            return False
        return self.view_zoom > 1.001

    def _clamp_view_pan(self, zoom: float, pan: QPointF) -> QPointF:
        host = self._current_view_host()
        max_x = max(0.0, host.width() * (zoom - 1) / 2)
        max_y = max(0.0, host.height() * (zoom - 1) / 2)
        return QPointF(
            max(-max_x, min(max_x, pan.x())),
            max(-max_y, min(max_y, pan.y())),
        )

    def _apply_view_transform(self) -> None:
        if self.scrcpy:
            self.scrcpy.set_view(self.view_zoom, self.view_pan)
        else:
            self.fallback_view.set_view(self.view_zoom, self.view_pan)
        self.statusBar().showMessage(
            f"预览 ×{self.view_zoom:.1f}  拖拽平移 / Ctrl+拖动捏合(App) / 双击对焦", 1500)

    def _set_view_zoom(self, zoom: float, anchor: QPointF | None = None) -> None:
        new = max(1.0, min(5.0, zoom))
        old = self.view_zoom
        if abs(new - old) < 0.0001:
            return
        host = self._current_view_host()
        w, h = host.width(), host.height()
        if anchor is not None and w and h:
            # 保持鼠标下的画面位置不动（以鼠标为中心缩放）
            ox = (w - w * old) / 2 + self.view_pan.x()
            oy = (h - h * old) / 2 + self.view_pan.y()
            ux, uy = (anchor.x() - ox) / old, (anchor.y() - oy) / old
            pan = QPointF(
                anchor.x() - ux * new - (w - w * new) / 2,
                anchor.y() - uy * new - (h - h * new) / 2,
            )
        else:
            pan = QPointF(self.view_pan)
        self.view_zoom = new
        self.view_pan = self._clamp_view_pan(new, pan)
        self._apply_view_transform()

    def _set_view_pan(self, pan: QPointF) -> None:
        self.view_pan = self._clamp_view_pan(self.view_zoom, pan)
        self._apply_view_transform()

    def _on_view_wheel(self, delta: int, pos: QPointF) -> None:
        self._set_view_zoom(self.view_zoom * (1.18 if delta > 0 else 1 / 1.18), pos)

    def _on_mouse_wheel(self, delta: int, sx: int, sy: int) -> None:
        """Ctrl+滚轮 -> 点按 App 拍摄页缩放滑块，放大/缩小手机里的画面。"""
        now = time.monotonic()
        if now - self._last_wheel_ts < 0.25:
            return
        self._last_wheel_ts = now

        old = self._app_zoom
        new = max(1.0, min(5.0, old + (0.4 if delta > 0 else -0.4)))
        if abs(new - old) < 0.001:
            return
        # 拍摄页底部滑块：轨道 x∈[240,940]，y=2156（按 1200×2670 标定）
        x = 240 + (new - 1.0) / 4.0 * 700
        try:
            self.client.tap(int(x), 2156)
            self._app_zoom = new
            self.statusBar().showMessage(
                f"App 画面 ×{new:.1f}（Ctrl+滚轮）", 2000)
        except Exception as exc:
            self.statusBar().showMessage(f"缩放失败: {exc}", 5000)

    def _on_pan_start(self, sx: int, sy: int) -> None:
        self._pan_last_screen = QPointF(self._screen_to_logical(sx, sy))

    def _on_pan_move(self, sx: int, sy: int) -> None:
        if self._pan_last_screen is None:
            return
        cur = QPointF(self._screen_to_logical(sx, sy))
        delta = cur - self._pan_last_screen
        self._pan_last_screen = cur
        self._set_view_pan(self.view_pan + delta)

    def _on_pan_end(self) -> None:
        self._pan_last_screen = None

    def _on_pan_delta(self, delta: QPointF) -> None:
        self._set_view_pan(self.view_pan + delta)

    def _app_has_focus(self) -> bool:
        """前台窗口是否属于控制器或它启动的 scrcpy 进程。"""
        u = ctypes.windll.user32
        u.GetForegroundWindow.restype = ctypes.c_void_p
        u.GetWindowThreadProcessId.argtypes = [
            ctypes.c_void_p, ctypes.POINTER(wintypes.DWORD)]
        hwnd = u.GetForegroundWindow()
        if not hwnd:
            return False
        pid = wintypes.DWORD()
        u.GetWindowThreadProcessId(hwnd, ctypes.byref(pid))
        allowed = {os.getpid()}
        if self.scrcpy and self.scrcpy.proc:
            allowed.add(self.scrcpy.proc.pid)
        return pid.value in allowed

    def _on_hotkey(self, key: str) -> None:
        # Qt 快捷键和 Win32 钩子可能同时上报，300ms 内只处理一次
        now = time.monotonic()
        if now - self._last_hotkey < 0.3:
            return
        self._last_hotkey = now
        self.btn_focus.setChecked(not self.focus_mode)

    def _position_exit_button(self) -> None:
        if self.focus_mode and self.exit_focus_btn.isVisible():
            self.exit_focus_btn.move(self.preview_area.mapToGlobal(QPoint(12, 12)))

    def _on_focus_toggled(self, checked: bool) -> None:
        self.focus_mode = checked
        self.btn_focus.setText("退出专注" if checked else "专注模式（画面最大化）")
        if checked:
            self._geom_before_focus = self.saveGeometry()
            # 竖屏画面占满屏幕高度：窗口改成竖屏比例（居中），而不是宽屏最大化，
            # 否则竖屏缓冲塞进宽屏窗口会被裁切/留大黑边。
            self.showNormal()
            screen = QApplication.primaryScreen().availableGeometry()
            win_h = screen.height() - 30
            win_w = int(win_h * 0.45) + 40
            self.resize(win_w, win_h)
            self.move(screen.center().x() - win_w // 2, screen.top())
            self.right_panel.hide()
            self.statusBar().hide()
            self.exit_focus_btn.show()
        else:
            self.exit_focus_btn.hide()
            self.right_panel.show()
            self.statusBar().show()
            self.showNormal()
            if getattr(self, "_geom_before_focus", None):
                self.restoreGeometry(self._geom_before_focus)
            self.statusBar().showMessage("已退出专注模式", 3000)
        self._apply_view_layout()
        if self.focus_mode:
            QTimer.singleShot(0, self._position_exit_button)
        # 切换后重启 scrcpy，让它按新的窗口高度重建渲染缓冲——竖屏画面才会变大
        if self.scrcpy:
            self._restart_preview()

    def resizeEvent(self, event) -> None:
        super().resizeEvent(event)
        if self.mode == "scrcpy":
            self._apply_view_layout()
        if self.focus_mode:
            self._position_exit_button()

    def moveEvent(self, event) -> None:
        super().moveEvent(event)
        if self.focus_mode:
            self._position_exit_button()

    def closeEvent(self, event) -> None:
        if getattr(self, "hotkeys", None):
            self.hotkeys.uninstall()
        if getattr(self, "mouse_hooks", None):
            self.mouse_hooks.uninstall()
        if getattr(self, "exit_focus_btn", None):
            self.exit_focus_btn.close()
        if self.scrcpy:
            self.scrcpy.stop()
        if self.capture and self.capture.isRunning():
            self.capture.stop()
            self.capture.wait(3000)
        super().closeEvent(event)


def main() -> None:
    app = QApplication(sys.argv)
    w = MainWindow()
    w.show()
    sys.exit(app.exec())


if __name__ == "__main__":
    main()
