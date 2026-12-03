# 扫描全能王 裁剪 / 增强链路分析

样本：`scan.apk`，`com.intsig.camscanner` 7.25.5.2609020000
来源：jadx-core 反编译 `output/jadx-src`，native 符号表提取 `output/_apk_unpack/lib`

## 1. 引擎分层

扫描全能王有**两套并行引擎**，实际运行时会按偏好选择：

| 层 | 类 / 库 | 职责 |
|---|---|---|
| 高层门面 | `com.intsig.scanner.ScannerEngine`（libscannercs.so） | 解码、检测、裁剪、增强、编码的统一入口，参数最完整 |
| 图像结构层 | `com.intsig.camscanner.scanner.ScannerUtils` | 包一层：线程上下文、session 池、滤镜枚举映射、异常兜底 |
| 裁剪 native | `com.intsig.nativelib.PageScanner`（libpagescanner.so） | 边框检测、候选线、透视/去弯裁剪 |
| 增强 native | `com.intsig.nativelib.MagicEnhancer`（libmagicenhancer.so） | 去阴影、去摩尔纹、去手指、魔法增强 |
| 图像工具 native | `com.intsig.nativelib.ImageProcessor`（libimageprocessor.so） | 去模糊、去弯、反色二值化、马赛克 |
| 实时预览 | `com.intsig.scanner.Enhance4DraftEngine`（libenhance4draft.so） | 低质量草稿增强，用于取景框实时预览 |

## 2. 完整处理链路

```
initThreadContext()                          → ctx（每线程一个）
decodeImageS(path[, flags])                  → struct（native 图像句柄）
        ↓
detectImageS(ctx, struct, int[8], detectMode) → 四角坐标
  或 findCandidateLines(ptr, int[400], int[1]) → 候选线段 + 条数
        ↓
trimImageS(ctx, srcStruct, dstStruct, borders, 10, 0)
  ├ 直边文档 → PageScanner.CropDewarpImagePos(2)(ptr/bitmap, borders, sessionId, z)
  └ 曲线文档 → PageScanner.CurveCropDewarpImagePos2(..., curveParam, ...)
        ↓
enhanceImageS(ctx, struct, enhanceMode)       → 按模式分发到不同 native
        ↓
encodeImageS(struct, path, quality[, withMozJpeg])
releaseImageS(struct) / destroyThreadContext(ctx)
```

Bitmap 版本走 `ScannerUtils.dewarpImagePlane*` / `enhanceImageMultiProcess`，逻辑与上面对应的 file 版本一致。

## 3. 关键参数

### 3.1 borders（`int[]`）

长度 8，按 `x0,y0,x1,y1,x2,y2,x3,y3` 存放四个角点，顺序上对应左上、右上、右下、左下。图像有旋转时，走 `PointUtil` 先把角点矩阵变换到旋转后的坐标系，再传给 native。

`detectImageS` 的 `int[8]` 输出同样是这个结构；`findCandidateLines` 的 `int[400]` 是候选线段（每 4 个 int 一条：x1,y1,x2,y2），`int[1]` 返回条数。

### 3.2 detectMode（检测模式）

| 值 | 常量 | 用途 |
|---:|---|---|
| 0 | `DETECT_MODE_ANY` | 任意四边形 |
| 1 | `DETECT_MODE_BIZ_CARD` | 名片 |
| 2 | `DETECT_MODE_PROJECTOR` | 投影幕 |
| 3 | `DETECT_MODE_CREDIT_CARD` | 银行卡 |
| 4 | `DETECT_MODE_BIZ_CARD_ANY` | 名片优先 |
| 5 | `DETECT_MODE_EXPRESS_BILL` | 快递单 |
| 8 | `DETECT_MODE_LARGEST` | 取最大 |
| 9 | `DETECT_MODE_BIZ_CARD_TEST` | 名片测试 |
| 10 | `DETECT_MODE_NORMAL` | **默认，文档** |

### 3.3 enhanceMode（增强模式）

注意这里有**两套编号**，不能混用。`ScannerUtils` 的常量是 UI 层值，`ScannerEngine` 的常量是直接下发给 native 的值。

`ScannerEngine`（native 直传）：

| 值 | 常量 | 含义 |
|---:|---|---|
| 0 | `ENHANCE_MODE_LINEAR` | 原图（旧） |
| 1 | `ENHANCE_MODE_MAGIC` | 魔法增强 |
| 2 | `ENHANCE_MODE_ECONOMY` | 省流 |
| 3 | `ENHANCE_MODE_NOTE` | 笔记 |
| 10 | `ENHANCE_MODE_GRAY` | 灰度 |
| 11 | `ENHANCE_MODE_BW` | 黑白（旧） |
| 12 | `ENHANCE_MODE_BLACKBOARD` | 黑板 |
| 13 | `ENHANCE_MODE_COLOR` | 彩色 |
| 14 | `ENHANCE_MODE_MAGIC_LITE` | 轻量魔法 |
| 15 | `ENHANCE_MODE_COLOR_2` | 彩色（增强） |
| 16 | `ENHANCE_MODE_BW_2` | 黑白（增强） |
| 17 | `ENHANCE_MODE_MAGIC_2` | **魔法增强（当前默认）** |
| 18 | `ENHANCE_MODE_GRAY_2` | 灰度（增强） |
| 19 | `ENHANCE_MODE_BLACKWHITE` | 黑白 |
| 20 | `ENHANCE_MODE_MAGIC_WEAK` | 弱魔法 |
| 51 | `ENHANCE_MODE_BLACKBOARD_REVERSE` | 黑板反色 |

`ScannerUtils` 额外扩展（不直接进 `ScannerEngine.enhanceImageS`，走独立 native）：

| 值 | 常量 | 实际调用 |
|---:|---|---|
| -1 | `ENHANCE_MODE_NO_ENHANCE` | 跳过 |
| -10 | `ENHANCE_MODE_REMOVE_SHADOW` | `MagicEnhancer.deshadowImagePtr(struct, shadowType)` |
| -11 | `ENHANCE_MODE_REMOVE_SHADOW_MAGIC` | `MagicEnhancer.deshadowImagePtrNew(struct, 1/3, sessionId)` |
| -12 | `ENHANCE_MODE_SUPER_FILTER` | 走云端/超滤镜，不是本地 native |
| 110 | `ENHANCE_INVERSE` | `ImageProcessor.ReflectBinaryColorShiftBitmap(bitmap, 1)`（发票反色） |
| 118／119／120／121／122／123 | `ENHANCE_PAD*` | 白板、纸张、反色白板等 pad 模式 |

UI 索引映射 `EnhanceModeMap`：`-1→0, 15→1, 17→2, 10→3, 19→4, 16→5, -10→6, -12→7, 110→110`，未命中默认 `2`（魔法增强）。

### 3.4 shadowType（去阴影前分类）

`MagicEnhancer.SHADOW_TYPE_*`：`1` 默认去阴影、`2` 纸面背景、`3` 魔法、`4` 复杂背景调整、`5` 强去阴影。流程是先用 `classifyShadowTypeBitmap` 分类，再把分类结果作为第二参数传给 `deshadowBitmapNew`。

### 3.5 裁剪分支开关

`PreferenceHelper.cropDewarpOpt` 决定用哪条裁剪路径：

| 值 | 路径 |
|---:|---|
| 1 | `CropDewarpImagePos2`（直边，新版） |
| 2 | `CurveCropDewarpImagePos2`（曲线文档，带 `curveParam`） |
| 其他 | `CropDewarpImagePos`（旧版） |

曲线参数由 `SessionIdPoolManager.m30993OO0o0()` 取，用完必须 `m30990O8ooOoo()` 归还，否则 session 泄漏。

## 4. 对 PocketScan 的可复用结论

1. **处理顺序固定**：解码 → 检测 → 裁剪 → 增强 → 编码。PocketScan 现在是 CameraX 拍照后直接 Bitmap 裁剪，与这个顺序一致，不需要改架构。
2. **四角坐标用 `int[8]` 传递**，与 PocketScan 的 `List<PointF>` 等价，转换成本极低。
3. **增强模式里真正有差异的是 6 个**：原图(15)、魔法(17)、灰度(10)、黑白(19)、白黑(16)、去阴影(-10)。其余多为 pad/黑板/发票场景，PocketScan 当前只要原图/黑白/增强三档，属于子集。
4. **去阴影是独立 native，不在 enhanceImageS 里**：`-10` 直接走 `MagicEnhancer.deshadowImagePtr`。PocketScan 若要做"增强"，正确做法是先把"魔法增强"和"去阴影"拆成两个操作，而不是塞进同一个滤镜枚举。
5. **曲线文档裁剪是单独的 API 族**（`CurveCropDewarpImagePos*`），需要 sessionId + curveParam；PocketScan 当前只做直边四角透视，`CropDewarpImagePos2` 的等价实现就是 `Matrix.setPolyToPoly`。
6. **native 依赖不可移植**：`libpagescanner.so` / `libmagicenhancer.so` 只提供 arm64-v8a，且与 `libscannercs.so` 存在内部依赖。PocketScan 只复用 API 设计与参数语义，算法仍用自己的 OpenCV 实现。

## 5. 实时检测管线

拍摄界面的边框跟随由 `capture/preview` 包承担，与拍照后的处理链路完全独立。

```
CameraX YUV 帧 (NV21, w*h*3/2)
   ↓ DetectPreviewBorderHandle
DetectFrameBorder / DetectBorderYUV（直线）
DetectCurveBorder（曲线）
   ↓ detectBorderModeIoU 裁决
抖动过滤 + 边框历史 → 画到预览
   ↓
AutoCaptureHandle 状态机 → 自动快门
```

### 5.1 帧间隔控制

`AutoDrawBorderHandle.mo36301o00Oo()` 里不是每帧都检测：

- 跳过帧数 = `基准间隔 × CaptureModePreferenceHelper.O8()`
- 检测跑在单线程池 `workbench_find_border`，主线程只做 UI 更新
- `DeviceStabilityDetector` 判定设备晃动时直接跳过检测，避免抖动期间误检

### 5.2 双路检测与裁决

`DetectPreviewBorderHandle.m36368O8o08O()`：

1. `detectFrameBorder` 得到直线四边形
2. `detectCurveBorder` 得到曲线边框（点数由 `PreferenceHelper.m93156o8OO00o()` 决定）
3. `PageScanner.detectBorderModeIoU(点数, 曲线结果, 直线结果, w, h, IoU阈值, 曲线结果码)`
4. 返回值 `2` 表示采信曲线边框，否则采信直线边框

### 5.3 防抖参数

`DetectPreviewBorderHandle` 构造时传入：

| 参数 | 值 | 用途 |
|---|---|---|
| 抖动阈值 | `5dp` 转 px 的平方 | 单点位移平方和超过才更新，避免边框跳动 |
| 边框稳定阈值 | `7 × 7 = 49` | `isSameBorder` 判断前后两帧边框是否算同一位置 |

### 5.4 自动拍摄状态机

`CachePreviewData` 维护 **5 帧**环形缓冲，每帧存 8 个坐标。所有判定都基于这 5 帧：

| 方法 | 判定 |
|---|---|
| `m3635580808O(n)` | 5 帧齐全，且每帧与均值坐标的偏差都 ≤ n px → 稳定 |
| `m36353OO0o0(w,h)` | 5 帧中至少 4 帧的边框宽或高 ≤ 画面 50% → 离太远 |
| `m36357o00Oo(w,h)` | 5 帧中至少 4 帧 ≥ 50% → 距离合适 |
| `m36358888(w,h)` | 缓存里全是全屏边框 → 没找到文档 |

状态迁移（`AutoCaptureActionFactory`）：

```
SEARCH ──稳定(≤7px)且持续500ms──> DO_NOT_MOVE
   │                                   │
   │ 超过10s                           │ 持续稳定(≤10px) 800ms
   ↓                                   ↓
NOT_FIND ──边框有效──> SEARCH      AUTO_CAPTURE（触发快门）
   ↑
边框太小(<50%) ──> CLOSER ──变大──> SEARCH
```

时间常量：动作最小间隔 1000ms，SEARCH 内需额外稳定 500ms，DO_NOT_MOVE 到拍照需 800ms，NOT_FIND 超时 5s，SEARCH 超时 10s。

## 6. 对 PocketScan 的落地建议

1. **实时检测可以按"跳帧 + 5 帧稳定性"实现**：不需要每帧都跑 OpenCV，`DocumentEdgeDetector` 的处理成本约为每帧几十毫秒，按 3~5 帧检测一次足够。
2. **防抖用位移平方和阈值**，比"直接覆盖上一帧"体验好得多；5dp 是个合理的起点。
3. **自动拍摄的判定成本很低**，核心就是 5 帧缓冲 + 偏差比较 + 计时器，不依赖 native，可以直接用 Kotlin 复刻。
4. **"离太远"提示用 50% 画面占比**作为分界线，这是扫描全能王的实际阈值。

## 7. native 侧：DetectFrameBorder 算法还原

Ghidra 12.2 分析 `libpagescanner.so`（arm64，12.6MB，符号已 strip，仅保留 JNI 导出）。

### 7.1 调用链

```
Java_..._PageScanner_DetectFrameBorder(JNIEnv*, jobject, byte[] yuv, int w, int h, int[] out, int session, int mode)
  │  session 必须 1..10，对应全局槽位 (&DAT_00d18370)[session-1]
  ├─ GetByteArrayElements(yuv)
  ├─ documentCrop(session, yuv, w, h, out, mode, 0, 0, 0)   // 0x1a8528，真实实现
  │    ├─ pagescan::getMatfromData(yuv, w, h, ...)          // NV21 → cv::Mat
  │    ├─ if (isCardCut) pagescan::cardCut(session, mat, out, 0)
  │    └─ 否则 resize → cardCut(session, mat, out, 1)
  │         ├─ [分支A] InferNet::to_tensor → InferNet::forward (MNN)
  │         │            └─ MNN::Tensor 取输出热力图
  │         ├─ [分支B] findLines_EDLine           // EDLines 直线检测
  │         │            ├─ FUN_001a3e04           // 线段分组
  │         │            └─ FUN_001a671c           // 四边形拟合
  │         │                 └─ reSortPointsClockWise  // 角点顺时针排序
  │         ├─ adjustCorners(padding, corners)     // expand_polygon 外扩
  │         └─ SinglePageSet::addCurrentFrame(rect)  // 返回 1 = 稳定
  ├─ 输出坐标叠加 ROI 偏移 *(int*)(session+0x14/0x18)
  └─ SetIntArrayRegion(out, 0, 8)
```

### 7.2 关键结论

**不是纯几何算法，而是神经网络 + 传统方法的混合。**

- `cardCut` 直接依赖 `InferNet::to_tensor` / `InferNet::forward` 和 `MNN::Tensor`，说明边框检测走的是 MNN 推理（对应 APK 里的 `libMNN.so` 和 assets 中的模型）。
- 传统分支用 **EDLines**（Edge Drawing Lines）：先边缘绘制再做最小二乘直线拟合，比 Hough 变换快一个数量级，适合实时预览。
- 两条分支都汇合到 `adjustCorners` 和 `SinglePageSet::addCurrentFrame`。

**多帧稳定性在 native 侧也有一层。** `SinglePageSet::addCurrentFrame` 维护跨帧的矩形集合，返回 1 表示已经收敛。这与 Java 层 `CachePreviewData` 的 5 帧缓冲是两层独立的平滑：一层在 native（矩形级），一层在 Java（UI 级）。

**角点会主动外扩。** `adjustCorners` 调 `pagescan::expand_polygon`，把拟合出的四边形每条边向外平移一个 `padding`，避免裁掉纸张边缘。

**检测前先 resize。** `cardCut` 入口处有 `cv::resize(..., 3)`，把大图缩到网络/算法的工作尺寸，输出坐标最后再按 ROI 偏移映射回原图。

### 7.3 对 PocketScan 的启发

1. PocketScan 现有 [DocumentEdgeDetector.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/core/imaging/DocumentEdgeDetector.kt) 用的是 Canny + 轮廓 + 多边形逼近，属于"边缘→轮廓→四边形"路线；扫描全能王用的是"边缘→直线段→分组→四边形"，对**弱边缘、弯曲、局部遮挡**更鲁棒。
2. OpenCV 自带 `FastLineDetector`（EDLines 的实现），可以低成本替换掉现有的 Canny+approxPolyDP 路线。
3. `expand_polygon` 的外扩补偿值得抄：拟合出的四边往往压在文字上，外扩 1%~2% 能明显减少裁切损失。
4. 神经网络这一路不建议复刻：需要模型、MNN 运行时和大量标注数据，投入产出比低。
