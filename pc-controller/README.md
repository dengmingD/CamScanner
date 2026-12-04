# PocketScan PC 控制器

在 PC 上实时查看和操作手机上的 **PocketScan**（`com.example.pocketscan`）。
手机 App 无需改动、无需内嵌控制接口。

## 环境

- Python 3.10+（已在 Python 3.13 验证）
- PySide6：**用国内镜像安装**（已实测清华源可用，PySide6 6.12.1）：
  ```bash
  pip install -r requirements.txt
  # 或：pip install PySide6 -i https://pypi.tuna.tsinghua.edu.cn/simple
  ```
  `requirements.txt` 已内置 `--index-url`。
- **scrcpy 2.7**（低延迟预览必需）：装在 `D:\work\apps\scrcpy\scrcpy-win64-v2.7\`，从 ghproxy 镜像下载：
  ```bash
  curl -L -o scrcpy.zip "https://ghproxy.net/https://github.com/Genymobile/scrcpy/releases/download/v2.7/scrcpy-win64-v2.7.zip"
  unzip -o scrcpy.zip -d D:\work\apps\scrcpy
  ```
- Android platform-tools（adb 在 PATH，本机 37.0.3，无需重复下载）。
- 手机开启 USB 调试并授权本机；当前真机 `88d4e6f4`（Xiaomi 24129PN74C）已验证。

> **镜像策略**：pip 用清华源（已写进 requirements.txt）；GitHub 资源走 ghproxy 镜像。

## 运行

```bash
cd D:\work\projects\CamScanner\pc-controller
python main.py                 # 自动选第一台设备
python main.py 88d4e6f4        # 指定序列号
```

启动后点「开始预览」即可。窗口默认 1280×1000；**左侧预览区会自动保持手机竖屏比例（约 0.45）**，让画面尽量填满、不留大片黑边；右侧是控制面板。拖动窗口边缘缩放时，左侧比例会自动维持。

> 高 DPI 屏（本机 144%，Qt ratio=1.5）：Qt 用逻辑像素、嵌入的 scrcpy 子窗口用物理像素，代码已在启动尺寸和 `MoveWindow` 两处乘 `devicePixelRatio`，画面填满 widget（client 540×1200，占 widget 物理区域约 86%×90%）。若看到画面只占左上角一小块，多半是这个换算没生效。

## 两种预览模式

| 模式 | 原理 | 帧率 / 延迟 | 操作方式 |
|---|---|---|---|
| **scrcpy（默认）** | 手机端 H.264 硬件编码 → scrcpy 窗口通过 Win32（先改 WS_CHILD 再 SetParent）**真正嵌入主窗口左侧**，全程只有一个窗口 | 实测 ~30fps、延迟 30–70ms | **直接在嵌入画面上点击/滑动/键盘**，走 scrcpy 原生输入（低延迟） |
| screencap（备选） | ADB 轮询抓 PNG，坐标换算后 `input tap/swipe` | 实测 ~2.8fps（每次进程握手约 360ms） | 单击=点击、拖动=滑动 |

**帧率下拉框默认 60**，通过 `--max-fps` 传给 scrcpy；手机实际输出帧率由设备限制（本机约 30fps）。改用了下拉框而不是数字输入框，彻底避开原来的数字显示乱码。

## 专注模式（竖屏）

- 只保留**竖屏**（不需要横屏，方向下拉框已移除）。
- 点「专注模式（画面最大化）」→ 窗口变成**竖屏比例并居中占满屏幕高度**、隐藏右侧面板与状态栏；再点一次恢复原窗口。
- 专注模式下右侧按钮不可见，用 **Esc** 或 **F11** 随时退出（两者都是进入/退出切换）。预览区左上角还有一个半透明「退出专注 ×」按钮可点。快捷键走 Win32 低级键盘钩子，点了 scrcpy 画面、键盘焦点被嵌入窗口抢走时依然有效；只在控制器前台时拦截，不影响其它窗口。
- 画面渲染缓冲从普通模式的 323×720 提升到 **599×1333（约 1.85 倍）**，正好填满专注窗口（609×1278 物理）。
- 关键点：scrcpy 在 DPI 144% 下把 `--window-height` 当逻辑像素处理，client ≈ 请求值×2/3；专注模式直接请求 height=1333 让缓冲匹配窗口。切换后延时 1.2s 等布局稳定再重启 scrcpy，避免按旧小尺寸建缓冲。
- **双画面修复**：停止 scrcpy 时不再 `SetParent(hwnd, 0)`（那会把窗口变回顶层、进程没死时就是一个游离小窗），直接杀进程让窗口随之销毁。切换全程顶层窗口数为 0。

## 画面缩放 / 平移与双击对焦

- **双击画面**：scrcpy 模式下由 scrcpy 原生转发两次点击，App 收到后触发自动对焦（取景点显示黄色圈）；screencap 备选模式下识别出双击后，在同一次 shell 里连发两次 `input tap`，保证间隔够短。
- **Ctrl + 鼠标滚轮 = App 画面缩放**：滚轮向上放大、向下缩小**手机 App 拍摄页里的画面**（不是 PC 镜像）。控制器维护 App 的缩放倍率（×1–×5），滚轮每格调整 0.4，并通过 ADB 点击拍摄页底部的缩放滑块（轨道按 1200×2670 标定：x∈[240,940]，y=2156）落到对应位置。实测点右端可从 ×1.0 跳到 ×4.6，画面同步放大。
- **Ctrl + 左键拖动 = 捏合手势**：scrcpy 模式直接交给 scrcpy 2.7 原生处理（从屏幕中心捏合/旋转，直接驱动 App 的缩放/平移）；控制器不会把带 Ctrl 的拖拽误判为平移。screencap 备选模式下用上拖/下拖调整 PC 预览缩放来替代。
- **鼠标拖拽**：在 scrcpy 模式下拖拽是直接发送给手机的单指手势（App 放大后可八方向平移预览）；screencap 模式下拖拽通过 `input swipe` 实现。
- 界面「实时预览」区有操作提示，状态栏也会短暂显示。

## 功能

| 区域 | 能力 |
|---|---|
| 实时预览 | scrcpy 嵌入（默认）/ screencap 备选；支持方向旋转、专注模式全屏 |
| 快捷操作 | 启动/强停 PocketScan、返回、主页、多任务、新建扫描（FAB）、拍照键、唤醒/息屏（开始预览时自动唤醒） |
| 文件拉取 | 列出 App 私有 `files/pages` 下的扫描页、批量下载、下载 Room 数据库（含 -wal/-shm） |
| 截图存盘 | 单帧保存 PNG（走 screencap） |
| 命令日志 | 每条 ADB 命令与时间、结果，便于排错 |

## 前置说明

- **为什么换成 scrcpy**：`screencap` 每次要新建 adb 进程并编码整屏 PNG（1200×2670），实测仅 2.8fps、延迟约 400ms；常驻 shell 也只有 3.4fps。手机端 `screenrecord --output-format=h264` 在 `exec-out` 下被严重限速（8 秒仅 1 个关键帧），无法做实时流。scrcpy 用手机端硬件编码器，是唯一能到 30fps + 低延迟的方案。
- **文件拉取依赖 debug 包**：`run-as com.example.pocketscan` 只在 debuggable APK 上可用；正式 release 包需改用 `adb backup` 或 App 内导出。
- **FAB 坐标**：按 1200×2670 截图标定（985, 2473），其它分辨率按比例换算；scrcpy 模式下直接用鼠标点更可靠。
- **中文输入**：`adb input text` 不支持中文；scrcpy 模式下可以用电脑输入法直接在手机 App 里输入中文（这是 scrcpy 模式的额外好处）。

## 已知限制

- scrcpy 模式下预览画面由 scrcpy 窗口绘制，右侧「截图存盘」仍走 screencap（会有一瞬延迟）。
- scrcpy 嵌入的关键：它的 SDL 窗口默认是 `WS_POPUP` 顶层窗口，**直接 `SetParent` 会被 Windows 还原成顶层窗口**。必须先清掉 `WS_POPUP/WS_CAPTION/WS_THICKFRAME`、加上 `WS_CHILD`，再 `SetParent` 到 Qt 控件的原生句柄，才能稳定嵌入单窗口。停止预览会终止 scrcpy 进程并从布局移除控件。
- 手机息屏时 screencap 只能拿到黑帧，所以「开始预览」会自动 `KEYCODE_WAKEUP`。
- 部分小米/HyperOS 对后台 ADB 输入有限制，保持 App 在前台。
