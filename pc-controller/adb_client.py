"""ADB 封装：PC 端通过 ADB 控制手机上的 PocketScan。

所有操作只用 adb，不需要在手机 App 内嵌任何控制接口，也不改 App 源码。
"""

from __future__ import annotations

import shutil
import subprocess
from pathlib import Path


ADB_CANDIDATES = [
    "adb",
    r"D:\work\apps\android-sdk\platform-tools\adb.exe",
    r"D:\work\apps\platform-tools\adb.exe",
]

POCKETSCAN_PKG = "com.example.pocketscan"
POCKETSCAN_ACTIVITY = "com.example.pocketscan/.MainActivity"

SCRCPY_CANDIDATES = [
    r"D:\work\apps\scrcpy\scrcpy-win64-v2.7\scrcpy.exe",
    r"D:\work\apps\scrcpy\scrcpy.exe",
    "scrcpy",
]


def find_adb() -> str:
    for candidate in ADB_CANDIDATES:
        found = shutil.which(candidate) if candidate == "adb" else (
            candidate if Path(candidate).exists() else None
        )
        if found:
            return found
    raise FileNotFoundError("找不到 adb，请安装 Android platform-tools 或设置 PATH")


def find_scrcpy() -> str | None:
    for candidate in SCRCPY_CANDIDATES:
        found = shutil.which(candidate) if candidate == "scrcpy" else (
            candidate if Path(candidate).exists() else None
        )
        if found:
            return found
    return None


class AdbError(RuntimeError):
    pass


class AdbClient:
    def __init__(self, serial: str | None = None, adb: str | None = None):
        self.adb = adb or find_adb()
        self.serial = serial
        self.last_command = ""
        self.on_command = None  # optional callback(cmd, ok, preview)

    def _base(self) -> list[str]:
        cmd = [self.adb]
        if self.serial:
            cmd += ["-s", self.serial]
        return cmd

    def run(self, args: list[str], *, binary: bool = False, timeout: int = 20) -> bytes | str:
        cmd = self._base() + args
        self.last_command = " ".join(cmd)
        try:
            proc = subprocess.run(
                cmd,
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                timeout=timeout,
            )
        except subprocess.TimeoutExpired as exc:
            self._notify(False, str(exc))
            raise AdbError(f"ADB 命令超时: {self.last_command}") from exc

        if proc.returncode != 0:
            err = proc.stderr.decode("utf-8", errors="replace").strip()
            self._notify(False, err)
            raise AdbError(f"ADB 失败 ({proc.returncode}): {err or self.last_command}")

        if binary:
            self._notify(True, f"{len(proc.stdout)} bytes")
            return proc.stdout
        text = proc.stdout.decode("utf-8", errors="replace").strip()
        self._notify(True, text[:160])
        return text

    def _notify(self, ok: bool, preview: str) -> None:
        if self.on_command:
            try:
                self.on_command(self.last_command, ok, preview)
            except Exception:
                pass

    # ---------- 设备 ----------
    def devices(self) -> list[str]:
        out = self.run(["devices"])
        result = []
        for line in str(out).splitlines()[1:]:
            parts = line.strip().split()
            if len(parts) >= 2 and parts[1] == "device":
                result.append(parts[0])
        return result

    def connect(self, serial: str | None = None) -> None:
        if serial:
            self.serial = serial
        if not self.serial:
            devices = self.devices()
            if not devices:
                raise AdbError("没有已授权的 Android 设备，请检查 USB 调试授权")
            self.serial = devices[0]

    def screen_size(self) -> tuple[int, int]:
        out = str(self.run(["shell", "wm", "size"]))
        for line in out.splitlines():
            if "Physical size:" in line:
                w, h = line.split(":", 1)[1].strip().split("x")
                return int(w), int(h)
        raise AdbError(f"无法解析屏幕尺寸: {out!r}")

    def battery_level(self) -> str:
        try:
            out = str(self.run(["shell", "dumpsys", "battery"], timeout=8))
            for line in out.splitlines():
                if "level:" in line:
                    return line.split(":", 1)[1].strip() + "%"
        except Exception:
            pass
        return "?"

    def foreground_activity(self) -> str:
        try:
            out = str(self.run(["shell", "dumpsys", "activity", "activities"], timeout=10))
            for line in out.splitlines():
                if "topResumedActivity=" in line or "mResumedActivity=" in line:
                    seg = line.split(" u0 ", 1)[-1].split(" ", 1)[0]
                    if "/" in seg:
                        return seg
            return "?"
        except Exception:
            return "?"

    # ---------- 屏幕 ----------
    def screencap(self) -> bytes:
        raw = self.run(["exec-out", "screencap", "-p"], binary=True, timeout=15)
        data = bytes(raw)
        # Windows 下部分 adb 版本会把 \n 变成 \r\n，破坏 PNG；先按原样试，
        # 由调用方在 QImage 加载失败时再做替换，避免误伤 PNG 二进制里的 0D0A。
        return data

    def tap(self, x: int, y: int) -> None:
        self.run(["shell", "input", "tap", str(int(x)), str(int(y))])

    def double_tap(self, x: int, y: int) -> None:
        """同一次 shell 里连发两次 tap，间隔足够短，触发 App 的双击自动对焦。"""
        x, y = int(x), int(y)
        self.shell(f"input tap {x} {y}; input tap {x} {y}")

    def swipe(self, x1: int, y1: int, x2: int, y2: int, duration_ms: int = 300) -> None:
        self.run([
            "shell", "input", "swipe",
            str(int(x1)), str(int(y1)), str(int(x2)), str(int(y2)), str(int(duration_ms)),
        ])

    def keyevent(self, code: int) -> None:
        self.run(["shell", "input", "keyevent", str(code)])

    KEY_HOME = 3
    KEY_BACK = 4
    KEY_RECENTS = 187
    KEY_POWER = 26
    KEY_VOL_UP = 24
    KEY_VOL_DOWN = 25
    KEY_CAMERA = 27
    KEY_ENTER = 66
    KEY_WAKEUP = 224
    KEY_SLEEP = 223

    def wake(self) -> None:
        """唤醒屏幕（息屏时 screencap 只能拿到黑帧）。"""
        self.keyevent(self.KEY_WAKEUP)

    def input_text(self, text: str) -> None:
        # adb input text 只支持 ASCII；空格需转义为 %s
        safe = "".join(c if (c.isalnum() or c in "@.-_") else "%s" for c in text)
        self.run(["shell", "input", "text", safe])

    def shell(self, command: str, timeout: int = 20) -> str:
        return str(self.run(["shell", command], timeout=timeout))

    # ---------- App ----------
    def start_pocketscan(self) -> None:
        self.run(["shell", "am", "start", "-n", POCKETSCAN_ACTIVITY])

    def stop_pocketscan(self) -> None:
        self.run(["shell", "am", "force-stop", POCKETSCAN_PKG])

    def is_installed(self) -> bool:
        out = str(self.run(["shell", "pm", "list", "packages", POCKETSCAN_PKG]))
        return POCKETSCAN_PKG in out

    # ---------- 文件（debug 包可用 run-as 读私有目录）----------
    def list_app_files(self, remote_dir: str = "files/pages") -> list[dict]:
        out = str(self.run(["shell", "run-as", POCKETSCAN_PKG, "ls", "-l", remote_dir]))
        files = []
        for line in out.splitlines():
            parts = line.split()
            if len(parts) >= 8 and parts[0].startswith("-"):
                name = parts[-1]
                if not name.startswith("page_"):
                    continue
                files.append({
                    "name": name,
                    "size": int(parts[4]) if parts[4].isdigit() else 0,
                    "path": f"{remote_dir}/{name}",
                })
        return files

    def pull_app_file(self, remote_path: str, local_path: str | Path) -> int:
        data = self.run(
            ["exec-out", "run-as", POCKETSCAN_PKG, "cat", remote_path],
            binary=True, timeout=30,
        )
        Path(local_path).write_bytes(bytes(data))
        return len(data)

    def pull_database(self, local_dir: str | Path, remote_dir: str = "databases") -> list[str]:
        target = Path(local_dir)
        target.mkdir(parents=True, exist_ok=True)
        saved = []
        for suffix in ("", "-wal", "-shm"):
            remote = f"{remote_dir}/pocketscan.db{suffix}"
            local = target / f"pocketscan.db{suffix}"
            try:
                self.pull_app_file(remote, local)
                saved.append(local.name)
            except AdbError:
                continue
        return saved
