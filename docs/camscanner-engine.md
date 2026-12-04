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

## 8. 拍摄质量检测

拍照后立即做一轮质量检查，命中问题就提示重拍。入口在 `ImageScannerViewModel.m51581o`，检测实体分四类，都由 native 提供能力。

### 8.1 检测项

| 检测项 | Kotlin 入口 | native 调用 | 关键参数 | 输出数组 |
|---|---|---|---|---|
| 手指（旧） | `ImageDetectUtils.m93965080` | `MagicEnhancer.fingerDetectPtrOld(ptr, int[400], int[1], session)` | session 由池分配 | `int[400]` + 数量 |
| 手指（V2） | `ImageDetectUtils.O8` | `MagicEnhancer.fingerDetectPtr(ptr, int[2000], int[1], int[100], session)` | 最多 100 个区域 | `int[2000]` + `int[1]` + `int[100]` |
| 杂物 | `ImageDetectUtils.Oo08` | `MagicEnhancer.zawuDetectPtr(ptr, int[400], int[1], session, 0.2f)` | **置信度 0.2** | `int[400]` + 数量 |
| 摩尔纹 | `ImageDetectUtils.m93964o0` / `m93968888` | `OctopusClassifier.getMoireClassifyPtr/Bitmap` | session 由池分配 | 分类结果 |

手指 V2 的 `int[100]` 是每个手指区域占一个槽位，`int[2000]` 存每个区域的轮廓点，说明它支持**多指同时出现**。

### 8.2 触发时机

```java
// 拍照回调里
if (超清滤镜可用 && 已开启) {
    if (detectLitter().hasLitter())      提示重拍;   // 杂物
    else if (detectFinger() != null)     提示重拍;   // 手指/摩尔纹
} else if (超清滤镜可用) {
    if (detectFinger() != null)          提示重拍;
}
```

检测跑在拍照完成之后、保存之前，命中就中断保存流程并弹提示，用户可以选择重拍或继续。

### 8.3 结果结构

- `DetectFingerResult`：`result`（native 返回码）、`fingerNum[0]`（数量）、`fingerPos`（位置）、`detectOptions`（10=旧版，11=V2）、`costTime`
- `DetectLitterResult`：`result`、`hasLitter()`、`litterCount`、位置数组
- `DetectMoireResult`：分类结果 + 耗时
- `LitterResultHandler` 额外维护 `imageSize` 和 `rotation`，用 `getXYPercent()` 把检测点换算成画面百分比，方便在预览上打标记

### 8.4 对 PocketScan 的启发

1. 这四项都依赖 native 模型，**不能直接复用**。但"拍照后立刻检测、命中就提示重拍"这个交互模式完全可以照搬。
2. PocketScan 可以用 OpenCV 做简化版：
   - **模糊检测**：拉普拉斯方差，低于阈值判为模糊（openCV `Laplacian` + `meanStdDev`，10 行代码）
   - **反光检测**：高亮区域占比，`inRange` 取 V>250 且 S<30 的区域，面积超过 5% 提示
   - **手指检测**：肤色区域检测（YCrCb 空间 Cr/Cb 范围），命中且在纸张内就提示
3. **杂物检测的阈值是 0.2**，比一般检测的 0.5 低很多，说明它宁可多报也不漏报——重拍提示对误报的容忍度高于漏报。
4. 检测结果带位置（`int[400]`）而不是只有布尔值，是为了能在预览上画出问题区域。PocketScan 如果只做文字提示，可以先不实现位置。

## 9. 透视矫正 / 去弯曲

### 9.1 JNI 入口族

`CropDewarpImagePos*` 共 8 个变体，按「输入载体 × 输出方式」组合：

| 输入 | 输出 | 方法 |
|---|---|---|
| Bitmap | 原地修改 | `CropDewarpImagePos(2)` |
| 文件路径 | 写回文件 | `CropDewarpImagePosFile(2)` |
| native 指针 | 新指针 | `CropDewarpImagePosPtr(2)` |
| native 指针 | 原地修改 | `CropDewarpImagePosPtrInplace(2)` |

带 `2` 后缀的是新版，不带的是旧版。Java 层通过 `PreferenceHelper.cropDewarpOpt` 选择：`1` 走新版，`2` 走曲线版，其他走旧版。

### 9.2 实现路径

反编译可见两条：

`CropDewarpImagePos_new` @0x1ae924 的调用链：

```
dewarp_process_new @0x1bc9c8
  ├─ get_warp_mat @0x1baa34
  │    ├─ InferNet::to_tensor_dewarp()      // 独立去弯模型
  │    ├─ InferNet::forward()               // MNN 推理
  │    └─ GaussianBlur / meanStdDev          // 后处理与归一化
  ├─ minMaxLoc                               // 找最大位移，确定输出尺寸
  ├─ resize
  └─ split / merge / absdiff / operator-     // 位移场计算
```

**去弯曲同样是神经网络驱动的**：`get_warp_mat` 里能看到 `PTR_dewarp_net_00d14fa8`，这是一个与边框检测模型不同的独立网络，输出的是逐像素或网格化的位移场，再由 OpenCV remap 应用。

旧版 `CropDewarpImagePos` 在二进制里没有独立函数符号（很可能被内联或别名到同一实体），无法确认是否走纯几何。

### 9.3 结论与替代方案

**扫描全能王最核心的两项画质能力都依赖模型**：边框检测（`cardCut`）和去弯曲（`dewarp_process_new`）。这两个模型都不随 APK 公开，复刻成本极高。

PocketScan 可选的路线，按实现成本排序：

1. **保持现状**：四角 `polyToPoly` 透视变换。直边文档够用，弯曲书页会失真。
2. **曲线边缘 + 网格 remap**：用 `findCandidateLines` 类似的思路检出页面上下曲线，沿曲线等距采样生成 remap 表，把曲线拉直。不依赖模型，但假设页面只在纵向弯曲。
3. **圆柱面假设**：估计页面曲率半径，用柱面展开公式做映射。数学清晰，但对折痕、多方向弯曲无效。
4. **训练自己的去弯模型**：需要大量标注数据，投入产出比低。

对个人自用的场景，方案 2 的收益最大：能救回大部分书页弯曲，实现量在 200 行左右（曲线检测 + remap 表生成）。

### 9.4 可借鉴的工程细节

- **输出尺寸由位移场决定**：`minMaxLoc` 找最大位移后 `resize`，避免矫正后画面被裁掉或留黑边。
- **分通道处理**：`split` / `merge` 说明位移场可能按通道独立计算，或对彩色图像做了通道级校正。
- **高斯模糊用于平滑位移场**：模型输出的位移场往往有噪声，`GaussianBlur` 先软化再使用，避免矫正后出现条纹。

### 9.5 PocketScan 的实现

按上面方案 2 落地，代码在 [CurveRectifier.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/core/imaging/CurveRectifier.kt)。

流程：透视矫正后 → 白纸掩码 → 逐行取左右边缘 → 剔除离群 → 平滑 → 生成 remap 表 → `Imgproc.remap` 拉直。

关键阈值：

| 参数 | 值 | 作用 |
|---|---|---|
| 分析长边 | 900px | 边界检测的尺寸 |
| 行跨度下限 | 50% 宽度 | 过滤画面顶/底的边界行 |
| 离群容差 | 15% 宽度 | 剔除阴影导致的边缘内缩 |
| 弯曲上限 | 25% 宽度 | 超过视为检测失败 |
| 平滑跳变上限 | 6px | 平滑后仍跳变说明曲线不可信 |
| 有效行下限 | 60% | 低于此比例放弃矫正 |

合成弯曲书页验证：左右边缘各偏移 55px（4.5% 宽度），矫正后左右边界方差降为 0，完全拉直。真机不弯的文档走安全回退或恒等映射，不会变形。

## 10. 图片编码质量策略

最终存盘的 JPEG 质量不是固定值，走三级决策（`Const.m91324o00Oo(int[] size)`）：

```
1. 服务端下发过压缩质量（JPEGCompressFactorUtil 生效）
      → 用下发值（KEY_JPEG_COMPRESS_ANDROID_VIP / NOVIP）
2. 用户手动设置过
      → 用 PreferenceHelper 的值
3. 都没有
      → 像素数 ≤ 200 万：70
        像素数 > 200 万：60
```

`JPEGCompressFactorUtil` 的开关 `m29346o00Oo()` 只在两个条件下打开：分享图片清晰化功能开启，或服务端配置 `compression_quality_optimize == 1`。没有网络配置时，完全走第 3 条。

### 10.1 其他场景的硬编码质量

| 场景 | 质量 | 出处 |
|---|---|---|
| 缩略图 | 80 | `ISImageEnhanceHandler` |
| 普通页面存盘 | 60 / 70 | `Const.m91324o00Oo` |
| 长图预览 | 95 | `LargeScanPreviewViewModel` |
| 长图拼接中间态 | 90 | `SuperFilterEngine` |
| 裁剪后临时文件 | 75 | `ScannerUtils.trimImageF` |
| 超清滤镜回传 | 90 | `SuperFilterEngine` |
| 名片扫描 | 85 | `GreetCardProcessTask` |

### 10.2 为什么默认质量这么低

60 和 70 是按**像素总量**而非主观画质选的：200 万像素（约 1600×1200）以下的图，70 质量问题不大；超过 200 万后，人眼对压缩损失的感知下降，但文件体积线性增长，所以直接压到 60。

实测文档图片在 60 质量下文字仍然可读，这是扫描全能王 PDF 体积控制的关键。

### 10.3 对 PocketScan 的影响

当前 [ImageStore.savePage](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/core/data/ImageStore.kt#L15-L21) 固定用 **92**，比扫描全能王高出一大截。以一张 3000×4000 的文档为例，92 质量的 JPEG 约 1.5~2.5MB，60 质量约 500~700KB，差 3 倍左右，但对文字辨识的影响很小。

建议改成按像素动态取值：

| 像素数 | 建议质量 |
|---|---|
| ≤ 200 万 | 75 |
| 200 万 ~ 800 万 | 65 |
| > 800 万 | 60 |

PocketScan 的文档扫描都带文字，适当压一点不会影响 OCR 和阅读，但 PDF 体积能降一半以上。

## 11. OCR 链路

### 11.1 引擎 API

`com.intsig.nativelib.OCREngine`（libOCREngine.so）只有三个 native 方法：

```java
LoadModel(String modelPath, int language)          // 加载语言模型
RecognizePage(long imagePtr, Polygon[] regions, int[] options, int mode) → OCROutput
ReleaseModel()                                      // 释放
```

识别是「图像指针 + 区域 + 选项」三个入参，返回结构化结果，不落盘。

### 11.2 语言与模式

52 种语言，编号是固定枚举：

| 编号 | 语言 | 编号 | 语言 |
|---|---|---|---|
| 0 | WorldWide（混合） | 1 | 简体中文 |
| 2 | 繁体中文 | 3 | 日文 |
| 4 | 韩文 | 5 | 英文 |
| 6 | 法文 | 8 | 德文 |
| 44 | 西班牙文 | 45 | 俄文 |

识别模式（`ISUserOpt_*`）：

| 值 | 模式 | 用途 |
|---:|---|---|
| 0 | `DetAndRec` | 检测 + 识别，最常用 |
| 1 | `DetOnly` | 只检测文字区域 |
| 2 | `FastMode` | 快速模式 |
| 3/4/5 | `Top50/Top30/Top15` | 限制识别行数，用于重识别 |
| 6 | `RecOnly` | 只识别（区域已知） |
| 101 | `CSSpec` | 扫描全能王专用模式 |

实际调用里 `101` 和 `6` 出现频率最高：`101` 是整页识别，`6` 用于手写批注这类已知区域的重识别。

### 11.3 输出结构

```
OCROutput
  ├─ layoutLines: LayoutLine[]      // 布局行，每行含 LineItem[]
  ├─ pageDirection: int             // 页面方向，用于自动纠正
  ├─ textArea: float                // 文字区域占比，用于判断是否纯文本页
  ├─ title: String                  // 引擎给出的标题建议
  └─ detTimeCost / recTimeCost / dirTimeCost / totalTimeCost
```

`pageDirection` 和 `title` 是两个容易被忽略的输出：前者可以直接用来旋转摆正的页面，后者配合 `TAGEngineV2.ClassifyTitle` 做文档命名。

### 11.4 模型按需下载

APK 里**没有** OCR 模型。`assets` 下只有 barcode 的 tflite，OCR 模型 `mobile_ocr.data` 由 `UpdateNativeFileControl` 在运行时下载。

对应的 `libOCREngine.so` 只有 1.35MB——纯推理代码，模型全部外置。这也是为什么安装包能控制体积。

### 11.5 业务层结构

```
ocrapi/
  ├─ OCRUtil                    结果转换、行合并、坐标映射
  ├─ LocalOcrEngine             识别调度，管理模型加载/释放
  ├─ task/AbstractLocalOCRTask  异步任务基类
  └─ SilentLocalOCRTask         静默 OCR（后台识别，用于智能命名）
```

识别本身跑在独立线程/进程，UI 只拿结果。

### 11.6 对 PocketScan 的建议

OCR 模型无法复用，需要替代方案：

| 方案 | 优点 | 缺点 |
|---|---|---|
| **ML Kit Text Recognition** | 免模型、中文支持好、集成简单 | 需要 Google Play 服务（国内设备不可用） |
| **PaddleOCR mobile** | 完全本地、中文强、模型可打包 | 模型约 10MB，需自己封装 JNI |
| **Tesseract** | 开源、离线 | 中文效果一般，包体大 |

对国内个人自用场景，**PaddleOCR mobile** 是唯一可靠选择。它的 `mobile_ocr` 模型实际就是这类方案的典型形态。

落地路径（如果要接）：

1. 先做「不可搜索的 OCR」：识别 → 显示文字 → 复制/分享。这部分只需要 OCR 结果，不碰 PDF。
2. 再做「可搜索 PDF」：在图片上叠加不可见文本层。Android 的 `PdfDocument` 不支持文本层，需要切换到 PDFBox 或自建 PDF 生成。
3. 坐标映射是关键：OCR 输出的坐标是原始图像坐标系，叠加文本层前必须经过裁剪、旋转、缩放的三级变换。

## 12. PDF 文本层

### 12.1 引擎

`com.intsig.pdfengine.PDF_Engine`（libpdfengine.so）是一个完整的 PDF 生成器，基于 PDFium 的写出能力封装。核心 API：

```java
createCanvas(context, path, width, height)   // 建页面
drawImage(path, x, y, w, h)                  // 铺扫描图
setFont(fontPath, size)                      // 选字体
drawText(text, x, y, size, mode)             // 写字
setTextRenderingMode(mode)                   // 文字渲染模式
newPage(width, height)                       // 翻页
save2PdfFile()                               // 落盘
releaseCanvas()
```

### 12.2 可搜索 PDF 的做法

关键就是 `setTextRenderingMode(INVISIBLE)`，对应常量值 **3**。流程：

```
1. createCanvas(path, pageW, pageH)
2. drawImage(scanJpg, 0, 0, pageW, pageH)      // 扫描图铺满整页
3. setTextRenderingMode(3)                      // 文字不可见但可被搜索/选中
4. 对每个 OCR 文本块：
     setFont(font, 字号)
     drawText(text, x, y, size, mode)           // 坐标用 PDF 坐标（左下原点，单位 pt）
5. save2PdfFile()
```

图像照常显示，文字层不可见但被 PDF 阅读器索引，这就是「可搜索 PDF」的全部原理。

### 12.3 渲染模式常量

完整的一套 PDF 标准渲染模式（`setTextRenderingMode` 的入参）：

| 值 | 常量 | 效果 |
|---:|---|---|
| 0 | `FILL` | 填充（默认可见） |
| 1 | `STROKE` | 描边 |
| 2 | `FILL_THEN_STROKE` | 填充 + 描边 |
| **3** | **`INVISIBLE`** | **不可见，但仍可搜索/选中** |
| 4 | `FILL_CLIPPING` | 填充并裁剪 |
| 5 | `STROKE_CLIPPING` | 描边并裁剪 |
| 6 | `FILL_STROKE_CLIPPING` | 填充描边并裁剪 |
| 7 | `CLIPPING` | 仅裁剪 |

### 12.4 页面尺寸与字体

- `setPPI(float)` 控制图像到页面尺寸的换算。扫描件通常按 A4 210×297mm 落页，图像按 DPI 缩放。
- `BaseEmbededFonts` 是 PDF 14 个标准字体（Courier / Helvetica / Times 各 4 种 + Symbol + ZapfDingbats），无需嵌入字体文件，体积最小。
- 中文必须 `loadFont(path, true)` 加载外部字体文件，因为标准 14 字体不含 CJK。
- `getCharBox / getCharWidth / getStringWidth / getTrimStringNum` 用于文字度量，做自动换行和居中排版。

### 12.5 其他能力

| API | 用途 |
|---|---|
| `addLinkRegion(url, x, y, w, h, type)` | 给区域加超链接 |
| `drawLinkText(text, x, y, mode, url)` | 带链接的文字 |
| `addNote(content, x, y, w, h)` | PDF 注释 |
| `setPassword(userPwd, ownerPwd)` | 加密 |
| `setProperties(title, author, subject, keywords, creator, producer)` | 元数据 |
| `setFillColor` / `setStrokeColor` / `setLineWidth` / `drawRect` / `drawLine` | 矢量绘制（水印、页码、边框） |

### 12.6 对 PocketScan 的建议

Android 自带的 `PdfDocument` **不支持文本层**（只能画位图），所以要做可搜索 PDF 必须换方案：

| 方案 | 说明 |
|---|---|
| **PDFBox-Android** | 最直接。`PDPageContentStream` 支持 `setRenderingMode(RenderingMode.NEED_APP_RENDER)`，等价于不可见文本层 |
| **iText 7** | 功能全，但 AGPL 授权，个人自用可接受 |
| **自拼 PDF** | 纯文本 PDF 格式不复杂，可以手写 xref + Contents 流，但字体嵌入是难点 |

对 PocketScan 来说，**PDFBox-Android** 是合理选择：Apache 2.0、体积适中、API 清晰。

需要处理的两个坑：

1. **坐标系**：PDF 原点在左下角，单位是 pt（1/72 英寸）；Bitmap 和 OCR 坐标都是左上原点像素。转换公式 `pdfY = pageHeight - pixelY * (pageHeight / imageHeight)`。
2. **中文字体**：必须嵌入 TTF，且要子集化，否则一个完整中文字体 10MB+ 会让 PDF 暴涨。

## 13. 增强 / 调色流水线

### 13.1 落盘后的固定顺序

拍照或裁剪完成后，`ISImageEnhanceHandler` 按固定顺序处理一页，中间结果都放在同一个 imageStruct 上：

```
decode / trim-dewarp（含旋转处理）
   ↓ 页面场景分类（OctopusClassifier）→ PageSceneResult
   ↓ 增强 enhanceImageS（仅 getEnhanceIndex(mode) > 0 时）
   ↓ rotateAndScaleImageS(struct, rotation, 1.0f)
   ↓ adjustImageS(ctx, struct, brightness-50, contrast-50, detail)
   ↓ encodeImageS（动态质量，见第 10 节）
```

| 步骤 | Java 入口 | native |
|---|---|---|
| 页面分类 | `ScannerUtils.getPageScene` | `OctopusClassifier.initSceneClassify/classifyImage` |
| 增强 | `ScannerUtils.enhanceImageS` | `MagicEnhancer.*` 或 `ScannerEngine.enhanceImageS` |
| 旋转 | `ScannerEngine.rotateAndScaleImageS` | libpagescanner |
| 调色 | `ScannerEngine.adjustImageS` | libpagescanner |
| 编码 | `ScannerEngine.encodeImageS` | libpagescanner（可走 mozjpeg 128 位） |

细节：

- 缩略图走同一顺序的轻量分支（`ISImageEnhanceHandler` 858 行附近），大小图共用一个线程上下文。
- `brightness` 默认 50、`contrast` 默认 50、`detail` 默认 100；三者全默认时跳过 adjust，避免无谓损失。
- `adjustImageS` 收到的是**相对值**：`brightness - 50`、`contrast - 50`，而 `detail` 原样传入。
- `rotation` 为 0 才跳过旋转；旋转与裁剪的顺序可以互换，代码里按 `rotation % 90 == 0` 分支处理。
- `ImageProgressClient` 依次上报 `enhance_image → rotate_scale_image → adjust_image → encode_image`，单步超时阈值默认 4500ms（`ImageScannerEngine.OoO8()`）。

### 13.2 增强分派规则

`ScannerUtils.enhanceImageS(...)`（1222 行）才是真正的分派点，不是简单地把 mode 透传给引擎：

| enhanceMode | 实际调用 | 说明 |
|---:|---|---|
| -10 | `MagicEnhancer.deshadowImagePtr(ptr, shadowType)` / `deshadowBitmap(bitmap, shadowType)` | 普通去阴影，shadowType 来自预分类 |
| -11 | `deshadowImagePtrNew` / `deshadowImagePtr2(ptr, shadowType, sessionId)` | 魔法去阴影，必须带 sessionId |
| 110 | `ImageProcessor.ReflectBinaryColorShiftBitmap(bitmap, 1)` | 票据反色，只有 Bitmap 通道有实现 |
| -12 | 不在此处理，`SuperFilterEngine` 提前拦截 | 超清滤镜 |
| 其他 | `ScannerEngine.enhanceImageS(ctx, struct, mode)` | 像素级滤镜（魔法/灰度/黑白/彩色…） |

`-11` 的 shadowType 规则与 `-10` 不同：`smallImage ? 1 : 3`，即小图按"默认"、大图按"魔法"处理；`-10` 则使用 `classifyShadowType` 的 1~5 分类结果。

### 13.3 新旧去阴影模型开关

`ScannerPreferenceHelper.isUsingNewMagicDeShadow()`：

```java
int level = PreferenceHelper.OOo88OOo();      // 设备档位
return level != 2 && (level == 3 || AppConfigJsonUtils.enhance_with_sharpen == 1);
```

- 为 true：走 `*New` 系列（`deshadowImagePtrNew` / `deshadowBitmapNew`），并从新模型 session 池取 id；
- 为 false：走 `deshadowImagePtr2` / `deshadowBitmap2`，用普通 session 池；
- session 必须成对释放（`m310010000OOO` / `m31012oOO8O8`），否则并发增强会互相抢模型；
- 低端机档位为 2 时强制关闭新模型，说明新模型对内存/算力有硬性要求。

### 13.4 页面场景分类

- 入口 `OctopusClassifier.initSceneClassify(cpuCount)` → 回调里 `classifyImage(sessionId)` → `resId`
- 封装成 `PageSceneResult(resId, costTime, result)`，内置错误码：`-1000` 失败、`-998` 无需分类、`-999` 等待中
- 用途：拍照后分类、OCR 自动命名（`OcrRenameManager` + `getNameProposal`）、决定默认滤镜
- 模型不随 APK 发布，属于按需下载资源

### 13.5 超清滤镜（-12）

- 优先服务端：`SuperFilterEngine.saveSuperFilterImage` 上传原图，回包直接写回本地文件
- 本地兜底：`ScannerUtils.saveSuperFilterLocal` → `MagicEnhancer.ImageSilverBulletFile(src, dst, 1, flag, 1)`
- 返回值：`0` 成功、`1` 无网络、`2` 回包写入失败、`3` 请求异常/超时、`4` 额度用尽（HTTP 406 + 余额错误码）
- 服务端失败会递归回退到普通增强，不会让整页处理失败
- 上传前按 `JPEGCompressFactorUtil` 压到质量阈值（无配置时 75），并用 `ExifUtil` 检查 EXIF 质量，避免重复压缩

### 13.6 同批 so 里的其他能力

| API | 用途 |
|---|---|
| `ImageProcessor.deblurPtr/Bitmap/File` | 去模糊 |
| `ImageProcessor.getEdgeBitmap/File(threshold=40, mode=2, int[4], int[4])` | 高光/边线检测（票据左右边、白板边） |
| `MagicEnhancer.fingerDetect*` | 手指遮挡检测 |
| `MagicEnhancer.zawuDetect*(阈值 0.2)` | 杂物/污渍检测 |
| `MagicEnhancer.MoireMaskExtract*` | 摩尔纹掩码提取 |
| `Enhance4DraftEngine.enhanceImageS(ptr)` | 预览草稿增强；支持 YUV420SP(6/7)、RGBA(3)、GRAY(4)、RGB888(8) |
| `ImageProcessor.mosaic*` | 马赛克（隐私遮挡） |
| `ImageProcessor.ReflectBinaryColorShift*` | 二值反色（发票/黑板） |

### 13.7 对 PocketScan 的落地建议

按收益排序：

1. **滤镜拆成"增强"和"去阴影"两个独立操作**：CamScanner 本来就是两个 native 入口，合并进一个枚举会导致参数语义混乱。
2. **魔法增强（等效 17）**：灰世界白平衡 + CLAHE（clip 2.0~3.0）+ 轻度 unsharp mask，OpenCV 约 40 行。
3. **黑白（等效 19）**：不要只用全局 Otsu，改用 `adaptiveThreshold`（块 31~51、C 10~15）+ 3×3 中值去椒盐，再按纸张亮度决定是否反色。
4. **去阴影（等效 -10）**：取亮通道 → 大核高斯/形态学闭运算估背景 → 原图除以背景再拉伸；背景估计核必须大于文字间距。
5. **调色**：把 `brightness/contrast/detail` 映射到 `convertScaleAbs` + `unsharp mask`，默认不调，避免二次劣化。
6. **不做超清滤镜**：服务端闭源，本地 `ImageSilverBullet` 也是模型，投入产出比低。
7. **页面分类用启发式即可**：横竖线占比判表格、文字行数判文档、颜色数判 PPT，只用于自动命名/默认滤镜，不做硬判断。

### 13.8 PocketScan 的实现

按上面的建议落地在 [PhotoEnhancer.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/core/imaging/PhotoEnhancer.kt)：

| 滤镜 | 流程 |
|---|---|
| 魔法增强 | 灰世界白平衡 → LAB 亮度通道 CLAHE（clip 2.5、8×8）→ 反锐化掩模（1.35 / σ=1.2） |
| 黑白 | 灰度 → 3×3 中值去噪 → 高斯自适应阈值（块 51、C 12） |

- 统一先把长边压到 1600 再处理，完成后还原原始尺寸，避免大图在手机上耗时过长；
- 与 [ShadowRemover.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/core/imaging/ShadowRemover.kt) 保持独立，对应 CamScanner "增强"与"去阴影"两个入口；
- 编辑器预览仍用 ColorMatrix 近似，真正处理在保存时执行。

## 14. 长图拼接（LargeScan）

### 14.1 产品形态

不是"连拍多张再拼"，而是**连续录制**：相机预览帧持续送给拼接引擎，边录边挑清晰关键帧；结束录制后跳转 loading 页执行拼接，再进入裁剪/预览页保存为文档。

```
预览 YUV 帧 → 清晰关键帧筛选（落盘 jpg）→ 拼接 → 旋转/裁剪 → 保存文档
```

- 默认最长录制 30 秒（云端 `max_scan_time` 可调），到时自动停止；
- 关键帧上限按预览宽度计算：≤1920px 为 35，≥3840px 为 25，中间线性插值（云端 `fps_cap_1080p` / `fps_cap_4k`），主要展示在"关键帧 X/上限"；
- 录制结束后引擎所有权移交给 `LargeScanStitchLoadingActivity`，拼接过程可取消。

### 14.2 Java 侧采样与调用时序

核心在 `LargeScanEngineImpl`，所有帧在独立线程 `LargeScanEngineThread` 串行处理：

| 步骤 | 调用 |
|---|---|
| 初始化 | `CreateImageStitchStateV2()` 得到 state |
| 记录起始帧 | `initKeyFrameExtractorStateV2(state, yuv, w, h, 0.7, outDxDy)` |
| 挑关键帧 | `extractclearKeyFrameV2(state, yuv, w, h, outDxDy, path) >= 1` 采信 |
| 关键帧落盘 | `temp_frame_%03d_extract_WxH_dx_dy.jpg`，JPEG 质量 90 |
| 最后一帧 | `saveLastFrameV2(...)` → `temp_last_frame.jpg` |
| 开始拼接 | `CreateCancelSessionV2()` 得到 session |
| 执行拼接 | `StitchMultiImagesFileV2(state, session, 60, keyFrames[], outputPath)` |
| 输出旋转 | `rotateAndScaleImageS` 按拍摄方向旋转，重编码质量 95，并清 EXIF orientation |
| 取消 / 释放 | `CancelStitchSessionV2`、`ReleaseStitchSessionV2`、`ReleaseImageStitchStateV2` |

- 输入帧是 CameraX 的 NV21（`YuvImage` type 17），关键帧由 native 判定"清晰 + 有足够位移"后才落盘；
- 拼接结果码 `-5` 表示用户取消，Java 侧按取消分支处理；
- `StitchMultiImagesFileV2` 的第三个参数 `60` 从签名无法确认语义（native 无参数名），结合关键帧量级更可能是质检阈值/最大帧数，暂不下结论。

### 14.3 native 算法还原（ImageStitchSilverBullet）

从 `libpagescanner.so` 的符号和字符串可以直接还原模块结构：

- 源码路径：`imagestitchsilverbullet/src/MultiImages.cpp`、`ImageData.cpp`；
- 版本串：`v0.1.2_dewarp_try_resize_imagestitch_crop_cancel_dewarp_bug`；
- 基于自编译 OpenCV 3.4.16，含 stitching、xfeatures2d、SURF/SIFT/AKAZE/ORB/FAST。

关键符号：

| 符号 | 含义 |
|---|---|
| `MultiImages::extractImagesFeature` / `FeatureController::detect` | 多帧特征提取（FAST/ORB 系列） |
| `FeatureDescriptor::getDistance` / `getHammingDistance` | 二进制描述子匹配，汉明距离 |
| `compareFeaturePair` | 特征对筛选（ratio test） |
| `findHomography`（Global / Local 两套） | 全局与局部单应估计 |
| `APAP_Stitching::apap_project` | As-Projective-As-Possible 局部网格 warp |
| `ImageStitching::solve` + `setWeightToAlignmentTerm` / `LocalSimilarity` / `GlobalSimilarity` | 全局对齐 + 局部相似度联合优化 |
| `TextureMappingAffineTransform4SeamlessStitchInThread` | 纹理映射与无缝融合 |
| `ExtractFeaturePointsInThread` / `...2nd...` / `...InLargeScaleImage` | 两轮特征提取 + 大图回退 |
| `DewarpImageFrames` / `CropAndDewarpImage(New)` | 拼接前后的去弯与裁边 |
| `image_stitch_silver_bullet::getBlurValue` | 关键帧清晰度评估 |
| `calculateOverlap(double,double,double,double,int,int)` | 帧间重叠率计算 |
| `check_stop` / `check_deadline` / `StitchTimeout` / `StitchCanceled` | 协作式取消与超时 |

可读配置与日志：`global_homography_max_inliers_dist`、`local_homography_min_features_count`、`local_homogrpahy_max_inliers_dist`（二进制里原文拼写如此）、`overlap:`、`overlap_height:`、`Blur:`、`blurvalue:`、`timeout in Stitch():`。

推断的拼接流水线：

1. **关键帧门控**：清晰度（模糊值）+ 与上一关键帧的位移；
2. **特征提取**：多尺度 FAST/ORB；
3. **相邻匹配**：汉明距离 + ratio test，RANSAC 求局部单应；
4. **全局对齐**：全局单应 + 旋转/焦距估计，抑制累计漂移；
5. **局部优化**：APAP 网格 warp 抹平卷曲与透视残差；
6. **融合**：多频段/羽化融合；
7. **后处理**：去弯 + 裁边，得到规整长图。

### 14.4 对 PocketScan 的落地建议

- **不要试图搬 native**：拼接是 `libpagescanner.so` 内的 ImageStitchSilverBullet，依赖自编译 OpenCV 和参数调优，无法移植；
- **可用的替代**：项目用的 OpenCV 4.14 AAR 里**没有** `org.opencv.stitching`，但有 `features2d`（ORB/SIFT/BFMatcher/FlannBasedMatcher）。可行路线是：
  1. 两帧 ORB 特征 + `BFMatcher(NORM_HAMMING)` + `findHomography(RANSAC)`；
  2. 左右或上下重叠区检测，按单应做 `warpPerspective` 后拼接到画布；
  3. 重叠区做线性羽化，避免接缝；
  4. 多帧按顺序增量拼接，失败帧直接跳过；
- **录制方式要照搬**：边录边挑清晰帧，比"拍一张拼一张"体验好；关键帧筛选条件用拉普拉斯方差 + 画面位移；
- **多帧拼接的坑**：累计漂移（每帧都对齐到上一帧会歪）、曝光差异（需要增益补偿）、运动模糊（必须靠清晰度门控）。

### 14.5 PocketScan 的实现

落地在 [LongImageStitcher.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/core/imaging/LongImageStitcher.kt)，入口是文档页右上角的"拼接长图"（页面数 ≥2 才可用），结果保存为新建文档"<标题> 长图"。

| 环节 | 做法 |
|---|---|
| 特征匹配 | ORB 2000 特征 + `BFMatcher(NORM_HAMMING)` + ratio 0.75 |
| 变换估计 | `findHomography(RANSAC, 3.0)`，只取平移量 |
| 有效性校验 | 旋转 ≤4°、缩放 0.9~1.12、纵向位移在 3%~105% 图高之间 |
| 重叠融合 | 纵向线性渐变，重叠顶部偏旧图、底部偏新图 |
| 兜底 | 无重叠或匹配失败时直接纵向拼接；画布超过 6MP 也回退 |
| 尺寸控制 | 统一缩放到宽 1200 再处理，避免大图 OOM |

真机验证：取一张 1200×1600 页面，切成上下两个 1200×992、重叠 24% 的片段，拼接输出 1200×1600，无崩溃，并成功生成新文档。

## 15. 文档方向检测（自动旋转）

### 15.1 能力与开关

| 开关 | 存储键 | 默认值 | 作用 |
|---|---|---|---|
| 方向检测总开关 | `key_detect_and_rotate`（多进程偏好） | `true` | 关闭后不再自动检测/旋转 |
| 按文字方向旋转 | `KET_CLICK_ROTATE_BY_TEXT_DIRECTION` | `false` | 用户手动开关 |
| 是否点过该开关 | `KET_IS_USER_CLICK_ROTATE_BY_TEXT_DIRECTION` | `false` | 没点过时用云端默认值 |
| 云端配置 | `ocr_direction_6790.button_show/button_active` | - | 控制按钮是否展示、默认是否开启 |
| 置信度阈值 | `ocr_direction_6790.threshold` | **0.7** | 传给 native 的方向判定阈值 |

- 阈值入口 `DirectionDetectUtils.O8()`，云端没配就取 `0.7f`；
- 调试包检测后会 Toast“检测到需旋转 X 度，置信度 0.7”。

### 15.2 native 接口与返回码

| API | 说明 |
|---|---|
| `PageScanner.initDocDirection(cpuCount)` | 初始化方向模型 |
| `PageScanner.getDocDirectionPtr(ptr, sessionId, threshold)` | 对 imageStruct 检测 |
| `PageScanner.getDocDirectionPath(str, sessionId, threshold)` | 对文件路径检测 |
| `PageScanner.getDocDirectionBitmap(bitmap, sessionId, threshold)` | 对 Bitmap 检测 |
| `PageScanner.releaseDocDirection(sessionId)` | 释放模型 |

- 返回值 `0/1/2/3` 分别对应 `0°/90°/180°/270°`（`ScannerUtils.getRotation` 直接 `i * 90`），`-1` 表示失败或无法判断；
- Java 层换算成实际旋转量用的是 `(720 - docRotation - exifRotation) % 360`，说明方向码不是直接可用的顺时针角度，需要取反后再叠加 EXIF；
- 另有 `DocDirectionUtilKt` 的一套类型码：`ROTATE_TYPE_0=0`、`ROTATE_TYPE_90=3`、`ROTATE_TYPE_180=2`、`ROTATE_TYPE_270=1`、`ROTATE_TYPE_NO_TEXT=4`、错误 `-1`；`getRotateDegreeWithType` 的映射是 `1→270°、2→180°、3→90°`。这套代码在当前版本已被 stub 成恒返回 `-1`。

### 15.3 处理时序

`ImageProgressClient.executeProgress` 的顺序很关键：

```
decodeImage
  ↓ checkDocDirection()          // 检测方向，算 txtDirectionDetectRotation
  ↓ deBlurImage
  ↓ rotateBeforeTrim()
  ↓ 检测直边/曲线边框
  ↓ rotateBorderAndRawImage()    // 旋转原图，同时旋转边框坐标
  ↓ autoScale → trim → classify → deMoire → rotateImage → 增强/编码
```

- 方向检测放在**裁剪之前**：先把原图转正，后面的边框坐标才和内容一致；
- `txtDirectionDetectRotation = (720 - docDirectionRotation - exifRotation) % 360`；
- 真正旋转原图在 `rotateBorderAndRawImage`：同时把 `border` / `curveBorder` 坐标一起旋转；若 `cleanRawImageExif` 为 true，旋转量要加上 EXIF 角度，并在编码后清掉 EXIF orientation；
- 后续还有一个 `detectRotation()`（`mEnableAutoFindRotation && PreferenceHelper.o0O0(0) != 0`），底层同样走 `DocDirectionUtilKt`，当前版本实际不生效。

### 15.4 文本倾斜检测已停用

- `AngleDetector.detectTextAngle` / `OrientationAngle` 在当前版本是 stub，恒返回 `-1`；
- 画廊导入时 `ScannerUtils.findDefaultRect` 会先调用它，失败后回退到 `ImageUtil` 读取 EXIF 旋转；
- 结论：这个版本只有 **90° 整数倍方向纠正**，没有任意倾斜角的纠偏。

### 15.5 对 PocketScan 的建议

- **别训练方向模型**，可以直接复用现有 PP-OCRv6：对 0°/90°/180°/270° 各跑一次检测+识别，按“有效文字行数 × 平均置信度”打分取最高；
  - 成本约 2~3 秒/页（4 次 REC），适合保存前或用户手动触发；
  - 优化：先用 DBNet 只看文字行面积与走向，把候选降到 2 个，再用 REC 确认；
- **无文字页面不旋转**，避免纯图/照片被误判；
- **旋转必须和裁剪坐标同步**：PocketScan 可以先旋转原图再进入编辑页，或在旋转后同步变换四角坐标；
- 自动结果只做默认值，保留手动纠正入口。

### 15.6 PocketScan 的实现

入口是文档页右上角的"自动旋转"，逐页检测，只对方向不为 0 的页面写回：

| 环节 | 做法 |
|---|---|
| 方向打分 | 对 0°/90°/180°/270° 各跑一次 PP-OCRv6，score = 有效字符数 × 置信度 |
| 有效性 | 单行置信度 <0.3 不计分；最高分 <2 视为文字不足，不旋转 |
| 旋转 | `Matrix.postRotate(degrees)` 顺时针旋转，生成新图 |
| 保存 | `DocumentRepository.updatePageBitmap` 写回，旧图删除，OCR 缓存清空 |

- 代码：[OrientationCorrector.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/core/imaging/OrientationCorrector.kt)；
- 实测 1200×1600 页面 4 次识别约 2.4 秒；
- 真机验证：把页面顺时针转 90°（1600×1200）后检测输出 `rotation=270`，保存后尺寸恢复 1200×1600；
- 局限：纯图/无文字页面不旋转；耗时是单次识别的 4 倍，批量处理时用顶部进度圈提示。

## 16. 证件扫描模式

### 16.1 类型与入口

所有证件都继承 `BaseCertificateCapture`，按类型实现取景图和拼版模板：

| Oo08() 类型码 | 证件 | 拍摄面数 mo33297o() |
|---:|---|---:|
| 0 | 身份证 | 2 |
| 1 | 户口本 | 依实现 |
| 2 | 护照 | 依实现 |
| 4 | 海外身份证 | 依实现 |
| 5 | 营业执照 | 依实现 |
| 6 | 中国驾照 | 依实现 |
| 7 | 房产证 | 依实现 |
| 8 | 银行卡 | 依实现 |
| 9 | 行驶证 | 依实现 |
| 11 | 户口本拼图 | 2 |
| 12 | 单页证件 | 依实现 |

- `mo33298888()` 是功能/埋点枚举：`FROM_ID_CHINA`、`FROM_HUKOU_JIGSAW`、`FROM_SINGLE_ID_CARD` 等；
- 模板 ID：`1001` 身份证、`1002` 护照、`1003` 户口本、`1004` 驾驶证、`1005` 行驶证、`1012` 户口本拼图。

### 16.2 取景引导

- 用 `CertificateBmView` 贴一张静态引导图 + 半透明遮罩（`#99000000`），圆角 8dp；
- 身份证固定 **1.58:1**（85.6×54mm），宽度 = 屏幕宽 − 24dp×2，高度 = 宽度 / 1.58；
- 翻面提示由 `mo33294Oooo8o0(index)` 切换：奇数显示“人像面”、偶数显示“国徽面”，带翻页动画；
- 户口本拼图在“户主页 / 个人页”之间切换；
- 引导图全部是本地资源，不依赖模型。

### 16.3 采集处理链

`BaseCertificateCapture.handleImage` 的顺序：

```
decode
  ↓ 边框检测（已有角点直接用；否则按 PreferenceHelper.O0() 选 detectImageS 或旧版宽边界检测）
  ↓ 可选 deBlur
  ↓ trimImageS（裁剪 + 去弯）
  ↓ 旋转（AngleDetector 失败回退 EXIF）
  ↓ 编码中间图（质量 75 或动态）
  ↓ 增强 SuperFilterEngine.enhanceImageAllS(..., "id_mode")，默认 mode 17
  ↓ 保存
```

结论：**证件模式没有独立算法**，只固定了取景比例和提示文案，裁剪、去弯、增强全部复用文档链路；超清滤镜则通过 `id_mode` 走同一入口。

### 16.4 多面拼版模板（autocomposite）

- 画布按 A4 设计，内容区归一化尺寸 `197.3 × 288.02`（210×297mm 去掉边距），槽位是 0~1 的 `RectF`；
- 常用模板：

| 方法 | 布局 | 典型用法 |
|---|---|---|
| `m302458o8o(w,h)` | 单张居中 | 单页证件 |
| `m30247O888o0o(w,h,gap)` | 上下两张 | 身份证 85.6×54、gap 20；户口本 143×105、gap 20 |
| `m30242080(w,h,gap)` | 左右两张 | 横向证件 |
| `m30250o00Oo(w,h,gap,z)` | 上下两张（带方向处理） | 2_1 模板 |
| `m30251o(w,h,gap)` | 2 列 × 3 行 | 多证件拼一页 |

- `TemplateItem(slots, 双面?, 参数?, 0.015142857, 0.015142857)`：槽位列表 + 双面标记 + 边距/间隙比例（0.01514 ≈ 3/198）；
- 方向强制规则 `m33111808(type, orientation)`：护照/户口本/营业执照固定为 `2`，驾照/房产证/行驶证/户口本拼图固定为 `1`。

### 16.5 对 PocketScan 的建议

只做身份证就够覆盖大部分个人场景：

1. 取景框固定 1.58:1，配“人像面 / 国徽面”提示，复用现有相机页；
2. 拍照后直接复用 `DocumentEdgeDetector` 检测卡片四角，`polyToPoly` 矫正；
3. 两面都拍完后，按 A4 归一化坐标上下排布（85.6×54mm、间距 20mm），合成一页图片；
4. 增强沿用现有魔法增强，不需要新模型。

模板坐标用 A4 归一化最省事：导出 PDF 时直接乘页面宽高（pt）即可，不用引入额外几何库。真正影响成功率的是取景引导和翻面提示，先把交互做对。

### 16.6 PocketScan 的实现

入口在拍摄页右上角"证件模式"，切过去后标题变为"拍摄身份证"，并叠一层 1.58:1 的镂空取景框：

| 环节 | 做法 |
|---|---|
| 引导 | 半透明遮罩 + 白色圆角框；提示"请将身份证放入框内 / 已拍摄人像面，请拍摄国徽面" |
| 拍摄 | 第一张暂存内存，第二张与第一张合成；画质检查对每一面都生效 |
| 卡片提取 | `DocumentEdgeDetector` 检四角，长宽比 1.25~2.0 且面积占 3%~98% 才做透视矫正 |
| 兜底 | 检测失败时按 1.58 比例居中裁切（92% 宽度），再缩放到卡片尺寸 |
| 合版 | A4 300dpi（2480×3508），卡片 85.6×54mm（1011×638），间距 20mm，上下居中 |
| 保存 | 新建"身份证 yyyy-MM-dd HH:mm"文档并写入一页，完成后进入编辑页 |

- 代码：[IdCardComposer.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/core/imaging/IdCardComposer.kt)、[CaptureScreen.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/feature/capture/CaptureScreen.kt)；
- 真机验证：连拍两面后成功进入编辑页，输出 2480×3508；对着桌面拍摄时检测不到卡片，自动走居中裁切兜底，无崩溃；
- 局限：没有校验"人像面/国徽面"是否拍反，也没有任意角度倾斜纠正；取景框到照片坐标没有精确映射，依赖边缘检测兜底。

### 16.7 证件照是另一条线

`capture/certificatephoto` 是“证件照”功能（一寸/二寸、背景替换、规格裁剪），与证件扫描不是同一套链路，需要人脸关键点和抠图，暂不复刻。

## 17. 页面场景分类与智能命名

### 17.1 两套分类体系

| 体系 | native 入口 | 输出 |
|---|---|---|
| 旧版 SceneClassify | `initSceneClassify(cpu)` + `getSceneClassify*` | 单个 `resId`（0~28） |
| 新版 Taxonomy | `initTaxonomy(modelDir, cpu, labelPath)` + `getTaxonomyClassify*(..., OcrLine 列表, ...)` | `SceneResult{id, score}` 列表 |
| 新版 Multimodal | `initMultimodalClassify(modelDir, cpu)` + `getNewMultimodalClassify*` | 图 + OCR 行联合分类 |

旧版只给一个结果码；新版给候选列表和分数，由 Java 层取 top1。Taxonomy 需要显式传模型目录和标签文件，说明它是按需下载的资源包。

### 17.2 旧体系 resId 与标签（0~28）

| resId | 标签 | resId | 标签 |
|---:|---|---:|---|
| 0 | 身份证 | 15 | 表格 |
| 1 | 银行卡 | 16 | 条码 |
| 2 | 营业执照 | 17 | 人像 |
| 3 | 护照 | 18 | 二维码 |
| 4 | 驾驶证 | 19 | 作业 |
| 5 | 行驶证 | 20 | 背景 |
| 6 | 社保卡 | 21 | 其他 |
| 7 | 不动产（隐藏） | 22 | 通用票据 |
| 8 | 户口本 | 23 | 货运单 |
| 9 | 医疗发票 | 24 | 采购单 |
| 10 | 银行票据 | 25 | 保险单 |
| 11 | 火车票 | 26 | 红头文件 |
| 12 | 飞机行程单 | 27 | 法律文件 |
| 13 | 试卷 | 28 | 病历 |
| 14 | 合同（隐藏） | | |

- 错误码：`-1000` 失败、`-998` 无需分类、`-999` 等待中；
- `7` 不动产和 `14` 合同在标签展示时被过滤（`HIDE_TAG_LIST`）。

### 17.3 新体系 50 类（EngineDocumentFeature）

| id | value | 标签 | id | value | 标签 |
|---:|---|---|---:|---|---|
| 0 | contract | 合同 | 26 | handwritten | 手写 |
| 1 | invoice | 发票 | 27 | bank_statement | 银行流水 |
| 2 | certificate | 证件 | 28 | copies | 复印件 |
| 3 | picture | 图片 | 29 | color_copies | 彩印件 |
| 4 | red_headed_file | 红头文件 | 30 | teacher_certificate | 教师资格证 |
| 5 | cargo_document | 货物单据 | 31 | transaction_doc | 交易单据 |
| 6 | test_paper_write | 试卷作业带手写 | 32 | writing_doc | 作文 |
| 7 | test_paper | 试卷作业 | 33 | homework_answer | 作业/练习作答 |
| 8 | table | 含表格 | 34 | study_material | 学习资料 |
| 9 | non_local_language | 含非本地语言 | 35 | reference_answer | 参考答案 |
| 10 | id_card | 身份证 | 36 | answer_sheet | 答题纸 |
| 11 | bank_card | 银行卡 | 37 | photo | 照片 |
| 12 | business_licence | 营业执照 | 38 | idphoto | 证件照 |
| 13 | passport | 护照 | 39 | painting | 绘画 |
| 14 | driver_licence | 驾驶证 | 40 | delivery | 快递单 |
| 15 | car_licence | 行驶证 | 41 | cv | 简历 |
| 16 | social_security | 社保卡 | 50 | lawsuit | 起诉状 |
| 17 | property_ownership_cert | 房产证 | 101 | receipt | 海外小票 |
| 18 | residence_booklet | 户口本 | 102 | oversea_exercises | 海外习题 |
| 19 | undergraduate_diploma | 毕业证 | -1 | unknown | 未识别 |
| 20 | degree_certificate | 学位证 | | | |
| 21 | student_id_card | 学生证 | | | |
| 22 | cet_certificate | 四六级证书 | | | |
| 23 | marriage_certificate | 结婚证 | | | |
| 24 | divorce_certificate | 离婚证 | | | |
| 25 | formula | 公式 | | | |

### 17.4 调用链与用途

```
拍照落盘 → ImageProgressClient.classifyImage
          → PageSceneUtil.tryClassify → ScannerUtils.getPageScene
          → OctopusClassifier（旧 SceneClassify）

OCR 完成 → LocalOcrEngine 拿 OCR 行再跑 Multimodal/Taxonomy
        → OcrRenameManager → OctopusClassifier.getNameProposal(OCR 行, resId, docSyncId)
        → 写 ocr_title_local / ocr_title_cloud
```

- **智能命名完全在 native**：Java 只负责把 OCR 行和 resId 传进去，标题生成逻辑不可见；
- **文档归类**：`getDocTypeByRes(resId)` 与 `getDocTypeByTaxonomyEngine(engineId)` 把分类结果映射成内部文档类型 id；
- **触发条件**：`PageSceneUtil.needDetect()`，与文件夹/页面列表的使用情况有关，不是每页都跑；
- OCR 行结构 `OctopusClassifier.OcrLine`：`text`、`score`、`poly`、`char_poly`、`angle`、`char_height`、`pos`，比本项目现在的 `OcrLine(text, confidence)` 多出坐标和角度。

### 17.5 同一个 so 里的其他分类器

| API | 用途 |
|---|---|
| `documentRadarPath/Ptr/Bitmap` | 判断画面是否文档（返回 float） |
| `getClarityClassify*` | 清晰/模糊分类 |
| `getMoireClassify*` | 摩尔纹分类 |
| `detectInvoicePtr/Path/FrameBorder` | 发票边框检测 |
| `getNameProposal` | 智能标题建议 |

### 17.6 对 PocketScan 的建议

不引入模型，先用 OCR 结果做轻量规则：

1. **智能标题**：取第一行有效文本（≥4 字、不是纯数字/日期），截断到 20 字；失败回退"扫描 时间"；
2. **类型提示**：关键词（发票、合同、身份证、病历、试卷、简历…）+ 版面特征（横竖线密度判表格、文字行数判文档、颜色数判 PPT）；
3. **默认滤镜建议**：表格/试卷 → 黑白，证件 → 原图，票据 → 魔法增强；
4. 现有 `ocrText` 持久化已经能提供输入，命名放在识别完成后执行，并允许用户改名；
5. 如果以后要更准，可以按 `initTaxonomy` 的方式接入分类 ONNX（模型 + 标签文件），接口形态与现有 `OcrEngine` 一致。

### 17.7 PocketScan 的实现

落地在 [SmartTitle.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/core/ocr/SmartTitle.kt)，识别完成后自动执行，只在标题还是自动生成的"扫描 …"时覆盖：

| 规则 | 说明 |
|---|---|
| 行清洗 | 去掉序号/项目符号，合并空白；跳过页码、纯日期、纯数字、`1.` 开头的条目 |
| 候选条件 | 至少 2 个汉字、长度 4~40；优先前 20 行里 ≤20 字的行 |
| 版式词过滤 | 命中"考生须知/注意事项/正确填涂/单选题/考号/姓名/密封线"等直接跳过 |
| 类型前缀 | 前 10 行出现"发票/合同/简历/病历/试卷…"且标题本身不含该词时，加"类型 · "前缀 |
| 兜底 | 没有可信候选就不改名，保留"扫描 时间" |

- 实测：合成一张"设备采购合同"的图片，识别后文档标题自动变为"设备采购合同"；
- 答题卡类页面会命中"考生须知/正确填涂/考号"等版式词而放弃改名，不再出现之前误取水印"O樂O"的情况；
- 局限：没有版面模型，表单类文档可能找不到理想标题；目前也没有手动改名入口。

## 18. 二维码 / 条码

### 18.1 双引擎与选择逻辑

| 引擎 | 实现 | 依赖 |
|---|---|---|
| Google Barhopper | ML Kit `BarcodeScanning` | `libbarhopper_v3.so`（约 4.9MB） |
| ZXing | `com.google.zxing` 纯 Java | 无 native |

`QRBarUtil.O8()` 的选择顺序：

1. Barhopper native 加载失败（`UnsatisfiedLinkError`）→ 直接用 ZXing；
2. 否则读实验开关：`0` → ZXing，非 `0` → Google ML Kit。

也就是说**默认走 ZXing**，只有实验组才用 Google。两个 handler 都同时支持预览流连续解码和对静态图片解码。

### 18.2 ZXing 解码细节

| 场景 | 做法 |
|---|---|
| 预览流 | `PlanarYUVLuminanceSource`（NV21）→ `HybridBinarizer` → `MultiFormatReader` |
| 静态图片 | `BitmapFactory` 按 `outHeight / 400` 降采样 → `getPixels` → `RGBLuminanceSource` → `HybridBinarizer` |
| 提示项 | `POSSIBLE_FORMATS`、`CHARACTER_SET=UTF-8`、`TRY_HARDER` |

支持的 17 种格式：`AZTEC`、`CODABAR`、`CODE_39/93/128`、`DATA_MATRIX`、`EAN_8/13`、`ITF`、`MAXICODE`、`PDF_417`、`QR_CODE`、`RSS_14`、`RSS_EXPANDED`、`UPC_A/E`、`UPC_EAN_EXTENSION`。

解码日志会打印耗时、内容和格式，例如 `decode Found barcode in 37 ms, content=..., code=QR_CODE`。

### 18.3 结果模型与动作分发

- `CsBarcodeFormat` 是抽象类，每种格式自带字符串 id；`m36507o() != 1` 归类为 `qr_code`，否则 `bar_code`；
- 结果统一为 `CsBarResultModel`，ZXing / Google 各有一个子类；
- 动作（`QRCodeResultHandle`）：

| 内容 | 动作 |
|---|---|
| URL | `Patterns.WEB_URL` 精确匹配后打开浏览器 |
| CamScanner 分享链接 | 解析 path，拼 `camscannerdoc://share/show?sid=...&server_url=...&from=qr` 深链 |
| 登录二维码 | `QrWebLogin` 走登录流程 |
| 发送到电脑 | `extra_send_to_pc` / `qr_push_body` |
| 普通文本 | 复制 |
| 历史记录 | `QrCodeHistoryRepo`，区分二维码/线性码展示 |

### 18.4 扫描界面

- `QRBarCodeCaptureScene` 负责预览、扫描框（`DisplayFramingRectInterface`）和重扫；
- 预览流持续尝试解码，命中后停；
- 埋点：`CSScanCodeResult`（copy/open/search）、`CSScan`（scan_code）。

### 18.5 对 PocketScan 的建议

- **依赖选 ZXing core**：纯 Java、约 500KB，不依赖 GMS，和现有 CameraX 组合最省事；ML Kit 需要 GMS 且会增加 native 包体；
- 两个入口就够：
  1. 拍摄页增加"扫码"模式：CameraX `ImageAnalysis` 帧 → YUV → `PlanarYUVLuminanceSource` → 解码；
  2. 文档页增加"识别二维码"：对当前页 Bitmap 用 `RGBLuminanceSource` 解码一次；
- 解码频率限制在 200ms 一次，并只解码取景框区域，避免持续满帧解码耗电；
- 结果处理先做最小闭环：URL 给出"打开"、文本给出"复制"；历史记录和发到电脑暂不做。

### 18.6 PocketScan 的实现

入口在文档页右上角"更多 → 识别二维码"，逐页解码，命中第一张就停：

| 环节 | 做法 |
|---|---|
| 依赖 | `com.google.zxing:core:3.5.3`（纯 Java，无 native） |
| 预处理 | 长边超过 1600 先缩放，减少大图解码耗时 |
| 提示项 | 17 种 `POSSIBLE_FORMATS` + `CHARACTER_SET=UTF-8` + `TRY_HARDER` |
| 重试 | 正常像素解码失败后，用反相像素再解一次，兼容深色背景的码 |
| 结果 | 对话框展示格式和内容；URL 额外提供"打开"，统一支持"复制" |

- 代码：[QrCodeReader.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/core/qr/QrCodeReader.kt)；
- 真机验证：生成 `https://example.com/pocketscan` 的二维码页面，识别为 `QR_CODE`，内容正确，"打开/复制"按钮正常；
- 局限：目前只做静态页面识别，拍摄页的实时扫码、扫码历史未实现。

## 19. 白板 / 书写垫

### 19.1 两个不同功能

| 功能 | 入口 | 说明 |
|---|---|---|
| 白板拍摄 | `WhitePadScene` | 拍实体白板，走文档拍摄链路，只是预设了增强和标签 |
| 书写垫 | `WritingPadScene` + `PadLocalModelEnhance` | 拍"书写垫/写字板"上的纸，检测垫子边缘后替换背景 |

### 19.2 白板拍摄

- 继承 `MultiSupportCaptureScene`，支持现场拍摄和相册导入；
- 首拍前弹引导（`CaptureCommonGuideClient`），提供示例图和"体验"入口；
- 拍完打标签 `0CS690TagWhitePad20230625`，docType=2，用于后续归类；
- 增强不单独实现，直接用 pad 系列的增强模式。

### 19.3 书写垫的本地处理

`PadLocalModelEnhance.Oo08(index, trimPath, padPath)` 的分支：

| index | 处理 |
|---:|---|
| 0 | 走普通文档增强 |
| 118 | `m38619808`：垫子图直接做普通增强 |
| 119 | `m38620888`：反色（`ImageProcessor.ReflectBinaryColorShiftImgFile(src, dst, 1)`），结果缓存到 `pad_inverse.jpg` |
| 120 | 板背景：`ReflectBinaryColorShiftBitmapBG(src, bg_pad_board, 2)` |
| 121 | 纸背景：`ReflectBinaryColorShiftBitmapBG(src, bg_pad_paper, 3)` |

- `ReflectBinaryColorShiftBitmapBG` 是**背景替换**：把笔迹从原图里分离出来，再贴到模板背景上，mode 2/3 对应深色板与纸；
- 反色模式只是 `ReflectBinaryColorShiftBitmap`，和发票反色共用同一个 native；
- 结果缓存在 `pad_paper_bg.jpg` / `pad_board_bg.jpg` / `pad_inverse.jpg` / `pad_board.jpg` 等临时文件，避免重复计算。

### 19.4 垫子边框与合成

- 云端配置 `write_pad_config.display_effect` 提供 `inverse`、`board_paper`、`paper` 三种效果，各自带 `effect_switch`，按 `index` 排序后放进增强列表；
- `PadFrameItem` 描述垫子边框：`across_url` / `mullion_url`（横框/竖框两种素材）、四边 padding；
- `PadLocalModelEnhance.O8(source, dst, frameUrl, watermarkPath, framePadding)`：
  1. 按 padding 把原图缩放/裁切到边框内区域；
  2. 画上边框素材；
  3. 右下角可选贴水印；
  4. 以质量 100 输出。
- 也就是说，"书写垫"本质是**固定边框模板 + 背景替换**，不依赖模型推理。

### 19.5 对 PocketScan 的建议

- 白板模式值得做，书写垫（实体配件）场景太窄，可以不做：
  1. 白板拍摄：复用现有拍照 + 裁剪，增强用"高对比黑白"（自适应阈值 + 背景拉白 + 去反光）；
  2. 去反光：高光区域（V>250、S<30）做 inpaint 或直接用去阴影的背景归一化压掉；
  3. 笔迹增强：先灰度化，再用形态学闭运算连接笔画，最后二值化，避免细笔画断裂；
  4. 不要试图复刻 `ReflectBinaryColorShift`，它依赖 native 和专用模板背景。
- 如果以后要做"白板/黑板"两种预设，用同一套滤镜加两个参数集即可（白板偏亮、黑板反色）。

### 19.6 PocketScan 的实现

编辑器新增"白板"滤镜（`PageFilter.WHITEBOARD`），实现在 [PhotoEnhancer.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/core/imaging/PhotoEnhancer.kt) 的 `enhanceWhiteboard`：

| 步骤 | 做法 |
|---|---|
| 光照归一化 | 灰度图用大核高斯（短边/8）估背景，原图除以背景，压掉渐变和反光 |
| 暗底反色 | 归一化后均值 <110 视为黑板，整体反色 |
| 去噪 | 3×3 中值 |
| 二值化 | 高斯自适应阈值（块 51、C 10），输出白底黑字 |

- 编辑器预览用灰度 + 高对比矩阵近似，真正处理在保存时执行；
- 实测合成白板图（带渐变和右上角反光）：均值 `216.7 → 247.3`，纯白占比 `13.05% → 96.5%`，深色笔迹占比 `2.01% → 2.99%`，反光被抹平且文字保留；
- 局限：没有做笔迹的形态学连接，细线条可能断；黑板只做整体反色，不做黑白版式区分。

## 20. PDF 导入 / 读取

### 20.1 库与初始化

- JNI 层：`libpdfium.so` + `libpdfium_jni.so` + `libjbig2enc.so`；
- `PDFium.InitLibrary(context, authKey, fontDir)` 是**引用计数**式初始化，必须有授权 key；未授权返回 `FPDF_NO_AUTH=100`；
- 打开：`LoadDocument(path, pwd)` / `LoadMemDocument(byte[], pwd)`，密码错误返回 `FPDF_ERR_PASSWORD=4`；
- 错误码：`1` 未知、`2` 文件、`3` 格式、`4` 密码、`5` 安全、`6` 页面。

### 20.2 页面渲染

| API | 说明 |
|---|---|
| `GetPageCount(doc)` | 页数 |
| `GetPageSize(doc, page, -1, double[2])` | 页面尺寸（pt） |
| `GetPageRotation(doc, page)` | 旋转角 |
| `RenderPageJBitmap(doc, page, bitmap, ...)` | 渲染到 Bitmap，可指定矩形和是否渲染注记 |
| `RenderPageJpeg(doc, page, ...)` | 直接输出 JPEG byte[] |

导入时逐页渲染并保存为 **JPEG 质量 85**，缩略图只渲染第 0 页；拍摄页导入有页数上限提示（默认 20 页）。

### 20.3 文本与检索

- `GetPageTextCount` + `TextInPage(doc, page, ArrayList<CharItem>)`：拿到字符级坐标（`left/top/right/bottom`、`pageNum`、`index`）；
- `SelectText(doc, page, start, end, list)`：按字符区间取文本；
- `SearchText(doc, keyword, page, callback)`：全文搜索并回传命中矩形；
- `TextAtPos` / `TextAtRegion`：点选、框选取词；
- 这一套是"可搜索 PDF、选中复制、点词翻译"的基础。

### 20.4 编辑能力（API 层）

| 类别 | API |
|---|---|
| 页面 | `AddPage`、`DeletePage(s)`、`ImportPages`、`AdvancedImportPages`（带旋转）、`ArrangePages`、`RotatePages`、`SortPages` |
| 注记 | `CreateAnnotation`（高亮/下划线/删除线/墨迹/线/形状/文本框/链接/图章/水印/遮盖）、`DeleteAnnot`、`UpdateAnnotPos/Content`、`SetAnnotBorderStyle/FillColor` |
| 内容 | `InsertImage/Bitmap/ImageStamp/ImageWatermark`、`InsertText/TextStamp`、`InsertLine`、`InsertLinkRect`、`WriteTextLine` |
| 水印 | `InsertWatermark`；`CheckCSTextWatermark` / `RemoveTextWatermark` 检测并去除自家文字水印 |
| 文档 | `Get/SetMetaInfo`、`SetPassword`、`SaveAs`、`SaveTo(OutputStream)` |
| 瘦身 | `ShrinkPDF(quality=LOW/MEDIUM/NORMAL/HIGH, callback)` |
| 其他 | `GetSignatures`、`GetOutlines`（书签）、`GetPageUrlLinks`、附件与表单相关注记 |

### 20.5 导入业务流程

```
选择 PDF → 页数超限提示 → 密码弹窗 → LocalPdfImportProcessor
   → 逐页渲染 JPEG(85) → 建文档(createDoc) → 页面入库
```

- 支持一次导入多个 PDF，也支持 Office 文档（`OfficeDocData` 走图片列表）；
- 失败文案区分 `import_not_pdf`、密码错误、上传失败；
- 渲染被 `PdfImportRenderGuard` / `PdfiumGovernanceStageControl` 包了一层，用于并发和崩溃治理。

### 20.6 对 PocketScan 的建议

- **不要复用 PDFium 包装**：需要授权 key，soname 和依赖都是自家的，移植成本高于收益；
- 用系统 `android.graphics.pdf.PdfRenderer`（minSdk 26 正好支持）：
  1. 导入：`PdfRenderer` 逐页 `render` 到 Bitmap → `repository.addPage`，页数上限 20；
  2. 密码 PDF：`PdfRenderer` 不支持加密，需要 PDFBox-Android；第一版可以先提示不支持；
  3. 文本层：PDFBox `PDFTextStripper` 提取文本写入 `page.ocrText`，直接复用现有搜索/复制/智能标题；
  4. 缩略图只渲染第 0 页。
- 提醒用户：导入的 PDF 再导出时会变成"图片版 PDF"，原始矢量文字会丢失；若要保留，应直接复制原文件而不是重建。

### 20.7 PocketScan 的实现

首页右上角新增"导入 PDF"，用系统 `PdfRenderer` 逐页渲染：

| 环节 | 做法 |
|---|---|
| 选择文件 | `ActivityResultContracts.GetContent()` + `application/pdf`（`OpenDocument` 在 MIUI 选择器上会返回取消） |
| 打开 | `contentResolver.openFileDescriptor(uri, "r")` → `PdfRenderer` |
| 渲染 | 每页按 2 倍尺寸（约 144dpi）渲染到 Bitmap，白底 |
| 入库 | 新建文档（文件名去 `.pdf`），逐页 `repository.addPage` |
| 限制 | 最多 20 页，超出只导入前 20 页并提示；加密 PDF 给出"暂不支持" |

- 代码：[PdfImporter.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/core/pdf/PdfImporter.kt)；
- 真机验证：2 页测试 PDF 导入后生成"pocketscan_test"文档，页面尺寸 1190×1682，列表正常显示；
- 局限：不支持加密 PDF；导入后再导出会变成图片版 PDF，不保留原矢量文字。

## 21. 签名与水印

### 21.1 签名拍摄

- `CaptureSignatureCaptureScene` 是一个独立拍摄场景，支持**单张/批量**切换（`signature_single` / `signature_batch`，偏好项记忆上次选择），也支持相册导入；
- 首次进入有引导页（`ic_guide_signature_static`）；
- 拍完交给 `SignatureCaptureScene`：用 `SignatureMaskView` 做遮罩/裁剪，再通过 `SaveCaptureImageCallback` 保存签名图片；
- 签名入口与 PDF 签名功能共用 `pdf.signature.tab.SignatureEntranceUtil`。

### 21.2 水印（MarkCam）

- `MarkCamCaptureScene` 是"带水印拍照"模式，水印实时显示在取景界面上；
- 水印由浮动 View 承载（`IFloatView` + `FloatViewController`），支持拖动、缩放、透明度调整（`FloatViewTouchListener`）；
- 内容来自多个 ViewModel：模板、文本、时间、地点、天气、自定义标签；
- 模板和内容分开编辑（`TemplateFragment` / `ContentEditFragment`），修改实时回显到浮动水印；
- 导出时把水印层合成到照片上（View 转 Bitmap 或走 PDF 水印 API）。

### 21.3 对 PocketScan 的建议

- **签名不要用拍照**：直接做手写板（Compose Canvas + Path），导出透明底 PNG；
  - 笔迹颜色（黑/蓝）、粗细可调，支持撤销/清空；
  - 如果确实要从照片提取签名：白色背景归一化 → 自适应阈值 → 保留最大笔迹连通域。
- **水印做最小版**：文本水印（时间/自定义文本），位置九宫格、透明度、字号、颜色、平铺开关；
  - 保存页面时用 Canvas 合成；
  - 导出 PDF 时按页面坐标绘制，不需要改 PDF 工具链。
- 不建议复刻实时相机水印模式，投入产出比低；在编辑/导出阶段加水印即可。

### 21.4 PocketScan 的实现

编辑器右上角新增"签名"入口，弹出手写板（黑/蓝墨色、清空）：

| 环节 | 做法 |
|---|---|
| 绘制 | Compose Canvas + `detectDragGestures` 采集笔画 |
| 导出 | 按签名板实际像素渲染透明底 Bitmap，并裁掉透明边缘 |
| 合成 | `SignatureStamper.stamp` 按页面宽度 28% 缩放到右下角，边距 4% |
| 保存 | 在 `renderCropped` 之后、写库之前叠加；保存后清除签名状态 |

- 代码：[SignaturePadDialog.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/feature/editor/SignaturePadDialog.kt)、[SignatureStamper.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/core/signature/SignatureStamper.kt)；
- 真机验证：1200×1600 白页画一笔并保存，右下区域检测到深色像素（0.357%），页面尺寸不变；
- 局限：签名位置固定右下角、不可拖动；只有清空没有撤销；签名不单独存档，只作用于当前保存。

### 21.5 PocketScan 的文字水印

| 环节 | 做法 |
|---|---|
| 入口 | 编辑器顶栏"水印"按钮 |
| 配置 | 文字（默认当天日期）、九宫格位置、透明度 10%~100%（默认 25%）、字号 2%~12% 页宽、黑/灰/红/蓝、是否平铺 |
| 合成 | `WatermarkStamper.stamp` 复制 ARGB 页面后绘制；单次水印按九宫格定位；平铺时围绕页面中心旋转 -30°，按"文字宽度 + 3 倍字号"横向、"5 倍字号"纵向重复，并隔行错位半步 |
| 顺序 | 先水印、后签名，再写库；保存后清除水印配置 |

- 代码：[WatermarkDialog.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/feature/editor/WatermarkDialog.kt)、[WatermarkStamper.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/core/watermark/WatermarkStamper.kt)；
- 真机验证：
  - 单次水印：1200×1600 白页使用默认居中、5% 字号保存后，页面中心区域深色像素 1.04%、整页 0.25%，肉眼仅见中部日期文字；页面尺寸不变；
  - 斜向平铺：2160×2880 实拍页开启"平铺整页"、25% 不透明度、5% 字号，保存后水印呈 -30° 斜向分布、行列间距均匀，未出现水平密网；测试后已恢复原页面与数据库；
- 局限：位置只有九宫格、不支持旋转/拖动；水印只在保存时合成，不单独存档；由于 PDF/长图都基于页面图片，导出会自然带上水印；
- 已知问题（本轮发现、未修）：空白页选择"去阴影"滤镜保存会在页面右侧产生一条黑色弧带，属于既有 DESHADOW 实现的问题，与水印无关。

### 21.6 PocketScan 的手写标注

| 环节 | 做法 |
|---|---|
| 入口 | 编辑器顶栏"手写"按钮（画笔图标） |
| 工具 | 画笔、荧光笔（半透明加粗）、橡皮擦（整笔擦除）、涂白、直线、箭头、矩形、椭圆、马赛克、马赛克框、便签、序号、文字、选择 |
| 便签 | 点击画面插入圆角便签：背景色取当前颜色、文字黑色，尺寸按字号（细/中/粗）与文本长度自适应；支持多行文本，行高 1.2 倍字号、框高随行数增长；再次点击可编辑文字，可直接拖动；保存时先画 92% 不透明圆角背景再逐行压文字 |
| 序号 | 点"序号"后点击画面插入带数字的圆形标记：白色描边底 + 当前颜色实心圆 + 白色粗体数字，直径取 3 倍线宽；编号按画面已有最大序号 +1 自动递增；预览与保存用同一套圆心/字号/基线参数，随其他笔迹一起压平；支持撤销/重做与选择工具移动 |
| 涂白 | 以 6 倍线宽的白色不透明笔迹覆盖画面（用于抹掉印刷内容），预览与保存均为纯白 `FREEHAND` 笔迹 |
| 选择 | 点击按线宽命中最近笔迹并显示蓝色虚线选框；单指拖动整体移动；双指围绕两指中心缩放/旋转（线宽随笔迹缩放，文字/便签只缩放不旋转）；直线/箭头/矩形/椭圆/马赛克框选中后显示两端圆点，可直接拖动端点调整；松手写入撤销栈；该模式下"清空"替换为"删除"，删除选中笔迹并支持撤销 |
| 文字 | 点"文字"后点击画面记录落点坐标并弹出输入框，确认后生成 `Stroke(shape=TEXT, text=...)`；支持多行（按 `\n` 拆分，行高 1.2 倍字号）；预览用 `drawIntoCanvas` + `nativeCanvas.drawText` 逐行绘制，保存时由 `StrokeStamper` 用 Android Paint 按 `width * widthScale` 作字号逐行绘制；再次点击已有文字（字形框命中）进入"编辑文字"，保留原位置/颜色/字号并替换文本；在文字工具下直接拖动文字可移动位置，松手写入撤销栈 |
| 马赛克 | 笔刷涂抹生成 `Stroke(shape=MOSAIC)`，矩形拖拽生成 `Stroke(shape=MOSAIC_RECT)`，预览分别为半透明灰带与灰框；保存时 `StrokeStamper.applyMosaic` 先用裁剪四角透视矩阵把笔迹画成蒙版，再按块取平均色回填蒙版覆盖像素；块大小笔刷按笔宽、选区按短边 6% 自适应，可选择颗粒细/中/粗（×0.6/×1/×1.8），统一限制在 10~64px |
| 形状 | 矩形/椭圆支持"描边/填充"切换；填充预览与保存均用 43% 透明度（`Paint.alpha=110`），避免完全遮挡底图；直线/箭头/矩形/椭圆支持"实线/虚线"，虚线间隔按 2 倍线宽自适应 |
| 字体 | 文字工具支持默认/衬线（`Typeface.SERIF`）/等宽（`Typeface.MONOSPACE`），预览与保存使用同一字体；点击命中框也按对应字体测量宽度 |
| 返回保护 | 有未保存的笔迹、签名或水印时，顶栏返回键与系统返回键都会弹出"放弃标注？"确认，可继续编辑或放弃 |
| 压感 | 画笔采集 `PointerInputChange.pressure`，仅当整条笔迹压力存在差异时按段变宽（0.3~1.8 倍线宽）；无压感设备或恒定压力自动回退统一线宽 |
| 角度吸附 | 直线/箭头绘制时按起点计算角度，与 45° 倍数（0°/45°/90°…）偏差 ≤8° 时吸附到该角度，吸附后保持笔迹长度不变，便于画水平、竖直与正交线 |
| 笔迹平滑 | 自由笔迹（画笔/荧光/涂白等）预览与保存统一改用二次贝塞尔：以相邻采样点中点为终点、原始采样点为控制点，消除稀疏采样或慢速拖动产生的折角；压感模式仍按分段直线绘制 |
| 配置 | 7 个常用色 + "调色"扩展色板（12 色，可覆盖常用色以外的选择）；颜色行横向滚动、撤销/重做固定在右侧；细/中/粗三档线宽 + "线宽"弹窗自定义 1~24dp 连续滑块（第三行横向滚动，行尾固定清空/删除与"完成手写"）；支持撤销/重做、清空 |
| 交互 | 进入手写模式后，图片区域由手势层接收拖拽，实时绘制笔迹；裁剪四角拖动暂停 |
| 缩放 | 非手写模式支持双指 1×~4× 缩放；放大后单指在空白处拖动可平移图片，靠近裁剪点则优先拖动裁剪四角；进入手写模式后保留当前缩放/平移，画笔坐标按缩放反算到原图，可在放大画面上直接书写 |
| 合成 | 保存时 `StrokeStamper.stamp` 用裁剪四角 → 输出矩形的透视矩阵映射笔迹坐标，再压到最终位图上 |
| 顺序 | 滤镜 → 水印 → 签名 → 手写，再写库 |

- 代码：[StrokeStamper.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/core/annotation/StrokeStamper.kt)、[EditorScreen.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/feature/editor/EditorScreen.kt)；
- 说明：原有"白板"是滤镜，已改名为"白板增强"；手写是独立工具，避免与滤镜混淆；
- 真机验证：在实拍页手写 X 与横线，保存后笔迹位置、粗细与预览一致，透视裁剪后仍贴合页面；画笔、半透明荧光笔、矩形、箭头均可保存，撤销/重做正常；非手写模式下单指拖动裁剪四角正常，缩放后裁剪坐标按缩放比反算；2× 放大时单指拖动图片可平移且无黑边；2× 放大进入手写，画面保持放大，保存后笔迹落点与粗细正确；文字工具插入 `NOTEBOOK` 后保存，预览与最终页面位置、字号一致并被压平；再次点击已插入文字可进入"编辑文字"，原文本回填、修改后原位置替换不产生重复；文字可直接拖动到新位置后保存；马赛克笔刷涂抹与矩形选区分别保存验证，选区覆盖的文字区域被块状平均色覆盖；颗粒粗的块明显大于颗粒中；填充矩形保存后半透明覆盖且底图文字仍可见；虚线矩形保存后间距与预览一致；衬线字体文字保存后仍为衬线；涂白笔迹保存后白色区域覆盖底图（测试 X 的中段被白色断开）；选择工具点击可命中笔迹并显示选框，拖动后位置更新，删除后保存页面不再包含该笔迹；选择工具改为统一的手势变换后，单指拖动回归验证正常（双指缩放/旋转受 adb 无法模拟多点限制，未做真机自动化验证）；便签插入黄色圆角框并显示文字，拖动后位置更新，保存后圆角背景与文字均被压平；多行便签（Hello / World）预览与保存均按两行排版、框高自适应；调色板选择粉色后绘制并保存，页面笔迹颜色为粉色；画笔压感改动后回归绘制正常（adb 无法模拟压力变化，压感本身未做真机验证，无压感设备回退统一线宽）；选中直线后拖动端点，直线随端点拉长、选框与端点圆点跟随；有未保存笔迹时按返回弹出"放弃标注？"，选择继续编辑可留在编辑器，选择放弃后返回文档页且不落库；角度吸附验证：在页面内输入约 51° 的拖动，截图拟合实测 44.9°（吸附到 45°），输入约 61° 的拖动实测 61.2°（超出 ±8° 阈值不吸附）；序号工具连续点击插入 1/2/3，撤销删除 3、重做恢复；保存后重新打开页面，三个序号已压平进页面图；测试后已用备份原图覆盖恢复页面；自由笔迹平滑验证：注入 5 段折线采样点绘制，预览即呈圆滑波形，保存后重新打开页面仍为平滑曲线、无折角；自定义线宽验证：打开"线宽"弹窗拖动滑块到 24dp（范围 1~24），绘制并保存后页面笔迹明显加粗且与预览一致；线宽行改为横向滚动后"完成手写"按钮不再被挤压；
- 局限：橡皮擦按整笔删除而不是像素级擦除；文字编辑不支持旋转与单独调字号，字体仅内置三种；马赛克仅支持笔刷与矩形选区，无逐块强度预览（保存后才可见最终效果），且保存后不可还原原图；涂白为白色不透明覆盖，不适合深色背景页；选择工具支持整笔平移、双指缩放与旋转（文字/便签不参与旋转），双指变换未做真机自动化验证；形状端点调整仅支持首尾两点（矩形/椭圆按对角调整）；压感依赖设备硬件，未真机验证；序号只能按递增顺序新增，不支持手动改数字或单独调大小；笔迹不单独存档，只作用于当前保存。

## 22. 发票 / 票据识别与报销导出

### 22.1 三种入口

| 入口 | 场景类 | 行为 |
|---|---|---|
| 发票模式 | `capture/invoice/InvoiceCaptureScene` | 单张拍摄 + 引导弹层（`INVOICE` guide），支持从文件导入（`bank_card_import_doc_file`） |
| 票据 / 收据模式 | `capture/receipt/ReceiptCaptureScene` | 拍完自动弹识别结果（偏好 `key_677_receipt_auto_show`） |
| 文档转 Excel | `capture/excel/DocToExcelCaptureScene` | 拍完进入 JSON Doc 预览（`JsonDocPreviewActivity`），表格识别与生成在云端 |

- 发票与票据共用一套“结构化字段 + 导出”骨架，区别只在识别接口与默认字段；
- 入口都带功能开关/权益判断（`IPOCheck`、`PurchaseSceneAdapter`），导出 Excel/PDF 属于会员能力。

### 22.2 识别与导出接口

| 能力 | 请求 | 关键参数 | 说明 |
|---|---|---|---|
| 发票识别 | `POST {host}/bills/ocr` | body 为图片字节流；query `token`、`cs_ept_d`、`md5`、`canvas_size`(=文件长度)、`platform=android` | 返回 `BillsOcrResponse`，可含多张票据 |
| 收据识别（旧链路） | `POST {host}receipt/ocr` | 同上 + `receipt_ocr_os` | 由配置 `receipt_ocr_os`（1/2）决定是否走新版 |
| 发票查验 | `POST {CsHosts}/bills/verify` | JSON：`invoice_type`、`invoice_no`、`invoice_code`、`invoice_date`、`invoice_sum`、`invoice_without_tax`、`verify_code` | 返回 `BillsVerifyData` |
| 批量导出 Excel | `POST {CsHosts}/bills/export`、`{host}receipt/export` | query `output_type=excel`、`title=<文档名>`；body 为 `BillsOcrData` / `Receipt[]` | 服务端直接返回 `.xlsx` 字节流，客户端边读边写文件 |

- 正式 host：`https://open.camscanner.com/edapi/`；沙箱：`https://cs2-sandbox.intsig.net/edapi/`；
- 上传前预处理：文件 > 10MB 时取最长边 1500 做 `inSampleSize` 为 2 的幂的降采样，JPEG 质量 90；
- 本地结果缓存：以图片 MD5 为键写入 `{cacheDir}/<md5>.json`，命中直接复用；重拍走 `force` 分支跳过缓存；
- 并发：`concurrency_cfg.bill` / `concurrency_cfg.receipt`，缺省 3，用固定线程池并发识别多页。

### 22.3 数据结构（`Bills`）

| 字段 | 含义 |
|---|---|
| `fields[]` | 结构化字段，每项 `{display_key, display_name, value}`，`display_name` 由服务端按语言给 |
| `invoice_type` | 发票类型（增值税专票/普票/电子票等，服务端枚举） |
| `display_kind` / `display_type` | 展示用的种类与票种 |
| `image_scan` | `{position:int[8], angle:int}`：票据在原图中的四角坐标与旋转角 |
| `originPath` / `savePath` | 原图路径 / 裁切后票据图路径 |
| `isInvalid` | 无效票（字段全空时服务端也会回一条占位记录） |
| `pageSyncId` | 关联页面，字段结果落盘文件名 `<pageSyncId>.data` |
| `verifyData` | 查验结果（见 22.5） |
| `billsType` / `ret` / `category` / `currency` | 票据类型、返回码、消费分类、币种 |

- `ret`：`0` 成功、`102` 识别失败（`isRecognizeError`）、`103` 次数用尽（`isFreeTimesUseUp` / `isDailyLimit`）；
- 常见字段 key：
  - 发票：`invoice_code`、`invoice_number`、`issue_date`、`invoice_tax_rate`、`invoice_price_without_tax`、`correct_code`（校验码）；
  - 收据：`date`、`merchant`、`subtotal`、`tax`、`amount`，金额缺失统一回填 `0.00`；
- 币种映射：`USD→$`、`EUR→€`、`GBP→£`、`JPY→Ұ`、`CNY→¥`、`AUD→A$`、其他空串；
- 收据分类固定 9 项：`None`、`Gas`、`Restaurant`、`Supermarket`、`Transportation`、`Accommodation`、`Stores`、`Medical`、`Other`。

### 22.4 多票据裁切

- 一张照片可能包含多张票据，识别结果按 `bills_list` 逐张返回；
- 每张票用 `image_scan.position`（8 个 int = 4 个点）和 `angle` 调 `ScannerUtils.trimImageFWithS(threadCtx, 原图, 输出, 四点, 角度)` 裁出独立票据图；
- 裁切在识别线程池里紧接着识别完成执行，产出 `_invoice_temp_<uuid>.jpg`，随后作为页面图片入库；
- 裁切失败（无 `image_scan`）时保留整张原图，字段仍可用。

### 22.5 发票查验

- 只对发票生效，额度来自用户属性 `CamScanner_Bills_Verify`；会员直接视为无限（`Integer.MAX_VALUE`）；
- 查验前有 1.5s 的最小 loading 时长，避免结果闪一下；
- 返回 `BillsVerifyData{state, timestamp, invoiceType, invoiceCode, invoiceNumber, invoiceDate, invoiceVerifyDate}`：
  - `invoiceVerifyDate` 优先用服务端 `timestamp`（秒）格式化，缺失时用当前时间；
  - 识别字段会回填查验结果中的 `invoiceCode/invoiceNumber/invoiceDate`，并整体挂到 `Bills.verifyData`；
- 查验失败/额度不足有独立弹窗（`InvoiceVerifyLimitDialog`、`InvoiceUtils.showVerifyFailDialog`）。

### 22.6 编辑、存储与文档归属

- `Bills` 以 JSON 存在 `<pageSyncId>.data`，文件可能经过 `ISEncryptFile` 加密；读取时先判断再解密；
- 详情页（`InvoiceDetailFragment` + `InvoiceDetailViewModel`）支持逐字段编辑、改币种/分类/备注、补拍、删除票据；
- 保存时新建或复用“发票夹 <日期>”文档（`cs_618_invoice_folder`），把每张票据图作为页面插入，并刷新页数；
- 票据字段与页面图片一一对应，删除票据会同步清理图片与 `.data`。

### 22.7 导出

| 类型 | 实现 | 说明 |
|---|---|---|
| `excel_pdf`（1） | 先 `/bills/export` 生成 xlsx，再走 `SharePdf` 打包分享 | 最常用，需会员 |
| `pdf`（2） | `SharePdf` 直接按页面导出 | 票据图 + 字段表 |
| `image`（3） | `ShareImage` 打包 zip | 只导票据图片 |

- 三种类型的埋点 key 分别为 `excel_pdf` / `pdf` / `image`；
- 导出的 xlsx 由**服务端生成**，客户端只负责把响应流写入 `{cache}/<文档名>.xlsx`，再交给 office 预览（`ExportExcelFragment`）。

### 22.8 对 PocketScan 的建议

- 识别本身是云端能力（含发票要素抽取、查验），本地无法复刻同等精度，不建议照搬；
- 本地可做的最小闭环：
  1. 用现有 PP-OCR 拿全文，按行正则抽金额（含 `¥`/`￥`/`合计`/`total`）、日期、商家首行；
  2. 做成可编辑字段表（金额/日期/商家/备注），存 Room；
  3. 导出 CSV（Excel 可直接打开）；确实要 `.xlsx` 时用最小 OOXML（`[Content_Types].xml` + sheet1.xml）手写 zip；
  4. 一张图多票据时，复用现有边缘检测做手工裁切，而不是依赖 `image_scan` 四点；
- 发票查验依赖税局/授权接口，跳过。

### 22.9 PocketScan 的实现

| 环节 | 做法 |
|---|---|
| 入口 | 文档页 → 更多 → 票据信息 |
| 抽取 | `ReceiptExtractor` 复用页面 OCR（无缓存先识别），按行规则抽日期、商家、金额、币种、分类 |
| 表单 | 每页一张卡片，日期/金额/商家/币种/分类/备注均可编辑 |
| 存储 | Room 新增 `receipts` 表（`pageId` 主键，随文档级联删除），DB v2→v3 迁移 |
| 导出 | `ReceiptCsvExporter` 输出带 BOM 的 UTF-8 CSV（页码,日期,商家,金额,币种,分类,备注），经 FileProvider 分享 |

- 代码：[ReceiptExtractor.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/core/receipt/ReceiptExtractor.kt)、[ReceiptCsvExporter.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/core/receipt/ReceiptCsvExporter.kt)、[ReceiptFieldsDialog.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/feature/document/ReceiptFieldsDialog.kt)；
- 真机验证：测试页 OCR 文本“永辉超市有限公司 / 2026年3月5日 / 合计 ¥20.50”自动填出 `2026-03-05`、`20.50`、`CNY`、`超市`；把金额改为 `21.80` 保存后 `receipts` 记录正确；导出 CSV 内容为 `1,2026-03-05,永辉超市有限公司,21.80,CNY,超市,`；
- 局限：一页只对应一张票据；规则抽取对复杂排版不准，需人工校对；不做发票查验和 xlsx。

## 23. 版面还原：图片转 Word / Excel / PPT

### 23.1 三个入口

| 模式 | 场景类 | 说明 |
|---|---|---|
| 转 Word | `capture/toword/DocToWordMultiCaptureScene` | 单张/批量、拍照/相册/PDF 导入 |
| 转 Excel | `capture/excel/DocToExcelCaptureScene` | 入口文案 “Recognize Table”，无表格时提示重拍 |
| 转 PPT | `capture/doc2ppt/DocToPPTCaptureScene` | 单张/批量，复用同一套 JSON 文档管线 |

- 三者拍完都**不是**简单图片页，而是创建 `JSON_DOCX` / `JSON_XLSX` 类型文档（`DocProperty` 的 docType），随后进入 `JsonDocPreviewActivity`；
- 页面在后台逐页上传云端做版面还原，结果以 JSON 落库（`ImageDao` 的 json 类型：Word=6、Excel=7），文档层有独立的工作状态；
- 预览页支持编辑、重拍补页、删除页、AI 改写，最后再导出为 docx/xlsx/pdf 分享。

### 23.2 图片 → JSON（`/image2json`）

| 参数 | 值 / 含义 |
|---|---|
| `cs_ept_d` | 设备标识 |
| `md5` | 图片文件 MD5（大写） |
| `platform` | `android` |
| `doc_mode` | `hybird` |
| `canvas_size` | 图片字节数 |
| `token` / `app_version` | 登录态、版本 |
| `doc_id` / `page_id` / `page_num` | 文档 syncId、页面 syncId、页码 |
| `immediate` / `image_fs_url` | 是否立即处理 / 是否返回图片地址 |
| `premium` | 是否会员（1/0） |
| `font_details` / `slice_draw` / `slice_image_url=1` | 字体细节、切片绘制、切片图地址 |
| `handwrite_optimize=1` | 手写优化 |
| `output_doc_type` | `word` / `excel` |
| Excel 专有 | `keep_external_content=1`、`excel_perview_upgrade=1`、`excel_preview_6790` |
| 引擎开关 | `doc_restore_engine_v2`、`doc_restore_word_v1_6`、`doc_restore_excel_v324`、`engine` |

- 请求：`POST {CsHosts}/image2json`，header `x_request_id` 为小写 UUID，body 是图片文件；
- 预处理：`ImageUtil.o0ooO(path, "word")` 先压缩；最长边 > 10000 或长短边比 > 8 直接跳过；
- 去重：以 `sync:<pageSyncId>` 为键，重复任务直接跳过；图片缺失时先触发 `BackScanClient` 并最多等 60s；
- 响应：`LrWordResponse.data.image_json`（版面 JSON）+ `api_args`；旧版单张接口为 `POST {CsHosts}/doc2json`；
- Excel 判定：JSON 的 `segments` 里必须存在 `TABLE` 且 `rows_height`/`cols_width` 非空，否则状态置 3（“No table detected”）；普通失败置 2。

### 23.3 JSON 版面结构

| 层级 | 关键字段 |
|---|---|
| `LrImageJson` | `pages[]` |
| `LrPageBean` | `page_size`、`page_margin`、`angle`、`orientation`、`background`/`background_url`、`header`/`footer`、`segments[]`、`doc_category`、`keep_external_content`、`json_version` |
| `LrSegmentBean` | `type`（`TEXT`/`TABLE`/`IMAGE`/`COLUMNS`…）、`box_left/top/right/bottom`、`angle`、`paras[]`、`cells[]`、`rows_height`/`cols_width`、`row_num`/`col_num`、`color`/`format`/`justification`/`wrapping`、嵌套 `segments[]` |

- `COLUMNS` 用来表达多栏版面，内部再嵌 `TABLE`/`TEXT`；
- 编辑后的 JSON 会计算 `p_md5` 并回传（`UploadJsonFileCallable`，`sync_state=6`），实现多端同步；
- 预览端用同一份 JSON 做 Word 流式排版 / Excel 网格渲染，PDF 导出也有本地 `PdfConvertImpl`。

### 23.4 预览、编辑与导出

- `JsonDocPreviewActivity` + `JsonWordDocPreviewFragment` / `JsonExcelDocPreviewFragment` 负责渲染与编辑；
- 导出 `docx/xlsx/pdf` 走 `JsonDoc2OfficeConverter`：先 `LocalNewPreprocessor` 本地预处理 + `ServerSyncPreprocessor` 同步，再经 `IPOCheck` 权益校验调用云端转换；
- Word/Excel 导出有次数与会员限制（`Pic2WordTimesChecker`、`RightsInterceptor`、`JsonDocPurchaseShareOpt`）；
- 分享使用 `SharePic2WordFile` / `SharePdf`，与普通文档分享同一套面板。

### 23.5 拍投影 PPT（另一种模式）

- `capture/ppt/PPTCaptureSceneV2` + `PptManager` 是“拍屏幕上的 PPT”模式，与上面的“文档转 PPT”不是一回事；
- `PPTCaptureV2MoireAnimHandler` 处理摩尔纹，`PPTCaptureV2RotationHelper` 自动摆正，`PPTCaptureV2FilterModeHelper` 切换屏幕/投影滤镜，`PPTScaleCallback` 约束缩放；
- 目标是把投影画面拍成干净的一页，后续仍按普通图片页处理。

### 23.6 对 PocketScan 的建议

- 版面还原模型与 office 转换都在云端，本地不可复刻；可做“轻量结构化”：
  1. PP-OCR 的每行结果已带四点坐标，按 `y` 聚类成段、按 `x` 缩进判断栏位，生成 HTML/纯文本流；
  2. 导出 `.docx` 用最小 OOXML（document.xml 段落 + run），或直接分享 HTML/RTF；
  3. 表格用 Hough/直线检测找框线，按行列切分单元格，导出 CSV（已有票据导出可复用）；
  4. “拍 PPT”可复用现有去摩尔纹/透视能力，只做单页裁切增强，不做 PPT 生成。

## 24. 拍照翻译

### 24.1 Android 侧编排

- 入口：`CaptureMode.TRANSLATE` + `capture/translate/FlutterTranslateNewCaptureScene`，单拍/连拍、相册、PDF 导入都支持；
- 拍摄后：保存原图 → 多图裁剪/旋转（`MultiImageEdit`）→ 写入页面表 → 生成 `TranslateV3PageEntity`；
- 批量结束调用 `FTransRouterManager.startTranslateHomePage`，打开 Flutter 路由 `/translate`，参数：

| 参数 | 内容 |
|---|---|
| `data` | `TranslateV3PageEntity[]` 的 JSON |
| `docId` / `sourceDocId` | 文档 id |
| `isNewDoc` / `isFromCamera` / `isFromGalleryImport` / `isFromListFuncRec` | 来源标记 |
| `from_lang` / `to_lang` | `Lang` JSON（key/name/nativeName） |
| `from_part` | 入口埋点（`cs_scan`、`cs_ocr_result` 等） |

- `TranslateV3PageEntity` 关键字段：`imageSyncId`、`imagePath`（显示用）、`rawPath`（原图）、`border`（四点裁剪）、`rotation`/`rawExifRotation`、`fontPath`（HanSansCN 字体缓存）、`oriLrData`/`transLrData`（原文/译文版面 JSON）、`transRenderData`（渲染片段）、`rlBgPath`（擦除原文后的底图）；
- 语言对默认跟随界面语言（中文 → `zh-Hans`，否则 `en`），存在 `sp_cur_trans_from_lang` / `sp_cur_trans_to_lang`；
- 翻译执行与译文重绘在 Flutter 侧（`libapp.so`）；Android 通过 `TranslateBackgroundPlugin` 同步删除页/刷新，`observePageDeleted` 处理页被删；
- 配置 `translate_optimization_v2`：0 走旧链路（保存后轮询等待完成），≥1 走新链路直接进入结果页。

### 24.2 对 PocketScan 的建议

- 不自行实现翻译模型：用 ML Kit 离线翻译或在线翻译 API；
- 最小闭环：OCR 段落 → 翻译 → 以“原文/译文对照列表”展示，支持复制，不做原位重绘；
- 若要做“译文图片版”：按原文行框填白后用译文重绘，字体与排版只能近似，收益低、成本高，建议后置。

## 25. 书籍 / 双页拆分（BookSplitter）

### 25.1 入口与交互

- 拍摄模式：`CaptureMode.BOOK_SPLITTER`，场景类 `capture/book/BookCaptureScene`；
- 取景框中线用 `BookSplitterPreview` 绘制（竖屏画竖虚线，宽屏/横屏画横虚线，默认 20dp 内边距），提示用户把书脊对准中线；
- 支持单拍与连拍；拍完进入后台队列，缩略图显示"已拆页数"，点缩略图可查看/丢弃；
- 自动翻页（可选）：`BookAutoTurnManager` 用 `PageScanner.InitDetectFrameTurnPage(10)` 初始化，持续用预览帧判断是否翻页，命中后倒计时自动拍下一张；
- 首次进入有引导页（`R.string.cs_646...` 一类的书籍模式说明）。

### 25.2 拆分算法

| 步骤 | 调用 | 说明 |
|---|---|---|
| 解码 | `ScannerUtils.decodeImageS(path, false)` | 得到原生 image struct 指针 |
| 检测 | `PageScanner.ScanImgPNew(ptr, outBorders[16], mode)` | `mode=2` 双页、`0` 单页；返回值=检测到的页数，`outBorders` 填两页四角（每页 8 个 int） |
| 越界修正 | `BookSplitterAndSaveTask` 内 `m30904O00` | 把四点限制在图像宽高内 |
| 方向判定 | `PageScanner.getDocDirectionPtr(ptr, sessionId, 0.5f)` → `ScannerUtils.getRotation` | 返回 0/90/180/270 |
| 左右交换 | `BookSplitterModel.swapBorders` | 双页且方向为倒置时交换左右半页 |
| 日漫顺序 | `PreferenceHelper` 开关 | 从右往左阅读时再次交换左右页；`bookmode_text_angle_6730` 控制文字角度修正 |

- `ScanImgPNew` 的返回值与 `BooksplitterUtils.m30939o0` 配合：返回 0/1 时只保留有效的一半，返回 2 时输出两页；
- 单页模式下即使拍到双页也只输出一页，避免误拆。

### 25.3 裁剪与增强

- `BooksplitterUtils.bookTrimAndEnhance`：对每页四角先经 `HightlightRegion` 圆整，再把每页任务提交到固定 2 线程池；
- 输出尺寸预估：`PageScanner.GetDewarpImageWH(border, inSize, outSize, false)`，再按原图比例缩放；
- 增强模式取自 `FilterModeManager(CaptureMode.BOOK_SPLITTER)`，与普通页面同一套滤镜；超清滤镜（`-12`）走 `BookUseSuperFilterHelper`；
- 去模糊开关（`DeBlurUtils.isDeBlurOn`）开启时先 `ScannerUtils.deBlurImagePtr`；
- 每个半页产出三条路径：原图 raw、增强图 image、缩略图 thumb；`ScannerEngine.createEmptyImageS` 用于预占位。

### 25.4 入库与命名

- `BookSplitterManager.insertSpliceImage`：批量 `ContentProviderOperation` 插入，页码从当前文档页数 +1 递增；
- 页面属性包含 raw/image/thumb 路径、`border`（`DBUtil` 换算到原图坐标）、`orig_rotation`、增强模式；
- 新文档标题为"扫描书籍 + 时间"（`BooksplitterUtils.createBooksplitterTitle`），已有文档则追加；
- 插入后 `SyncUtil` 标脏，与普通扫描页一致；失败时清理已写文件；
- 处理队列为 `LinkedBlockingDeque(100)`，串行拆分、内部并发裁剪，缩略图数量即队列深度。

### 25.5 对 PocketScan 的建议

- 本地可做轻量双页拆分，不需要 native：
  1. 灰度后做纵向梯度投影（Sobel + 列求和），取中间区域的暗谷作为书脊候选；
  2. 中线两侧文字宽度都足够才判为双页，否则按单页；
  3. 左右各用一个四边形裁切（复用现有 `DocumentEdgeDetector` / LSD 结果）；
  4. 复用现有透视矫正、曲线拉直与滤镜；
- 自动翻页依赖持续预览帧与模型，不建议复刻；
- 阅读顺序（右→左）做成开关即可；书脊弯曲可用中间窄条做简单去弯；
- 「跨页合并」（`CrossPageMergeActivity`，错题本场景）方向相反，暂不做。

### 25.6 PocketScan 的实现

| 环节 | 做法 |
|---|---|
| 入口 | 文档页 → 更多 → 拆分双页 |
| 检测 | `DoublePageSplitter.detectSpine`：降采样到 480 宽，灰度列投影求暗度，在中央 25%~75% 平滑后找局部峰值，要求比中位数高 10、比两侧均值高 6 |
| 切分 | 按书脊 x 竖直切成左右两张，不回收原图 |
| 入库 | 左半页覆盖当前页，右半页用 `addPageAfter` 插入下一页，后续页面 `orderIndex` 顺延 |
| 反馈 | 返回成功拆分的页数，提示“已拆分 N 页双页”或“未检测到双页” |

- 代码：[DoublePageSplitter.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/core/imaging/DoublePageSplitter.kt)；
- 真机验证：1200×1600 合成双页（书脊 x=590~620，两侧各 8 行文字），拆分后得到 600×1600 左右两页，两页内侧边缘灰度均值均为 70（书脊带），左右文字各自保留，文档页数 1→2；
- 局限：只支持竖直书脊且拍摄较正，倾斜/弯曲书脊会切不齐；未做自动翻页与左右阅读顺序开关；拆分后左页 OCR 缓存会清空。

## 26. 分享与打印

### 26.1 分享类型

| 类型 | 类 | 说明 |
|---|---|---|
| 图片 | `share/type/img/ShareImage` | 单张/多张 JPG，可叠加免费水印 |
| 长图 | `share/type/img/ShareLongImage` | 多页纵向拼接后分享 |
| 拼图 | `share/type/img/SharePuzzle` | 2/4 宫格拼版 |
| 保存相册 | `share/type/img/ShareSaveDCIM` | 页面图/PDF 转图片写入相册 |
| PDF | `share/type/PdfShare`、`BaseImagePdf` | 图片版 PDF；可选加密/水印 |
| Word / Office | `ShareWord`、`ShareOffice`、`ShareOfficeByEmail` | JSON 文档转 docx/xlsx 后分享 |
| 邮件 | `ShareEmail` | 直接走邮件客户端 |
| 打印 | `ShareAirPrint` | 走系统 AirPrint/打印面板 |
| 链接 / 发送电脑 | `share/type/link/SendToPc` + `ShareOptimization` | 上传后生成链接或给电脑端拉取 |
| 翻译结果 | `FlutterTranslateShareWord` | 译文文档导出 |

- 统一由 `ShareHelper` / `ShareHelperV2` 分发，所有类型继承 `BaseShare`；
- 分享前会统一做「格式转换 → 压缩 → 可选的免费水印」三步。

### 26.2 免费水印策略（`ShareFreeWatermarkControl`）

- 开关来自商品配置 `free_remove_watermark_times.watermark_switch`，为 0 时不启用该策略；
- 付费版/会员直接无水印；
- 非会员每月有 `monthly_free_times` 次免费去水印额度：本地按服务器 `service_time` 判断跨月并重置计数；
- 额度以服务端 `CamScanner_Watermarks` 余额为准，`tryDeductionWatermark` 扣减成功后写回本地；
- 配置 `us_share_watermark_free > 0` 时可额外放宽；
- 分享图片时由 `ShareImage` 根据上述判断决定是否叠加水印（水印渲染见 21.2）。

### 26.3 链接分享上传（`ShareOptimization`）

- 文档拆成三类对象上传：
  1. 页面描述 `.jpage`（页码、旋转、边框等）；
  2. 原始/增强图片；
  3. office 版面 JSON（`pic_2_office` 的缓存文件）。
- 每个对象对应一个 `UploadAction`/`UploadState`，带进度与取消；上传失败可中断整体流程；
- 文件名带页面 syncId 与 md5，传输内容可用 `AESEncUtil` 加密；
- 并发上限 15（`m87632o0` 返回 15），与 `SendToPc` 配合供电脑端拉取。

### 26.4 打印

入口 `PrintTypeDialog` 提供两种方式：

| 方式 | 链路 | 说明 |
|---|---|---|
| 应用内打印 | `PrintUtil.printDocImpl` → `PrintAssistActivity` → `GpyDelegateImpl` / Quyin printkit | 连接品牌打印机，支持 A4/照片纸、批量扫描后直接打印 |
| 系统打印 | `SystemPreviewActivity` → `CsPrintImageAdapter`（`PrintDocumentAdapter`）→ Android 打印服务 | 无需装打印机 App，兼容任意打印服务 |

系统打印适配器 `CsPrintImageAdapter` 的关键处理：

- 页图最长边 > 3000 时按 2 的幂降采样，`inMutable=true`；
- 黑白模式：`ColorMatrix.setSaturation(0)` 后画到 `RGB_565`；
- `PrintInfo.orientation == 1` 时旋转 90°；
- `PrintInfo.scaleMode == 2` 用 `Math.max` 填满页面，否则 `Math.min` 适配（默认 `scaleMode=1`、`orientation=2`）；
- 用 `PrintedPdfDocument` 逐页绘制，`onLayout` 返回页数，`onWrite` 输出 PDF 给打印服务。

### 26.5 对 PocketScan 的建议

- 分享：现有 `ACTION_SEND + FileProvider` 已够用，补「分享 JPG」和「保存到相册（MediaStore）」；
- 水印：本地版不做付费策略，给一个「分享时加水印」开关即可，复用 `WatermarkStamper`；
- 打印：直接用 Android Print Framework，自定义 `PrintDocumentAdapter`，参考 3000px 降采样、黑白转换、fit/fill 两种缩放；不接第三方打印 SDK；
- 长图/拼图分享可复用现有 `LongImageStitcher`，不必单独造轮子。

### 26.6 PocketScan 的长图导出

| 环节 | 做法 |
|---|---|
| 入口 | 文档页 → 更多 → 导出长图 |
| 拼接 | `LongImageExporter.export` 调 `LongImageStitcher.stitch`：有重叠做特征融合，无重叠按高度纵向堆叠 |
| 输出 | JPEG（质量 92）写入 `cache/exports/<标题>_长图_<时间戳>.jpg` |
| 分享 | FileProvider + `ACTION_SEND`（`image/jpeg`），可直接从分享面板保存到相册 |

- 代码：[LongImageExporter.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/core/export/LongImageExporter.kt)；
- 真机验证：1200×1600 的 PAGE 1 / PAGE 2 两页导出为 1200×3200，上下内容正确，分享面板正常弹出，文件约 68KB；
- 局限：产物在 cache 目录，系统清理后失效；「保存相册」由分享面板完成。

### 26.7 PocketScan 的页面导出 JPG

| 环节 | 做法 |
|---|---|
| 入口 | 文档页 → 更多 → 导出 JPG |
| 导出 | `PageImageExporter.exportToGallery` 逐页压缩 JPEG 92 写入相册 `Pictures/PocketScan` |
| 兼容 | Android 10+ 用 `MediaStore` + `RELATIVE_PATH` + `IS_PENDING`；9 及以下写应用外部目录并 `MediaScannerConnection` 通知 |
| 反馈 | 返回成功张数，提示“已导出 N 张到相册” |

- 代码：[PageImageExporter.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/core/export/PageImageExporter.kt)；
- 真机验证：1200×1600 页面导出为同名 JPG（1200×1600，约 19KB），落在 `Pictures/PocketScan`，内容正确；
- 局限：Android 9 及以下文件实际在应用外部目录，卸载应用会被清理。

## 27. 云同步（TianShu）

### 27.1 状态字段

文档/页面表上有一组同步字段（从查询条件推断）：

| 字段 | 作用 |
|---|---|
| `sync_state` | 整体状态：`-1` 待上传、`0` 正常、`1/2/3/5` 中间态、`7` 已上传原图/完成 |
| `sync_extra_state` | 附加状态（0 正常 / 1 待定 / 2 特殊），配合主状态使用 |
| `sync_doc_id` / `sync_image_id` | 云端文档/页面 id |
| `sync_jpage_state` | 页面描述 `.jpage` 的上传状态 |
| `sync_raw_jpg_state` | 原图备份的上传状态 |
| `office_file_sync_state` | Office/JSON 文档文件状态 |
| `modified` / `last_modified` | 本地与云端版本时间戳，用于冲突判断 |

- 页面级还有 `sync_jpg_error_type` 等错误位，失败后可单独重试；
- 文档同步与页面同步分开推进，互不阻塞。

### 27.2 触发条件

- 必须已登录且网络可用；开启「仅 WiFi 同步」时，移动网络下只提示不执行；
- 网络恢复广播（`ConnectReceiver` / `NetWorkConnectReceiver`）会拉起同步；
- 本地增删改后由 `SyncUtil` 标脏（`sync_state = -1` 等），再交给 `SyncThread`；
- `PriorityUploadDocManager` 让最近打开/修改的文档优先上传。

### 27.3 同步线程与队列

- `SyncThread` 是单例 + `Handler` 消息队列，挂载一组 `AbstractSyncOperation`；
- 每轮大致顺序：`DirSyncFromServer`（目录）→ `DocSyncOperation`（文档/页面）→ `TagSyncOperation`（标签）→ 优先文档上传；
- 具体上传/下载由 TianShu `SyncApi` 执行，回调 `SyncState` 与进度；
- 失败按对象记录 `SyncErrorCode(jpgErrorCode, jpageErrorCode, jdocErrorCode)`，下一轮只重试失败项；
- 图片上传是并发的，下载由 `ImageDownloadControl` 批量调度。

### 27.4 上传内容

| 对象 | 文件 | 内容 |
|---|---|---|
| 文档 | `.jdoc`（`DocJson`） | 标题、目录、时间、页数、标签、属性 |
| 页面 | `.jpage`（`PageJson`） | 页序、旋转、边框、滤镜、原图/增强图、OCR 状态 |
| 图片 | `.jpg` | 增强图；可选原图（`image_backup` / `sync_raw_jpg_state`） |
| 版面 | `.json` | Word/Excel 的 JSON 版面（`JSON_DOCX` / `JSON_XLSX`） |
| 其他 | `OcrJson` / `MarkJson` / `PenJson` / `TagJson` / `RewardJson` | OCR 结果、标注、手写、标签、激励 |

- 图片走流式上传（`PageUploadAction.FFInputStream`），带 md5 与长度校验；
- 下载可先取压缩图（`/download_resize_jpg`），需要时再拉原图；
- 本地文件可能经 `ISEncryptFile` 加密，同步前解密、下载后按需再加密。

### 27.5 下载与补偿

- 先拉目录与文档元数据，再按页面 `sync_state` 过滤（排除 1/2/5 表示本地已有）；
- 图片批量下载后写入 `pages` 目录，刷新数据库并重建缩略图；
- 版本升级后 `CompensateDocSyncManager` 会补拉缺失的页与文件，按顺序安装并记录进度；
- 冲突处理以 `modified` / `last_modified` 与同步状态为准，本地较新的改动优先上传。

### 27.6 对 PocketScan 的建议

- 个人项目不必自建账号与云端；优先做「备份/恢复」：
  1. 文档元数据 + 页面图打包 zip，内含 `manifest.json`；
  2. 手动或定时备份到 SAF 目录 / WebDAV；
  3. 恢复时按 manifest 重建文档与页面顺序；
- 若要多端：每文档一个 manifest、图片按 md5 内容寻址，状态只用 `pending / uploading / synced / failed` 四态即可；
- 本地加密可参考 `ISEncryptFile` 的思路：AES + 文件头标记，读取时先解密再解码。

## 28. 文档加密与电子签名

### 28.1 文件夹加密（DirEncrypt）

- 4 位数字密码，入口在文件夹菜单，设置/修改/校验/引导四个 Fragment（`DirEncryptSetFragment`、`DirEncryptVerifyFragment`、`DirEncryptCheckFragment`）；
- 密码哈希：`MD5("Intsig_" + pwd)`（`DirEncryptUtil.m54005O`），同时存本地 `key_dir_encrypt_pwd` 与云端同步属性 `dir_pwd`（`DirPwdData.dir_pwd`）；
- 访问加密文件夹时由 `DirEncryptLoginInterceptor` 拦截：
  - 本次进程内已验证过则直接放行；
  - 开启生物识别时跳 `/bio/auth`（`BioAuthActivity`）；
  - 否则跳 `/dir/encrypt` 输入密码；
- 忘记密码走 `lost_password` 分支：清空 `dir_pwd`、重置本地状态并埋点；
- 辅助能力：`DirEncryptGuideDialog` 新手引导、`EncryptUpgradeDialog` 会员升级、`BatchEncryptDocTipDialog` 批量加密提示；
- 注意：文件夹加密是**逻辑锁**，页面图片文件本身未加密，只控制 UI 访问。

### 28.2 单文档加密（DocEncrypt）

- 密码按文档绑定：`AESEncUtil.encrypt(docSyncId + password, EncType.SecurityCheck)`（`DocEncryptUtils.O8`）；
- 支持设置、修改、移除、忘记密码（`DocEncryptActivity` + `DocEncryptOpClient` + `DocPasswordSettingDialog` / `ChangeDocPwdDialog` / `CancelDocPwdDialog` / `UnlockDocPwdDialog`）；
- 打开加密文档先校验密码，验证通过后本次会话内可访问；
- 导入加密 PDF 时弹 `DialogSkipEncryptPdf`（跳过或输入密码）；
- 导出时可生成带密码的 PDF（`HDImageManager.tryEncryptPdf`）。

### 28.3 电子签名（ESign / newsign）

| 数据字段（`ESignInfo`） | 含义 |
|---|---|
| `sid` / `encrypt_id` | 签署任务 id / 加密标识 |
| `file_status` | 文件状态（草稿/已发起等） |
| `sign_status` | 签署状态（未签/完成） |
| `real_sign` | 是否实名签署 |
| `user_role` / `share_with_me` / `share_channel` | 角色、是否分享给我、分享渠道 |
| `expire_time` / `finish_tm` | 截止时间 / 完成时间 |
| `manager_nickname` / `url` | 发起人 / 详情链接 |

流程：

1. 选文档 → `ESignHelper.createTempDoc` 复制为 PDF 到 `ESignDir`；
2. 添加签名（手写板、`SignatureDao` 签名库、拍照签名，见 21.1）；
3. 选择签署人（通讯录 / 邀请链接 / 微信小程序）并设置截止时间；
4. 实名认证（`ESignRealNameAuthWebAction` 打开 H5）后才能正式签署；
5. 签署后服务端记录签名与时间戳，生成签署报告/公证报告（`ESignReport`、`NotarialReport`）。

- 配置开关：`esign_v1`、`esign_login_opt`、`esign_pdf_local_exec`（本地执行 PDF 签名）、`esign_pay_login_order`；
- 分享：签署邀请链接（微信小程序）、完成通知、报告分享；
- 合规能力（实名、时间戳、公证）全部依赖云端/第三方，本地不产生法律效力凭证。

### 28.4 对 PocketScan 的建议

- 文件夹锁：4 位 PIN + `SHA-256(salt + pwd)` 存 `EncryptedSharedPreferences`，进入文件夹验证一次；可选 `BiometricPrompt`；不要照搬 `MD5("Intsig_" + pwd)`；
- 单文档密码：Room 存 `hash(docId + pwd)`，打开时校验；导出加密 PDF 暂缓（Android 无内置 PDF 加密，需 PDFBox/PDFium）；
- 电子签名：不做完整签署平台；可提供“签名图 + 日期”的离线签章（复用现有签名与水印），并明确提示不具备法律效力。

## 29. 证件照制作

### 29.1 入口与交互

- 拍摄场景 `CertificatePhotoRefactorCaptureScene`（`CaptureMode` 证件照）：
  - 默认前置摄像头，切换摄像头有一次性提示（`key_663_had_show_camera_switch_tips`）；
  - 底部是规格 SKU 横向列表，拍完自动选中当前规格；
  - 未登录时先走合规登录（`LoginForComplianceDialog`、`CSLoginCaller`）；
- 拍完进入 `CardPhotoMakeLoadingActivity` 上传制作，完成后到 `CertificatePhotoPreviewActivity` 预览与保存；
- 也支持相册导入。

### 29.2 制作接口

| 接口 | 说明 |
|---|---|
| `POST {CsHosts}/third_api_card_make` | 提交制作：`fid`、`url`、`product_id`、`is_beautify`、`is_enhance=1`、`bg_color`、`clothes_id`、`is_diy`、`mm_width/mm_height`、`px_width/px_height` |
| `GET {api}/query_card_photo` | 按 `order_id` 查询结果，参数含 `token/cs_ept_d`、`pay`、`distributorid`、`language`、`app_type` |
| `GET {CsHosts}/get_third_card_image` | 取缓存/成品图 |
| `POST {CsHosts}/add_certification_log` | 制作埋点 |
| `GET {CsHosts}/query_property_use_count` | 查询 `CamScanner_Profile_Card_Format` 的当月使用次数 |

- 抠图、换背景、美颜、换装全部在云端完成；客户端只负责拍照、上传、轮询结果和展示；
- `pay` 参数区分付费/免费通道，免费用户有额度限制。

### 29.3 规格与排版

- `SkuEntity`：`category_id`（1 英寸 / 2 签证 / 3 证件）、`dpi`、`mm_width/mm_height`、`px_width/px_height`、`product_id`、`name`、排序字段；
- `IdPhotoInfo`：`product_id`、`bg_color`、`is_beautify`、`clothes_id`、`mm/px` 尺寸、结果 `url`、`error_prompt`；
- 结果会生成 3 页：高清照、排版照（typeset）、原图；
- `CertificateJigsawUtil` 支持 `TYPE_14_18`、`TYPE_14_20`、`TYPE_16_20`、`US_PASSPORT` 四种排版，在 6 寸相纸上按 mm 规格排多张；
- 规格列表与排版类型来自服务端下发，客户端只做展示与拼版。

### 29.4 对 PocketScan 的建议

- 本地可做「简易证件照」：
  1. 规格预设：1 寸 25×35mm、2 寸 35×49mm、小二寸 33×48mm，按 300dpi 换算像素；
  2. 人脸检测：ML Kit Face Detection，按“头顶留白 + 下巴位置”自动裁切；
  3. 背景替换：ML Kit Selfie Segmentation 或人像分割，替换白/蓝/红纯色背景；
  4. 导出单张 + 6 寸排版（如 8 张 1 寸），复用现有打印/分享链路；
- 不做 AI 换装、精修美颜与各国签证规格库（后续可用配置表扩展）；
- 不做实名/活体等合规能力。

## 30. 智能擦除与错题扫描

### 30.1 智能擦除（SmartErase）

- 入口：图片控制台、文件夹、拍照后均可进入 `SmartEraseActivity`（`SmartEraseUtils.m90011o` 打包 `SmartEraseBundle`）；
- Bundle 内容：输入图片路径列表、输出路径列表、`ParcelDocInfo`（保存到文档/新建）、是否自动裁切、是否保存为新文档/直接替换、来源标记、docId；
- 结果通过 Activity result 返回 `SmartEraseResultData`（结果图列表、原图列表、docId）；
- `SmartEraseDocumentCreator` 按配置新建文档或直接替换原页，`SmartEraseDocHelper` 负责标题与文档信息；
- `SmartEraseShareActivity` 可直接分享擦除结果。

### 30.2 擦除接口

| 项 | 内容 |
|---|---|
| 请求 | `POST {CsHosts}/erase_note`，multipart 图片 |
| 参数 | `token`、`cs_ept_d`、`ttype`（`question` 等） |
| 返回 | `SmartEraseResponse{ret, data{image, errorCode}}` |
| 次数用尽 | `ret = 10020006` → `EraseLimitException` |
| 敏感内容 | `data.errorCode = 1099` → `SERVER_FAILURE_DATA_SENSITIVE` |
| 成功 | 下载 `data.image` 到本地 `erase_wrong_*.jpg` |

- 擦除模型完全在云端，客户端只做上传、结果落库与前后处理。

### 30.3 错题扫描（WrongScan）

每页处理顺序：

1. `EraseAndBoxQuestionHandler` 先调 `/erase_note` 去掉手写答案；
2. 再调 `TopicDetectApi`：`POST {CsHosts}/question/ocr`，参数 `token`、`cs_ept_d`、`md5`、`canvas_size`，附加 `question_scan=1`，body 为图片字节；
3. 返回 `QuestionOcrResponse.data.ocr_result.lines[]`，每行带 `poly[8]` 与 `property`，转成 `QuestionBorder(RectF)`。

- `WrongScanPreviewActivity` + `QuestionSelectionFragment(V2)` 展示题目框，支持手动画框、删除、跨页合并（`CrossPageMergeActivity`）；
- 结果按题目裁剪保存为错题；错题本的拼版打印由 `topic` 包的 `JigsawTemplate`、`PaperSize`、`TopicPreview` 完成；
- 擦除失败（次数/敏感）时该页可跳过或重试，框题仍可继续。

### 30.4 对 PocketScan 的建议

- 不做云端擦除；本地可做「轻量去手写」：
  1. 灰度 + 自适应阈值区分印刷体与手写（笔画宽度、连通域尺寸、颜色）；
  2. 用 OCR 行框定位文字，按色相过滤蓝色/铅笔色手写；
  3. 剩余连通域用 OpenCV `inpaint` 填补纸面；
  4. 效果有限，提供“手动涂抹擦除”兜底；
- 错题扫描可本地做「行框 → 题目框」：PP-OCR 行坐标按纵向间距聚类成题，支持手动画框与导出题目图片；
- 跨页合并可复用长图拼接思路（上下拼接 + 裁切）。

## 31. 公式识别

### 31.1 入口

- 拍摄模式：`capture/topic/formula/FormulaCaptureScene`，取景框提示对准公式，拍完直接识别；
- 也可从文档页/图片进入（`FormulaResultActivity`、`ImageListActivity`）；
- 批量识别结果由 `BatchFormulaResultFragment` 汇总展示。

### 31.2 识别接口

| 能力 | 接口 / 类 | 说明 |
|---|---|---|
| 公式 OCR | `formula_ocr`（`FormulaOcr`） | 返回 `ResultData{formulaOcrDatas[], topicDatas[]}` |
| 公式/题目提取 | `formula_extract`、`formula_extract_select`（`FormulaTopicExtract`） | 把整页里的公式与题目分开，支持框选复识 |
| 题目 OCR | `POST {CsHosts}/question/ocr` | 与错题扫描共用，返回行框与属性 |

- 识别结果行结构 `FormulaLineData`：`id`、`poly[8]`（行四边形）、`text`（公式文本/LaTeX 写法）、`pageId`；
- 题目行结构 `TopicLineData` 类似，额外带题目属性；
- 请求参数与其它 OCR 接口一致：`token`、`cs_ept_d`、`md5`、`canvas_size`，body 为图片；
- 免费次数与会员权益由 `FormulaControl`、`FormularRevenueStrategyUtils` 控制。

### 31.3 结果处理

- 结果列表按行渲染公式（本地公式渲染或 WebView），支持编辑、删除、多选、复制；
- 保存/分享到 Word：`shareWordWithFormula`、`shareWordWithTopic`，把公式转成 Word 公式或图片；
- 识别错误可通过 `BadCaseImgUpload` 上传原图与结果，用于回流；
- 批量模式支持多页公式/题目合并导出。

### 31.4 对 PocketScan 的建议

- 本地做完整公式识别不现实，可选：
  1. 接入数学 OCR 模型的移动端版本（LaTeX-OCR / pix2tex 的 ONNX/TFLite 转换）；
  2. 用现有 OCR 行框 + 启发式筛公式行（含 `=`、`∫`、`∑`、`√`、上下标等符号密度高）；
  3. 结果以 LaTeX 文本展示，支持复制；渲染可用 KaTeX WebView；
  4. 不做 Word OMML 转换，导出图片或纯文本即可；
- 只做“公式收藏”时，保存行图 + LaTeX 文本就够用。

## 32. 银行流水识别

### 32.1 入口与流程

- 文档/图片入口选择「银行流水」，由 `BankCardJournalViewModel` 组织；支持相册、PDF 导入与多页批量；
- 识别是异步任务：
  1. 提交：`POST /bankbills/page/batch`，参数 `doc_id`，body 为 `page_list[{page_id, upload_time}]`；
  2. 轮询：`GET /bankbills/result/query/page?doc_id=&page_id=` 获取单页结果；
- 结果页 `BankCardJournalResultFragment`：左侧原图、右侧交易表格，支持逐页切换与错误提示；
- 服务基址：生产 `https://cs8.intsig.net/edapi`，沙箱 `https://cs1-sandbox.intsig.net/edapi`。

### 32.2 数据结构

`BankCardJournalResultData`（单页结果）：

| 字段 | 含义 |
|---|---|
| `title` | 银行/账单标题 |
| `self_name` / `self_account` | 户名 / 账号 |
| `start_trade_data` / `end_trade_data` | 起止交易日期 |
| `income` / `expenses` | 收入 / 支出合计 |
| `count` | 交易笔数 |
| `trade_list[]` | 交易行列表 |
| `angle` / `width` / `height` / `upload_time` | 原图方向、尺寸、上传时间 |

`BankCardJournalPageItemData`（交易行）：

| 字段 | 含义 |
|---|---|
| `trade_data` | 交易日期 |
| `other_name` | 对方户名 |
| `summary` | 摘要/用途 |
| `trade_amount` | 交易金额 |
| `rest_amount` | 余额 |
| `expect_trade_amount` | 校验金额 |
| `err_type` | 校验错误类型 |
| `position` | 该行在原图中的四边形 |

- `err_type` 与 `expect_trade_amount` 用于金额核对，识别异常行会在列表标记。

### 32.3 导出与分享

- `POST /bankbills/result/export/v2` 返回 Excel 字节流（服务端生成，客户端落盘）；
- 支持导出 Excel、与发票合并导出（`shareExcelWithInvoice`）、保存到相册、单页分享；
- 删除单页结果：`POST /bankbills/result/delete/page`（`doc_id` + 页码）。

### 32.4 对 PocketScan 的建议

- 不做银行模板级流水识别；本地可做「记账式流水」：
  1. OCR 全文 + 表格线检测（Hough）切分行列；
  2. 按列关键词（日期/摘要/金额/余额）映射，金额用正则校验；
  3. 汇总收入/支出，导出 CSV（复用票据导出）；
  4. 可与发票条目合并导出 CSV；
- 不做银行模板适配与对账校验，保持通用表格解析即可。

## 33. 其它能力：录音笔记 / 扫描计数 / 文档转换工具

### 33.1 录音笔记（核对结论）

- 全包扫描后，**本版本没有独立的录音/语音笔记模块**：没有录音笔记的 Activity/Service，也没有 `AudioRecord`、`SpeechRecognizer` 引用；
- `android.media.MediaRecorder` 只在硬件扫描仪模块被引用，对应文案 `cs_720_scanner_22`（“正在录音 / Recording audio...”）、“Record Again”、“Couldn't record”，属于 Apex 1 AI Scanner、P1/P2 便携打印机的设备配对/录音，不是手机端笔记功能；
- 手写笔记由 `com/intsig/note/engine`（GL 绘制、笔/橡皮、历史栈、页/附件）+ `com/intsig/notes` 的 `NoteActivity` 提供，即书写垫，不含音频；
- 结论：录音笔记在该 APK 中不存在，后续不做。

### 33.2 扫描计数（CountNumber）

- 入口：`CaptureMode` 计数，场景 `capture/count/CountNumberCaptureScene` + `CountNumberFragment`/`CountNumberActivity`，先框选/拍摄待计数区域；
- 接口：

| 接口 | 参数 | 返回 |
|---|---|---|
| `POST {CsHosts.m24884O()}/count/v2/classify` | `token`、`cs_ept_d`、`md5`、`canvas_size`、`platform=android`、`auto_match=1`，body 为图片 | `ClassificationData{CamScanner_Counter, image_id, count_result}` |
| `POST {CsHosts}/count/v2/match` | `token`、`cs_ept_d`、`category=N`，JSON body | `MatchData`（手动选类别后重新匹配） |

- `FullCountResult`：`category`（类别）、`number`（数量）、`area`（区域）、`position`（每个目标的点/框坐标）；
- 客户端把 `position` 转成 `Rect` 叠加编号点，支持手动加点/删点（`CountNumberUIState.AddState` / `DeleteState` / `ClassificationChoiceState`）；
- `CamScanner_Counter` 是剩余次数，用尽时 `useUpCount=true` 并弹提示；
- 计数模型（分类 + 匹配）在云端。

### 33.3 文档转换工具（CSAIDocumentConvertHelper）

统一入口 `CSAIDocumentConvertHelper.convert(activity, ConvertConfig)`，按场景 `type` 分发：

| type | 转换器 | 作用 |
|---|---|---|
| `CSToWordPage` | `ToWordDocumentConverter` | 图片/PDF 转 Word |
| `CSToExcelPage` | `ToExcelDocumentConverter` | 图片/PDF 转 Excel |
| `CSToPPTPage` | `ToPPTConverter` | 转 PPT |
| `CSDocToLongPicPage` | `ToLongImgDocumentConverter` | 转长图 |
| `CSDocToPicPage` | `PdfToImageConverter` | PDF 转图片 |
| `CSDocExtractPage` | `ExtractDocumentConverter` | 提取页面/拆分 |
| `CSAiPicDetectDocSelect` | `AiImageDetectConverter` | 智能选图 |
| `CSDocEncryptPage` | `EncryptDocumentConverter` | 加密文档 |
| `CSAddWatermarkPage` | `AddWaterMarkDocumentConverter` | 加水印 |
| `CSWatermarkSelectPage` | `RemoveMarkDocumentConverter` | 去水印 |
| `CSCompressPage` | `DocCompressDocumentConverter` | 压缩 |
| `CSSignaturePage` | `ESignDocumentConverter` | 电子签名 |
| `CSDocAdjustPage` | `PageSortDocumentConverter` | 页面排序 |
| `CSImageClarifyPage` | `HDImageDocumentConverter` | 高清化 |
| 默认 | `SmartEraseDocumentConverter` | 智能擦除 |

- `ConvertConfig`：`docIdList`、`isToWord`、`isExcel`、`isImgDoc`、`isDeleteSource`、`from`、`pdfToOfficeEntrance`、`type`；
- 执行：`BaseDocumentConverter.performOfficeConversion` 在协程中取 `OfficeDocData`（本地缓存或服务端），再交给 `PdfToOfficeMain` 走 PDF→Office 转换；完成后下载结果并打开/分享/入库；
- 转档本身在云端，会员与次数校验在各个 Converter 内完成。

### 33.4 对 PocketScan 的建议

- 录音笔记：不做；
- 扫描计数：本地可做「手动点选计数」或简单轮廓/blob 计数（对规则目标），不做云端分类；UI 可用编号点叠加；
- 转换工具：本地可实现 PDF↔图片、长图、压缩、加密、水印、签名（均已有基础能力）；Word/Excel/PPT 转档不做。

## 34. 文档管理与搜索

### 34.1 数据模型与目录

- 文档主表通过 `Documents.Document` ContentProvider 暴露，核心字段：`_id`、`title`、`create_time`、`modified_time`、页数、大小、`sync_dir_id`、`func_tags`、文档/Office 类型；
- 文件夹是树形结构（dir 表 + `sync_dir_id`），`DirDao` 负责递归取子目录 id（`m4133980808O`），搜索按目录过滤时把目录子树转成 `sync_dir_id in (...)`；
- 场景目录 `scenariodir` 按证件/发票等场景聚合文档，`DocManualOperations` 提供删除等批量操作；
- 离线/固定文件夹 `business/folders/OfflineFolder`：可设置密码（`SetOfflinePwdActivity`、`CheckLoginPwdActivity`），首次进入有引导 `FirstEnterOfflineDialog`，并监听离线状态变化。

### 34.2 本地搜索

- 链路：`SearchDocViewModel` → `DocSearchRepository` → `DocQueryDao`，直接对 documents 表做 SQL 查询；
- 关键词：`SearchUtil` 生成 selection（标题 LIKE 多关键词），多关键词的组合方式由 SearchUtil 决定；
- 过滤条件：
  - 文档类型 `SelectType`：全部 / PDF / Word / Excel / PPT / 图片 / Office / 无 Office（`SearchDocTypeMapper` 映射到类型集合）；
  - 标签集合、日期范围（`SearchNewFilterRangeAdapter.FilterRangeInfo`）、目录 `sync_dir_id`；
- 标签过滤走 `mtags` 多对多表：选中多个标签时用
  `group by document_id having count(distinct tag_id) = N`
  取同时命中的文档，并在 ORDER BY 里把命中项排到最前；
- 排序：`CONSTANT` 数组按模式（时间/名称/大小/页数）给出 `ORDER BY`；`func_tags NOT LIKE '11______'` 用来过滤特殊标记文档；
- 结果 `SearchDocBean`：标题、页数、时间、缩略图、命中的标签等。

### 34.3 AI 搜索

- `SearchNewViewModel` + `AiSearchHelper`，依赖 `DocSearchRepository` / `FunctionSearchRepository`；
- 云端语义检索，返回两类结果：文档命中（`docDeferred`）与功能/片段命中（`functionDeferred`），前者跳转文档，后者可直接执行对应功能；
- 需要登录与网络；本地关键词检索保留作为兜底，AI 结果与本地结果在同一搜索页展示。

### 34.4 标签

- `TagSettingActivity`：标签增删改、颜色与排序；
- `TagUtil` / `mtags` 维护文档-标签多对多关系；
- `TagContainerController` 提供标签输入自动补全、筛选容器；主页左侧标签栏支持多选，数量来自 SQL 聚合（`updateDocTotalForTagFilter`）。

### 34.5 删除

- `DocManualOperations.deleteDoc`：确认弹窗 → 级联删除文档、页面、图片文件、OCR/标注/标签关系 → 同步标脏；
- `deleteDocsSilently` 用于批量删除和内部清理，不弹确认；
- 本版本未发现独立的“回收站”模块，删除即不可恢复（只能依赖云同步/备份找回）。

### 34.6 对 PocketScan 的建议

- Room 扩展：
  - `documents` 增加 `folderId`、`deletedAt`、`sizeBytes`；
  - 新增 `tags` 与 `doc_tags` 多对多表；
  - OCR 全文可用 FTS4/FTS5 虚拟表（标题 + OCR 文本），数据量小时用 `LIKE` 也够；
- 搜索 UI：关键词 + 类型/标签/时间筛选，结果高亮；排序支持修改时间/名称/大小；
- 软删除：`deletedAt` 非空进回收站，30 天后清理，支持恢复；
- 不做云端 AI 语义搜索（本地嵌入模型成本高，收益有限）。

## 35. AI 解题 / 问答

### 35.1 入口

| 场景 | 类 | 说明 |
|---|---|---|
| 数学解题 | `capture/solver/SolverAIMathCaptureScene` | 拍数学题，单题求解 |
| 全科解题 | `SolverAIAllSubjectsCaptureScene` | 语文/英语/物理等全科 |
| 翻译题 | `SolverAITranslateCaptureScene` | 题目翻译后再解 |
| AI 问答 | `capture/aiquestion/AIQuestionCaptureScene` | 拍照或相册导入（最多 10 张，`cs_660_formula_05` 提示），多图预览后提问 |
| 智能切题 | `capture/aitopic/AITopicCaptureScene` | `AiTopicAnimClient` 做裁剪预览动画，自动框出题目 |

- 公共基类 `BaseSubjectCaptureScene` / `BaseSolverAICaptureScene` 负责拍摄、语言选择与结果跳转。

### 35.2 处理链路

1. 拍照 → `BorderEnhanceActivity`（边框增强/自动裁边，入参 `BorderEnhanceInputExtra`）；
2. 返回后组装 `SolverActivityResult(imagePath, CaptureMode, SolverLang)`，以 Intent extra `subject_data` 启动结果页；
3. 语言由 `LanguageSelectHelper` / `SolverLang` 选择；
4. 结果页本质是 H5/Flutter：`SolverAIClient` 打开 AI 辅导网页，标题 `cs_669_educhat_1`，参数：
   - `default_pic`：题目图片；
   - `parent_sync_id`：来源文档；
   - `from=cs_list_bottom_bar`：入口来源；
5. 能力开关：`AppConfigJsonUtils.ai_tutor == 1` 或应用为教育版；
6. 拍摄前检查登录（`checkIsNeedLogin`），超出图片数量上限时提示。

- 解题、问答、讲解全部在服务端/H5，客户端只负责拍摄、裁边、语言与路由。

### 35.3 对 PocketScan 的建议

- 自建解题模型不现实，可选：
  1. OCR 题目 + 用户自填 API Key 的在线 LLM 问答；
  2. 只做“题目裁剪 + 收藏 + 复制文本”，不自动求解；
  3. 数学题先用公式识别（31 节）转 LaTeX，再交给 LLM；
- 依赖联网与账号体系，个人项目不建议默认开启，可作为可选实验功能。

## 36. 相机拍摄引擎（模式分发 / 相机参数 / 设置）

### 36.1 入口与场景分发

- 入口 Activity 是 `CaptureActivity`，相机与 UI 状态收敛到 `CaptureRefactorViewModel`，场景由 `CaptureSceneFactory` 创建；
- `CaptureMode` 枚举共 46 项（含 deprecated 的 `NORMAL` / `NORMAL_CAPTURE` / `NAMECARD`），`getTypeValue()` 返回小写名称，`SMART_ERASE → smart_remove`、`COUNT_NUMBER → count_mode`；
- `CaptureSceneFactory` 只在 `EnumMap` 中缓存已创建的 scene，切换模式时复用同一个实例；未覆盖的模式返回 `null`；
- 主要分发：

| 模式组 | 模式 | Scene |
|---|---|---|
| 普通 | `NORMAL_SINGLE` / `NORMAL` | `NormalSingleCaptureRefactorScene` |
| 普通 | `NORMAL_MULTI` | `NormalMultiCaptureRefactorScene` |
| 普通 | `NORMAL_WORKBENCH` | `NormalWorkbenchCaptureRefactorScene` |
| 屏幕 | `PPT` / `WRITING_PAD` / `WHITE_PAD` | `PPTCaptureScene(V2)` / `WritingPadScene` / `WhitePadScene` |
| 转档 | `DOC_TO_WORD` / `DOC_TO_EXCEL` / `DOC_TO_PPT` | 对应 `DocTo*CaptureScene` |
| 识别 | `OCR` / `FORMULA` / `TRANSLATE` / `BARCODE` / `RECEIPT` / `INVOICE` / `BANK_CARD_JOURNAL` / `COUNT_NUMBER` | 对应场景类 |
| 证件 | `CERTIFICATE` / `CERTIFICATE_PHOTO` | `CertificateCaptureScene` / `CertificatePhotoRefactorCaptureScene` |
| 特殊 | `BOOK_SPLITTER` / `LARGE_SCAN` / `IMAGE_RESTORE` / `SMART_ERASE` / `MARK_CAM` / `LEGAL_FACT_SORT` | 对应场景类 |
| AI | `CS_AI_SCAN` / `CS_AI_CHAT_SCAN` / `CS_AI_TOPIC` / `HD_IMAGE` / `AI_SOLVER_*` | 对应场景类 |

- 部分模式有额外开关：`PPT` 按 AB 选择 V2；`TOPIC_PAPER` 需 `PaperUtil` 开启；`BOOK_SPLITTER` 在某个 AB 下直接返回 `null`；`TOPIC_LEGACY` 实际走 `WrongScanCaptureScene`；
- 每个 Scene 可提供自己的预览比例：`BaseCaptureScene.o8O0()` 返回 `PreviewAspectRatioConfig`，默认 `"16:9"`（`PreviewAspectRatioConfig.Companion`），另有 `"panorama"`；`CapturePreviewRatioController` 负责在比例切换时做高度动画。

### 36.2 CameraView 封装

- `com.intsig.camera.CameraView` 是 `ConstraintLayout` + `ICamera`，内部按 `CameraApi` 创建 `CameraViewImpl`：
  - `CameraX` / `Camera2` / `Camera1`；
  - 其他值走 `CameraConfig` 扩展（如厂商 CameraH），失败回退 `Camera1`；
  - 预览实现同样分叉：CameraX 用 `CameraXPreview`，其余用 `CameraCompatPreview`；
- 后端选择在 `CameraXUtilKt.m32775Oooo8o0()`：
  1. 用户偏好 `PreferenceHelper.m92981OO8oO0o()` 优先；
  2. 否则读服务端 `AppConfigJsonUtils.new_camera`：`0` 旧 Camera1、`1` 新 Camera1、`2` CameraX；
  3. CameraX 在 `SDK < 26`、vivo 机型、平板上下调；小米 Android 11+ 在特定 AB 下可强制 CameraX；
- `CameraAdapterClient` 是 CameraView 的业务适配层，负责闪光、像素、变焦、快门音、前后摄切换：
  - 闪光用字符串 `"on" / "off" / "auto" / "torch"`，映射 `Flash` 枚举；持久化键 `pref_camera_flashmode_key`，默认 `off`；前摄强制关闭闪光；埋点把 `torch` 记成 `light`；
  - 拍照参数统一塞进 `CameraModel(cameraId=0, flash, zoom, previewSize=null, pictureSize)` 后交给 `CameraView.setCameraModel`；
  - 相机 API 名称用于埋点：`adapter_camera1` / `adapter_camera2` / `adapter_camerax` / `adapter_camerah`；
  - 快门音用 `MediaActionSound` 异步加载；只在开启声音且不是 CameraX 时由 App 播放，CameraX 自己处理；日语环境强制开启（`m32781O00`）；
  - 对焦：`setAutoFocus(true)`，连续对焦模式字符串 `continuous-picture`；点击对焦由 CameraView 内置的 `FocusMarkerView` 处理。

### 36.3 分辨率 / 像素档位

- 候选尺寸过滤 `CameraXUtilKt.m327808o8o()`：
  - 只保留宽高比 `< 1.78`（约 16:9）且 `> 1.0` 的尺寸；
  - 宽度至少 1024，总像素小于 `CsImageUtils.oO80()`（`ImageUtil.f68118o00Oo = 12,000,000`）；
  - 按 `"WxH"` 去重；
  - 如果过滤后为空或仍含非目标比例，把上限从 1.78 每轮 `+0.2`，最多 5 轮（到约 2.78）；
  - 最后按总像素降序、宽度降序排序。
- 免费/会员阈值：`PremiumParcelSize` 的构造里用“四舍五入到百万像素 > 8MP”判定 premium（`ImageUtil.f129778O8 = 8000000`）；`m93600888()` 即该标记，UI 用它显示 VIP 角标；
- 非会员在 `CameraXUtilKt.m32787888()` 中被钳制到第一个非 premium 档位；
- 默认档位 `CameraXUtilKt.oO80()`：
  - 用户手动选过 `keysetcapturesize` 就直接沿用；
  - 否则按屏幕比例选：`屏幕宽 / (屏幕高 × 15/16)`；
  - 目标像素会员 8MP、非会员 5MP；从大到小找第一个“像素不低于目标且宽高比不大于屏幕比例”的档位，找不到则取最接近的；
- `NormalPixelStrategy`：
  - 后摄选择结果写入 `keysetcapturesize`（格式 `WxH`），前摄只放内存；
  - 保存的尺寸在新机型上不存在时，迁移到“像素最接近且不小于目标”的档位，再不行取更小档位；
  - 所有尺寸来自 `CameraView.getSupportedAllPictureSize()`，再经 `CameraXUtilKt.m327808o8o()` 过滤；
  - 额外对华为 `BAL-AL60` 剔除 `2160x3840` / `2160x4096`；
- UI 只展示 4 个常用档位，缓存键 `last_picture_size_list`；证件照模式在“更多”面板额外显示当前像素。

### 36.4 设置面板

顶部设置条（`capture_setting_refactor`）从左到右：

| 控件 | 行为 |
|---|---|
| 关闭 | 先给 Scene 一次拦截机会（`Oo08OO8oO(true)`），否则 `CaptureRefactorViewModel.Oo8Oo00oo()` 退出拍摄 |
| 说明 | Scene 说明入口；仅电子证据（`UrlUtil.m951778o8o`）和贺卡（`UrlUtil.m95147O8ooOoo`）有内容，其余模式隐藏 |
| 闪光 | 打开闪光下拉（on/off/auto/torch） |
| 滤镜 | 打开滤镜面板；索引 7 是需联网的“超清滤镜”，离线时 Toast 拒绝 |
| 像素 | 打开 4 档像素面板 / “全部像素”页 |
| 更多 | 展开更多设置 |

“更多”面板（`CaptureSettingsDropController`）：

- 自动拍摄：仅 `NORMAL_SINGLE` / `NORMAL_MULTI` / `NORMAL_WORKBENCH` 显示；
- 拍摄方向：自动 / 横屏 / 竖屏，`MARK_CAM` 隐藏；
- 文字方向自动旋转：仅 `NORMAL_WORKBENCH` 且 `DirectionDetectUtils` 可用时显示；
- 网格线：持久化 `pref_camera_grid_key`；
- 快门声开关；
- 水平仪（spirit level）：持久化 `KEY_USE_GRADIENTER`，埋点 `spirit_level`；
- 自动裁剪：由 Scene 的 `m33532OO8Oo0()` 决定是否显示；
- 像素：证件照模式专用；
- 底部“更多设置”跳 `/me/scansetting`。

### 36.5 拍摄与入库流程

```
快门 / 自动拍摄
   ↓ CameraView 回调 (byte[] jpeg, w, h)
BaseCaptureScene.o08O()
   ↓ 后台线程写临时 jpg（SDStorageManager 目录）
SaveCaptureImageCallback(path)
   ↓ 各 Scene 组装 MultiImageEditModel
MultiImageEditPageManagerUtil.create(...)
   ↓ 自动边框（可用时取 AutoCaptureHandle 的实时边框）
ImageEditConfigBuilder / FilterModeManager
   ↓ 页面场景分类（PageSceneUtil → ClassifyHelper → SilentLocalOcrClient）
MultiImageEditViewModel
   ↓
单张预览 / 多图列表 / 工作台直接插入当前文档
```

- `BaseCaptureScene.o08O()` 先在 `ThreadPoolSingleton` 上把原始 JPEG 落盘，再通过回调把路径抛给 Scene；落盘期间 `f22946ooO80 = true`，同一时刻只处理一张；
- 单张模式（`NormalSingle`）：拍照 → 页面预览（可重拍/裁剪/增强）→ 确认后写入文档；
- 多图模式（`NormalMulti`）：每次拍照生成一个 `MultiImageEditPage` 追加到 `MultiImageEditViewModel`，缩略图数量实时更新；退出时若有未保存页面会弹“丢弃/保存”确认；每个页面可单独重拍；
- 工作台模式（`NormalWorkbench`）：拍照直接进入当前文档的页面队列，支持“最小扫描批量模式”，页面在后台保存时新的自动拍摄会被跳过；同时有 `launchNextPage` 队列控制并发；
- 自动拍摄只在普通模式且引导未激活、偏好开启时生效；手动快门始终可用；
- 性能埋点 `CaptureTimeCount`：首帧预览耗时、`takePicture` 耗时、首张页面完成耗时，均上报 `CSScan`。

### 36.6 PocketScan 的相机手势

- 双击预览：`detectTapGestures(onDoubleTap)` + `PreviewView.meteringPointFactory` 创建测光点，调用 `CameraControl.startFocusAndMetering`（AF + AE），并显示 700ms 黄色对焦圈；
- 双指缩放：`detectTransformGestures` 维护 1×~5× 的数字缩放，`PreviewView` 使用 `COMPATIBLE`（TextureView）模式以支持 `graphicsLayer` 变换；
- 八方向拖拽：缩放后单指拖动，偏移限制在 `viewSize * (scale - 1) / 2` 内，避免预览出现黑边；
- 拍摄裁切：按当前缩放/偏移裁切拍摄结果（保持原图长宽比），保证保存内容与取景一致；
- 底部滑杆与手势共用同一缩放状态，显示 `×N.N`。

### 36.7 对 PocketScan 的建议

1. PocketScan 已经用 CameraX，不需要 `CameraView` 这层封装；直接复用它的**参数策略**即可。
2. 优先补三个用户可感知的设置：闪光（off/on/auto/torch）、变焦滑杆（0~99 对数映射）、像素档位（4 档 + 全部）。
3. 像素选择直接照搬“比例过滤 + 屏幕比例匹配 + 5MP/8MP 目标”的算法，代码量很小，效果比“取最大分辨率”更稳。
4. 免费/会员不必做，但可以保留 8MP 上限，避免超大图导致内存问题。
5. 拍摄模式只保留单张、多张、连续文档三种；46 种模式对个人项目没有意义。
6. 自动拍摄的 5 帧稳定性状态机已在第 5.4 节，直接复用；不要再为每帧跑重检测。
7. “拍照即入库 + 后台分类”的异步队列值得借鉴：先落盘保证不丢图，再慢慢做边框/增强/分类。

## 37. 多图编辑与页面管理

### 37.1 数据结构

- `MultiImageEditModel` 是单页的编辑模型，字段很多，核心分四组：
  1. 图片路径：`bigRawImagePath`（原始大图）、`tempSmallImagePath`（预览/处理用小图）、`tempSmallOnlyTrimImagePath`（`_trim.jpg`，只裁剪）、`trimmedPaperPath`（纸张模式结果）、`doodleJpgPath` 等；
  2. 几何：`rotation`、`rawImageExifRotation`、`captureSettingRotation`、`borders[8]`、`curveBorder[]`、`defaultEngineBorder[8]`（重置裁剪用）；
  3. 图像参数：`engineEnhanceModel`（默认 `-11`）、`contrast=0`、`brightness=0`、`detail=100`；
  4. 状态：`imageId`、`imageUUID`、`docId`、`imageStatus`（0~7）、`pageSceneResult`、`needTrim`、`needDeblur`、`needCropDewarp`、`isDemoData`、`isDoublePageData`；
- `MultiImageEditPage` 持有“当前模型 + 克隆模型”：
  - `f41983080`：原始/基准模型；
  - `f41984o00Oo`：当前编辑模型（`clone()` 得到）；
  - 页面相等性按模型判断，用于撤销/比较是否修改；
- 页面列表由单例 `MultiImageEditPageManager` 持有（`Singleton.getInstance(...)`），ViewModel 只是门面；
- 数据库页面表（`Documents.Image`）查询字段：
  `_id, _data, thumb_data, page_num, status, raw_data, note, image_titile, created_time, sync_ui_state, ocr_result, sync_image_id, ocr_result_user, sync_state, folder_type, document_id, ocr_string, last_modified, image_backup, sync_timestamp, enhance_mode`；
- 页面顺序由 `page_num` 决定，`PageListRepository` 默认 `page_num ASC`，特定语言/偏好下改为 `DESC`。

### 37.2 页面列表与排序

- 页面列表查询：`PageListRepository` 按 `docId` 查 `Documents.Image`，支持全文过滤：
  `note`、`image_titile`、`ocr_result`、`ocr_result_user`、`ocr_string` 五个字段的 `LIKE` 组合；
- 页面管理 UI：`PreviewPageManageFragment`
  - 参数：当前页索引、是否工作台多图加载 AB、sessionId；
  - 列表项 `PreviewPageManageItem` 包含 pageSyncId、缩略图路径、旋转角、状态、是否可旋转；
  - 长按拖动：`PreviewPageManageItemTouchHelper`，`getMovementFlags` 只允许上下拖动，`onMove` 由 Adapter 决定是否接受；
  - 多选：点击进入选择态，支持全选、批量旋转（左/右 90°）、批量删除；
  - 确认返回 `PreviewPageManageResult(orderedPageSyncIds, rotationDeltaMap, targetIndex)`；
- 结果应用：`PreviewPageManageHandler`
  1. `ViewModel.m66981Ooo(orderedPageSyncIds)` → `MultiImageEditPageManager.reSortMultiImageEditPageList`；
  2. 该方法要求新旧列表长度一致，按 `pageSyncId` 求新索引，逐页更新数据库 `page_num` 并标脏同步，再重建内存列表；
  3. 旋转通过 `rotationDeltaMap` 异步应用，不在拖动结果里直接改图；
  4. `targetIndex` 用于刷新后恢复到用户当前页。

### 37.3 单页操作

- 旋转：`requestTurnLeft` / `requestTurnRight` / `requestTurnAround` 分别投递 102 / 104 / 106 任务；
  - 若页面仍在处理，先记录 `PendingRotation`，等 `imageStatus` 变化后再继续；
  - 超时由 `pageManageLoadingTimeout` 兜底，强制结束等待并刷新；
- 删除：确认弹窗 → `requestDeletePreviewPages(pageSyncIds)` 回调宿主；
  - 宿主删除对应页面（DB/文件）并从列表移除；
  - 同时清理 `pendingRotation`、`pendingForceReload` 集合，重建列表；
- 重拍：相机返回新图片路径、边框和旋转角：
  - 普通模式直接替换当前页的 `bigRawImagePath`，重置 `curveBorder`、增强参数、旋转和边框，再重新入队处理；
  - 纸张模式会新建一个 `MultiImageEditModel`（沿用 imageId/docId），复制新原图后替换页面模型；
- 单页还可在预览页直接左/右旋转、进入裁剪、切换滤镜、删除当前页。

### 37.4 异步处理队列

`MultiImageEditPageManager` 是一个带优先级的单线程任务队列：

```
pushImage(model, delay, msgType)
   ↓ workHandler（"MultiImageEdit Thread"）
priorityQueue（按 model.priority 时间戳排序）
   ↓ handleImageThread 顺序消费
图像处理（裁剪/增强/旋转/分类）
   ↓
回调页面状态 + 缩略图刷新
```

- 任务类型：

| msgType | 动作 |
|---:|---|
| 101 | HandleAll：完整裁剪 + 增强 + 分类 |
| 102 | 左旋 90° |
| 103 | Enhance：只做增强 |
| 104 | 右旋 90° |
| 105 | HandleAll 的轻量分支 |
| 106 | 旋转 180° |

- 同一页面重复投递会先 `priorityQueue.remove(createImageTask)` 去重，再插入新任务；
- `model.priority` 是时间戳，最近操作的页面优先处理；
- `imageIdSet` 记录正在处理的 pageSyncId，`isImageHandling` 用于判断某页是否仍在处理；
- 队列空且无处理中任务时，`finishHandleQueue` 触发“文档处理完成”回调；
- 工作台的“最小扫描”模式只展示最后一页（`ViewModel.oO()` 在特定开关下返回 `subList(size-1, size)`），但队列仍保留全部页面。

### 37.5 保存语义

- `MultiImageEditViewModel.saveResult` 逐页比较“原始模型”和“当前模型”：
  - 未修改的页面直接跳过；
  - 修改过的页面更新 DB：`raw_data`、`image_border`、`image_rotation`、`contrast_index`、`bright_index`、`detail_index`、`enhance_mode`、`image_quality_status`、`status`；
  - 同步更新 `page_num`、文档时间和同步状态，触发自动上传与 OCR；
- 图片文件会从临时路径移动到正式页面路径，旧临时文件清理；
- 页面状态机 `ImageEditStatus`（0~7）驱动“处理中/可编辑/已完成”等 UI 状态；
- 保存时若还有页面在队列中，会先等待或提示，避免保存半成品。

### 37.6 对 PocketScan 的建议

1. PocketScan 已有 `pages.orderIndex`，补一个事务化的 `reorderPages(documentId, orderedPageIds)`：先校验 id 集合一致，再逐页更新 `orderIndex`，最后统一通知 UI。
2. 页面管理页直接做“长按拖动 + 多选 + 批量旋转 + 删除”，不需要云同步和 46 种模式。
3. 单页编辑状态建议显式存 DB：`borders`、`rotation`、`filter`、`ocrText`、`status`，避免只存在内存里。
4. 图片处理用单线程队列 + 时间戳优先级即可；同一页重复操作时先取消旧任务，避免缩略图抖动。
5. 重拍应“原位替换页面图片并重置裁剪/滤镜”，不要新建页面再删旧页。
6. 删除可加软删除（`deletedAt`），比扫描全能王的直接删除更安全。

### 37.7 PocketScan 落地：页面管理

上述建议 1、2 已在 PocketScan 实现，入口为文档页右上角“更多 → 管理页面”：

| 能力 | 实现 |
|---|---|
| 进入/退出 | 管理页顶部标题显示“页面管理”或“已选 N 页”，左上角关闭、右上角“完成”均退出选择态 |
| 选择 | 点击卡片或右侧复选框切换选中，支持全选/取消全选；选中卡片高亮为主色容器 |
| 拖动排序 | `detectDragGesturesAfterLongPress` 长按卡片后拖动，拖动位移按 116dp 行高换算目标索引，卡片以 `graphicsLayer.translationY` 跟随、`zIndex` 提升；松手后用 `reorderPages` 校验 id 集合并逐页写回 `orderIndex` |
| 批量旋转 | 底部左转/右转（±90°）调用 `rotatePages`，逐页旋转后经 `updatePageBitmap` 生成新页面文件并删除旧文件；旋转期间禁用其他批量操作 |
| 批量删除 | 删除前 `AlertDialog` 二次确认；`deletePages` 删除数据库行与页面文件，并把剩余页面 `orderIndex` 压紧重排，避免空洞 |
| 落库 | 排序、旋转、删除均调用 `touchDocument` 更新文档时间；页面列表以 `orderIndex` 升序渲染 |

- 真机验证（临时导入 3 页 PDF 作为测试文档）：管理页全选后左转，三张缩略图均旋转 90° 并提示“已旋转 3 页”；长按拖动第 1 页到末尾，顺序变为 2/3/1 且重新打开仍保持；选中 1 页删除并确认，剩余 2 页且页码重排；测试后已恢复数据库与页面文件并删除测试文档；
- 未落地：重拍（需相机回传原位替换）、软删除、单页处理队列与状态机；页面管理当前直接操作文件，无处理中状态。

## 38. 主界面与模板

### 38.1 入口与路由

- 主界面入口统一走 `MainPageRoute`：
  - `getMainIntent()` 在 `MainActivity` / `PremiumMainActivity` / `PrestigeMainActivity` / `EnterpriseMainActivity` 中选当前启用的组件；
  - 常用 Intent action：打开文档、打开文件夹、导入图片/PDF、微信导入、小程序导入、分享提示、批注登录；
  - 路由常量：`/main/main_menu`（旧）和 `/main/main_menu_new`（新），跳转统一加 `FLAG_ACTIVITY_CLEAR_TOP` + `FLAG_ACTIVITY_NEW_TASK`；
- `MainMenuInterceptor`：
  - 旧路径 `/main/main_menu` 在 `ToolbarThemeGet.Oo08()` 为真时重定向到 `/main/main_menu_new`；
  - 若目标主 Activity 被禁用，则直接 `startActivity`，不再走 ARouter；
- 打开文档/文件夹时使用 `MainMenuActivity.intent.open.doc`、`MainMenuActivity.intent.open.folder.sync` 等 action，并携带 `doc_id`、目录 `syncId`、`backUrl`、`hideAddButton` 等参数。

### 38.2 首页模块

- 首页由 `MainHomeFragment` + `MainHomeViewModel` + `MainHomeRepository` 组成，RecyclerView 多类型 item：
  - 顶部 AppBar / 搜索 / VIP / 扫码入口；
  - 运营位与广告（焦点图、Operation 图标、Banner）；
  - “金刚区”功能宫格；
  - 最近文档 / 文件夹 / 场景目录；
  - 空态引导与新手引导；
- 金刚区由 `MainPageKingKongManager` 管理：
  - 服务端下发功能配置时用 `MainPageFuncDistributeKingKongAdapter`；
  - 本地工具列表时按 `MainUiOptHelper.oO80()` 选择 `KingKongAdapterV2`（新图标）或 `KingKongAdapter`；
  - `PreLoadDocsManager` 预加载最近文档，减少首屏等待；
  - 首次展示上报 `CSHome / tab_area_show`，携带最终配置和 tab 列表；
- 首页状态分散在 `MainHomeViewModel` 的多个 `MutableLiveData`：最近文档、广告、金刚区、扫描功能分发配置等。

### 38.3 文档页

- 文档页 `MainDocFragment` 是首页的“文档”主视图：
  - 布局 `fragment_main_doc_page`，头部菜单有 V1/V2 两套（`include_main_doc_root_header_menu_v1/v2_part1/2`）；
  - 文件夹导航由 `FolderStackManager` 的 `Stack<FolderItem>` 维护：进入文件夹 push，返回 pop；根目录埋点 `CSMain`，子目录埋点 `CSDirectory`；
  - 支持顶部/左侧标签栏（`layout_main_doc_stay_top_tag_list`、`layout_main_doc_stay_left_tag_list`）；
  - 列表支持网格/列表、排序（`DocSortDialog`）、类型筛选（`SelectType`）、多选编辑；
  - 多选态由 `MainBtmBarController` + `BtmEditTabItem` 驱动底部操作栏；
  - 空态使用 `MainEmptyAdapter` 与多种 `EmptyDocListItem` / `EmptyCardItem`；
  - 文件夹操作受企业权限 `FolderActionPermissionHelper`（`FolderActionCeil.FolderAdd`、`FolderDocAddCeil.DocAdd`）约束；离线文件夹在进入前校验密码。

### 38.4 新建 / 导入菜单

`MainDocAddMenuHelper` 生成两组 `AddDocTabItem`：

| itemType | 含义 | 具体项（id） |
|---:|---|---|
| 1 | 新建/主操作 | 扫描文档(1)、新建文件夹(2，受权限控制)、身份证(8)、证件照(9) |
| 2 | 导入/移动 | 导入图片(3)、系统文档(5)、微信图片(4，AB)、微信文档(6，AB)、从扫描全能王表格移动(7) |

- 根目录和文件夹内使用的菜单不同：
  - 根目录：扫描、新建文件夹、导入图片、系统文档、微信、移动；
  - 文件夹内：身份证、证件照、导入图片、系统文档、微信、移动；
- `MainDocAddBottomDialog` 是底部弹窗：
  - 两块 2 列网格，分别展示 `itemType=1` 与 `itemType=2`；
  - 点击后回传 `AddDocTabItem` 并 dismiss；
  - 新建文件夹受目录数量上限和权限限制。

### 38.5 模板文件夹

- 模板配置来自服务端 `AppConfigJsonUtils.create_dir_cate`，分四类：
  `recommend`（推荐）、`learn`（学习）、`work`（工作）、`life`（生活）；
- 每类是一段 JSON，核心字段 `dir_list`，解析为 `List<TemplateFolderData>`：
  - `TemplateFolderData`：`tpl_id`、`dir_type`、`title`、`desc`、`style`、`icon_url`、`preset_plcmts`、`preset_dirs`；
  - `PresetDir`：`title` + `docs`；
  - `PresetDoc`：`title` + `pages`；
  - `Page`：`url` + `localPath`（模板页面图片，首次使用时下载/落盘）；
  - `PresetPlace`：`title` + `dplink`（模板关联的推荐位/广告位）；
- `TemplateFolderUtil` 负责解析和缓存：
  - `m84835o00Oo()` 取全部模板（懒加载，四类合并）；
  - `m84837o0(tplId)` 按模板 id 查找；
  - `m84838o(tplId)` 取模板的推荐位（title + dplink 都非空）；
  - `O8(template)` 判断模板是否带预设文档；
- 创建入口 `FolderScenarioCreateDialog` + `FolderCreateViewModel`：
  - 顶部固定 section：新建文件夹、身份证文件夹；
  - 下面按服务端四类生成 section，空分类不展示；
  - `dir_type` 101~106 是保留类型，映射到具体场景入口：
    101 成长记录、102 公文包、103 灵感库、104 家庭存储、106 工作文件，105 为通用；
  - 其他 `dir_type` 直接作为模板项，点击回传 `(sectionType, TemplateFolderData)`；
- 选中模板后：
  - 设置 `checkDuplication` 与 `from`，调用 `createTemplateFolderMain` 创建文件夹；
  - 按 `preset_dirs / docs / pages` 预建子目录和文档，页面图片从 `Page.url` 下载或使用 `localPath`；
  - 模板空卡片可跳转拍摄，携带 `capture_function_entrance=FROM_TEMPLATE_DIR_PRESET` 和 `capture_dir_sync_id`，拍完直接入模板目录。

### 38.6 对 PocketScan 的建议

1. 首页保持简单：最近文档 + 扫描/导入按钮 + 文件夹入口即可，不做服务端宫格和广告位。
2. 增加 `folders` 表（`id/parentId/title/icon/createdAt`），文档增加 `folderId`；`FolderStackManager` 的栈式导航可直接用 Compose 的 `BackStack` 复刻。
3. 新建菜单做成底部弹窗：扫描、导入图片、导入 PDF、新建文件夹四类就够。
4. 模板做本地内置版：每个模板包含标题、图标、若干预设子目录；不做云端模板下载和广告位。
5. 模板创建时一次性建好目录结构，空模板可引导进入拍摄并绑定目标目录。
6. 排序、筛选、搜索复用第 34 节的本地搜索与标签模型，不必引入服务端配置。

## 39. 设置中心与偏好体系

### 39.1 设置入口

- 设置页 `SettingsActivity`（路由 `/me/setting_main`），用 `pageIndex` 切换 Fragment：
  0 更多设置、1/2 我的账号、3 云服务、5 登录设备、6 账号管理；
- 扫描设置 `ImageScanSettingActivity`（路由 `/me/scansetting`），XML 为 `settings_image_scan`；
- 文档导出 `ExportDocumentSettingActivity`（路由 `/me/doc_export`），XML 为 `settings_export_document`；
- OCR `OcrSettingActivity`（路由 `/me/ocr`），XML 为 `settings_ocr_new` / `settings_ocr_full_new`；
- 安全 `SecuritySettingActivity`（路由 `/me/security_setting`），XML 为 `settings_security`；
- 其他：`CacheSettingActivity`（清理空间）、`AutoUploadSettingActivity`（自动上传）、`BackUpSettingFragment`（备份）、`PdfSettingActivity`（PDF 参数）。

### 39.2 更多设置

`MoreSettingFragment` 的入口列表（顺序即展示顺序）：

| itemType | 文案 | 行为 |
|---:|---|---|
| 0 | Share & Export | 打开文档导出设置 |
| 1 | Security | 打开安全设置 |
| 2 | Free Up Space | 清理缓存 |
| 3 | Extract Text | OCR 设置 |
| 4 | Third-party Service | 第三方服务授权管理 |
| 6 | Notification Settings | 推送设置 |
| 7 | Permission Manager | 权限管理 |
| 8 | Personalization Management | 个性化管理 |

- 部分入口按账号/版本/AB 动态添加。

### 39.3 扫描设置

`settings_image_scan` 的主要项与键：

| 设置 | key | 说明 |
|---|---|---|
| 高清扫描（10MP） | `KEY_ENABLE_TEN_MILLION` | VIP；服务端 `free_high_definition=1` 时整项移除 |
| 自动裁剪 | `setting_auto_trim` | 默认 true |
| 批量扫描时调整边框 | `cs_527_settings_title_crop` | 对应多图拍摄的裁剪策略 |
| 每次扫描后调整 | `key_multi_capture_adjust_trim` | 多图逐页确认裁剪 |
| 增强模式 | `key_enhance_mode_index` | 可选滤镜/增强档位，默认项由 `ScannerPreferenceHelper` 决定 |
| 启动即相机 | `KEY_START_DO_CAMERA` | 冷启动直接进拍摄 |
| 使用系统相机 | `KEY_USE_SYS_CAMERA` | 调用系统相机而非内置 CameraView |
| 使用系统相册 | `KEY_USE_SYS_GALLERY` | 选择图片时调用系统相册 |
| 保存到相册 | `KEY_SAVE_TO_GALLERY` | 扫描完成自动写相册；企业版隐藏 |
| 双击对焦 | `KEY_DOUBLE_FOCUS` | 双击屏幕重新对焦 |

- 单张/多张/工作台的默认滤镜分别有独立键：
  `key_6_28_0_singlemode_filter`、`key_6_28_0_multimode_filter`、`key_6_52_0_workbench_filter`；
- 开启超清滤镜默认时，单张/多张项会被替换为工作台滤镜项；
- 设置页会根据 `SuperFilterGlobal`、`CaptureModePreferenceHelper`、企业版状态动态移除不适用项。

### 39.4 导出与 PDF

`settings_export_document`：

- 自动上传（VIP）：`a_title_auto_upload`，包含账号选择、管理账号、上传记录；
- PDF 导出：`a_setting_title_export_pdf`，可进入 `PdfSettingActivity`；
- 邮件发给我：`key_setting_mail_to_me`；
- 更新已有 PDF：`key_setting_update_pdf`；
- 邮件签名：`key_email_signature_switch`。

`settings_pdf`（PDF 参数）：

| 设置 | key | 说明 |
|---|---|---|
| 保护 PDF | `a_key_pdf_password` | 设置打开密码；部分版本/场景隐藏 |
| 页码位置 | `key_pdf_page_num_location` | 不显示/底部/顶部等 |
| PDF 方向 | `a_key_pdf_page_orientation` | 自动/竖屏/横屏 |
| PDF 页面尺寸 | `a_key_pdf_page_size` | A4/Letter/原图等 |
| 页边距 | `a_key_pdf_page_margin` | 开关 + 边距大小 |
| PDF 页边距 | `a_set_title_pdf_padding` | 额外 padding，文案为 “PDF Page Margin” |

### 39.5 OCR 设置

`settings_ocr_new` 是语言多选列表：

- 自动：`KEY_OCR_LANG_AUTO`，默认 true；
- 固定语言：`KEY_OCR_LANG_ENG`、`KEY_OCR_LANG_CHS`、`KEY_OCR_LANG_CHT`、`KEY_OCR_LANG_JP`、`KEY_OCR_LANG_KO`、`KEY_OCR_LANG_FR`、`KEY_OCR_LANG_ES`、`KEY_OCR_LANG_PO`、`KEY_OCR_LANG_DE`、`KEY_OCR_LANG_IT`、`KEY_OCR_LANG_DU`、`KEY_OCR_LANG_RUS`、`KEY_OCR_LANG_EL`、`KEY_OCR_LANG_TR`、`KEY_OCR_LANG_SW`、`KEY_OCR_LANG_FIN`、`KEY_OCR_LANG_DAN`、`KEY_OCR_LANG_NO`、`KEY_OCR_LANG_HUN` 等；
- 自动模式下由引擎检测语种；关闭自动后按勾选语言识别；
- 设置只影响 OCR 请求参数，不改变模型文件。

### 39.6 安全设置

`settings_security`：

- 文档加密（`key_setting_encrypt`）：为单个文档设置打开密码，摘要提示“文档密码”；
- 文件夹锁（`key_setting_dir_encrypt`）：开关 + 修改密码（`key_title_dir_modify_pwd`）+ 生物识别（`key_title_dir_bio_encrypt`）；
- 二次验证（`key_setting_twice_verify`）：账号 2FA 开关，带说明文案；
- 分享相关入口复用 `menu_title_share`。

### 39.7 对 PocketScan 的建议

1. 设置页按五组实现即可：扫描、导出/PDF、OCR、安全、存储；不需要云服务、自动上传、第三方授权、推送。
2. 扫描设置保留：自动裁剪、每次扫描后调整、默认滤镜、启动即相机、双击对焦、保存到相册。
3. PDF 设置直接映射到现有导出器：页面尺寸、方向、页码位置、密码、页边距。
4. OCR 设置只保留“自动 / 中英日韩”常用语言，避免几十项列表。
5. 安全设置做文件夹锁 + 生物识别即可；文档密码可选。
6. 全部用 `SharedPreferences`/DataStore 持久化，键名可沿用扫描全能王的语义，便于对照。

## 40. 文档导入链路

### 40.1 入口总览

| 入口 | 类 / 路由 | 说明 |
|---|---|---|
| 工具页/首页导入 | `ImportIntentActivity`，`/camera/import` | 申请相册权限后走 `ToolFunctionControl` 的相册导入 |
| 新建菜单“系统文档” | `DocImportActivity` / `DocImportFragment` | 浏览本机 PDF/Office/Markdown |
| 分享进入 | `ExternalOpenActivity` / `ExternalOpenReceiverActivity` | 接收 `ACTION_SEND`、`SEND_MULTIPLE`、`VIEW` |
| 小程序/其他 App 分享 | `OtherShareInImgActivity` / `OtherShareInDocActivity` | 图片列表或文档 URI |
| 主界面 Intent | `MainPageRoute` | 图片列表、PDF 批量、文件夹、小程序导入 |

- Manifest 中 `MainActivity` 系列注册了 `SEND / SEND_MULTIPLE / VIEW`，mime 为 `*/*`；
- `DocImportActivity` 会先检查企业权限 `RestrictFunction.FuncImportDoc`，被限制时直接结束。

### 40.2 系统文档导入

- `DocImportFragment` + `DocImportViewModel`：
  - 查询方式由 `KEY_QUERY_LOCAL_DOC_WITH_MEDIA_STORE_653` 控制：MediaStore 或直接文件扫描；
  - 支持扩展名：`pdf`、`doc`、`docx`、`xls`、`xlsx`、`ppt`、`pptx`，开启 Markdown 实验后加 `md`；
  - Tab 定义 `DocTab`：全部(0)、PDF(1)、PPT(2)、Word(3)、Excel(4)、Markdown(5)；
  - “全部”按扩展名分桶，其余按对应扩展名过滤；
  - 选中结果以路径列表回传：`intent_checked_path_list`，带 `parentSyncId` 目标目录；
- 页面顶部还有文件搜索、本机目录浏览（`LocalDirectoryActivity`）、云盘/网络位置、PC 导入；
- 文件权限由 `FileManagerPermissionCheckUtil` 申请；Android 11+ 使用 `MANAGE_EXTERNAL_STORAGE`/目录授权流程，未授权时展示权限引导。

### 40.3 相册 / 图片导入

- `ImportSourceSelectDialog` 是底部弹窗，入口：
  - `ll_import_system`：系统相册/文件选择器；
  - `ll_import_wx`：微信导入，条件为 `ABUtils.m111197OOoO()` 且微信已安装/绑定；
  - `ll_import_pc`：PC 导入，受 `PcImportExp` 实验控制；
  - `ll_security`：隐私/安全说明；
- 系统相册路径调用 `ToolFunctionControl.importGallery(...)`，通过 `ImportGalleryInterface` 回调 `cancel/importImage/finishImport`；
- 选中图片后逐张生成页面，EXIF 方向由导入流程读取并落到页面模型；
- 图片和文档最终都进入 `MultiImageEditModel` / `DBInsertPageUtil` 的统一入库链路。

### 40.4 PDF 导入

- 统一入口 `PdfImportHelper`：
  - `checkTypeAndImportByUri` / `checkTypeAndImportByPath`：本地 PDF；
  - `checkTypeAndImportOfficeByUri/Path/Wx`：Office 文档；
  - `isPdfUri` / `checkIsOffice`：按 MIME、扩展名和文件头判断类型；
  - 支持批量 URI、路径、微信 `PdfItem`，以及 `PdfImportLoadingConfig` 进度配置；
- `LocalPdfImportProcessor`：
  1. 检查文件存在、PDF 是否加密；
  2. 加密 PDF 弹密码框（`title_upload_pdf_pwd`），密码错误可重试；
  3. 统计总页数，逐页渲染成图片，`publishProgress` 更新百分比；
  4. 通过 `DBInsertPageUtil` 插页，更新 `pages/page_size`；
  5. 完成后回调 `FinalDocMsg(uri, originalSize, originalPath, pageCount, isCsDoc)`；
- 导入类型弹窗 `SetPdfImportTypeDialog`：
  - `pdf`：保留为 PDF 文档；
  - `convert_to_pic`：转成图片页；
  - 选择结果由 `CloudOfficeControl.Ooo(...)` 记录，`PageListManager` 记忆用户选项；
- PDF 页渲染有 `PdfImportRenderGuard`/`PdfiumGovernanceStageControl` 保护，避免大文件并发渲染 OOM。

### 40.5 微信导入

- 开关：`ABUtils.m111197OOoO()` + `ImportWechatPreferenceHelper`，后者读本地键 `key_int_local_using_wechat_deblur`，默认取服务端 `AppConfigJsonUtils.clarity_wechat`；
- `ImportSourceSelectDialog` 点击微信入口后：
  - 拉起微信小程序/文件选择，回调经 `WXEntryActivity` 返回；
  - 文档交给 `WxDocImportManager`，图片交给 `ImportWechatUtil`；
- `WxDocImportManager.PdfItem` 字段：
  `fileId`、`isFinish`、`docTitle`、`syncDirId`、`docPath`、`fileType`（`OfficeEnum`）、`origin`；
- 静态列表按 `fileId` 去重，已处理 id 持久化到 `sp_wx_file_id`；
- 下载完成后按文件类型分流到 `PdfImportHelper`（PDF/Office）或图片导入；
- 微信导入额外有清晰化/AI 去水印等后处理开关（`clarity_wechat`）。

### 40.6 外部打开 / 分享进入

- `externalopen` 包专门处理“其他 App 用扫描全能王打开文件”：
  - `ExternalOpenActivity` / `ExternalOpenReceiverActivity` 接收 Intent，生成 `ExternalOpenTaskContext`；
  - `ExternalOpenFileDetector` 先按扩展名/MIME 判断，再做文件头校验：
    - DXF：`AutoCAD Binary DXF` 或包含 `SECTION`；
    - OFD/EPUB：ZIP 内 `mimetype`、`OFD.xml` 等；
    - PSD：Photoshop 文件头；
    - TXT/CSV：文本 MIME 或扩展名；
  - `ExternalOpenSupportMatrix` 限定可转换组合：

| 源格式 | 目标 |
|---|---|
| TXT | PDF、Markdown |
| CSV | Excel |
| EPUB | PDF |
| PSD | PDF、图片 |
| DWG / DXF / OFD | PDF |

  - `ExternalOpenConversionFacade/Factory` 执行转换，生成 `ExternalOpenConversionArtifact`；
  - `ExternalOpenResultImporter` 在 IO 协程中把生成的 PDF/Excel/图片导入为文档；
  - 失败/超限由 `ExternalOpenError`、`ExternalOpenLimitConfig` 控制，进度由 `ExternalOpenProgressController` 展示；
- 文件夹快捷方式走 `MainMenuActivity.intent.folder.shortcut`；小程序分享走 `OtherShareInImgActivity`/`OtherShareInDocActivity`。

### 40.7 对 PocketScan 的建议

1. 优先实现三种导入：系统图片（Photo Picker）、系统 PDF、外部分享 `ACTION_SEND`。
2. PDF 导入用系统 `PdfRenderer` 逐页渲染，提供“保留 PDF / 转图片”两个选项；加密 PDF 弹密码框。
3. 图片导入批量选择，读取 EXIF 方向后再入库；不要自己实现文件管理器。
4. 分享进入注册 `image/*`、`application/pdf` 与 `ACTION_SEND_MULTIPLE`，统一走一个 `ImportActivity`。
5. 微信/PC/云盘导入不做；Office/EPUB/DWG/DXF/OFD 转换不做，依赖第三方库且收益低。
6. 导入完成后复用现有的页面管理、裁剪和增强链路，不要为导入单独写一套编辑逻辑。

## 41. 云同步细节

### 41.1 同步前检查

`SyncClient.checkCanSync(...)` 依次检查：

1. Activity 是否有效、是否正在结束；
2. 是否已登录；未登录弹登录框；
3. 同步开关是否开启；关闭时提示并提供“打开同步”；
4. 网络是否可用；
5. 是否只允许 WiFi：移动网络下弹“使用流量同步”确认；
6. 检查通过后才向 `SyncThread` 投递消息。

- 手动同步和自动同步走不同消息：`101` 手动、`102` 自动；`100` 用于清除排队中的同步；
- 同步页 `SyncPreference` 显示进度，进度 ≥100% 时标题变红并允许手动重试；
- 网络恢复广播 `ConnectReceiver` / `NetWorkConnectReceiver` 会触发自动同步。

### 41.2 同步线程与文件夹

`SyncThread` 内部 `Handler` 消息：

| what | 含义 |
|---:|---|
| 100 | 清除排队同步 |
| 101 | 手动同步 |
| 102 | 自动同步 |
| 104 | 更新通知进度 |
| 105 | 发送 `SyncEvent` |
| 103 | 无操作 |

- 每轮同步按文件夹推进：`CamScanner_Dir`（目录）、`CamScanner_Tag`（标签）、`CamScanner_Doc`（文档）、`CamScanner_Page`（页面）；
- 每个文件夹对应一个 `AbstractSyncOperation`，带：
  - `folderRevision`：客户端已知的文件夹版本；
  - `updateFileNum`：本地待更新文件数；
  - `needUpload/needDownload` 等标记；
- 同步循环每种操作最多重试 3 次，关键错误：
  - `351`：版本不是最新 → 把 revision 置 `-1` 后重试；
  - `302`：目录冲突 → 先重新拉取目录，再重试上传；
  - `315`：参数/JSON 错误 → 记录错误并停止该操作；
  - 其他错误写入 `SyncStatus` 并中止当前文件；
- 同步完成后更新恢复点：记录 Page/Doc/Tag 三个文件夹的版本号，下次从恢复点继续。

### 41.3 状态与进度

- `SyncStatus` 同时保存三组 `FolderState`（Tag/Doc/Page）和对应 `SyncState`，以及整体进度 `float`；
- `SyncState` 提供错误码、重试延迟、是否成功等；
- `SyncErrorCode` 把错误拆成三类：`jpgErrorCode`、`jpageErrorCode`、`jdocErrorCode`，便于下轮只重试失败对象；
- 页面/文档表的 `sync_state`、`sync_extra_state`、`sync_ui_state` 由 `SyncUtil` 批量更新；`sync_ui_state` 主要驱动首页/文件夹的转圈和状态点。

### 41.4 优先上传

`PriorityUploadDocManager` 用 `PriorityQueue<PriorityUploadDocBean>` 管理待上传文档：

- Bean 字段：`docId`、`type`（1/2/3 等级）、`title`、`priority`、`timestamp`；
- 触发入口：
  - 新建/拍摄文档：提高优先级；
  - 分享/协作文档：提高优先级（`increaseSharePriority`）；
  - 手动“立即同步”：最高优先级；
  - 备份文件：按备份任务加优先级；
- 队列按等级和时间戳比较，最近操作、分享中的文档先上传；
- `setCurrentUploadingDocId` 记录当前正在上传的文档，避免重复并发。

### 41.5 补偿同步

`CompensateDocSyncManager` 处理“本地文档存在但云端页/文件缺失”的补偿：

- 为每个文档生成 `CompensateDocTask`，包含 `minRevision`、`maxRevision`、类型等；
- 调用 `TianShuAPI` 拉取指定 revision 区间的更新；
- `FileSerialInstallDispatcher` 按文件名串行安装，避免同一文件并发写；
- 单个任务等待超时 600s，失败后记录进度并允许下次重试；
- 结果汇总为 `TaskSummary(allSuccess, pageCount, docCount)`，用于同步完成判断和埋点。

### 41.6 图片下载

`ImageDownloadControl`：

- 单例 + 单一下载线程，同一时间只处理一个 `Request`；
- 按文档 id 查页面，SQL 排序 `document_id, page_num ASC`；
- 支持批量文档下载，进度回调 `0~99`，完成后 `100`；
- 可取消；不允许“协作文档”和“非协作文档”混合下载；
- 未登录/无网络时弹对应提示；
- `SyncImgDownloadHelper` 负责缩略图与原图的下载调度，先取压缩图，需要时再拉原图。

### 41.7 Office 文档同步

`OfficeDocSyncManager`：

- `OfficeDocUploader` / `OfficeDocDownloader` 分别处理上传与下载；
- 监听器 `OfficeDocSyncListener.DownloadListener` 通过主线程 Handler 分发开始/进度/完成/失败；
- `resetDownloadState` 按 `file_type IN (OfficeUtils.m74727oo())` 重置 `sync_ui_state`；
- Office 文档与普通页面分开同步，避免大文件阻塞图片队列。

### 41.8 自动上传（云存储/网盘）

`AutoUploadThread` 是独立于 TianShu 的“文档自动上传到网盘”线程：

- 查询 `need_auto_upload = 1 AND folder_type != 1` 的文档，按 `modified DESC` 处理；
- 上传前检查：文档存在、图片下载完成、扫描完成、确认状态、缓存状态、网络；
- 用 `UploadZipTask` 把文档打包成 zip，再交给 `UploadUtils` 上传到目标网盘；
- 状态字段：`auto_upload_state`、`need_auto_upload`；
- 失败处理：5MB 超限等错误会忽略并继续；致命错误停止并提示检查云设置；
- 上传成功后删除临时 zip，必要时重新排队。

### 41.9 对 PocketScan 的建议

1. 不做账号体系和 TianShu 同步；做本地/WebDAV 备份即可。
2. 备份状态用四态：`pending / uploading / synced / failed`，不要复刻 20 多个同步字段。
3. 文档打包 zip + `manifest.json`（文档、页序、滤镜、OCR、边框），图片按 md5 内容寻址，便于增量备份。
4. 上传队列用优先级队列：最近修改 > 手动备份 > 后台批量。
5. 下载/恢复时按 manifest 重建文档，失败文件单独重试，不要整包回滚。
6. 自动上传只保留“备份到 SAF/WebDAV”，跳过网盘 SDK 和多账号。

## 42. 分享与打印细节

### 42.1 分享面板与格式

- 统一入口 `ShareHelper` / `ShareHelperV2`，参数 `ShareHelperParm`：docId、pageIds、入口来源、`ISharePanelClickListener`、是否批量等；
- 分享面板顶部格式 `ShareTypeEnum`：

| 格式 | cellType | VIP |
|---|---:|---|
| PDF | 555 | 否 |
| Word | 556 | 是 |
| JPG | 557 | 否 |
| 长图 | 558 | 否 |

- `ShareOptionsProvider` 根据文档类型选择面板工厂：
  - 图片/普通文档 → `ShareImagesDocsFactory`；
  - 单个 Office 文档 → `ShareSingleOfficeDocFactory`；
  - 单个 PDF → `ShareSinglePdfDocFactory`；
  - 多个 PDF → `SharePdfDocsFactory`；
  - 图片转 Office → `ShareImg2OfficeFactory`；
  - 混合类型 → `MixTypeDocsFactory`；
- 面板同时组装 `ShareByFileOptions`、`ShareByMoreOptions`、`ShareByLinkOptions`、`ShareSelectConfigOptions`，由 `ShareOptionsParam` 控制显示与默认值。

### 42.2 分享目标与渠道

`ShareAppCompatibleEnum` 固定了一批应用渠道：

| 渠道 | 包名 | 说明 |
|---|---|---|
| QQ | `com.tencent.mobileqq` | `JumpActivity` |
| 微信 | `com.tencent.mm` | `ShareImgUI` |
| 飞书 | `com.ss.android.lark` | `ShareActivity`，不支持多文件 |
| WhatsApp / Business | `com.whatsapp` / `com.whatsapp.w4b` | 支持多图 |
| Messenger / Lite | `com.facebook.orca` / `com.facebook.mlite` | 支持多图 |
| Line | `jp.naver.line.android` | 支持多图 |
| Viber | `com.viber.voip` | 支持多图 |
| Kakao Talk | `com.kakao.talk` | 支持多图 |
| Zalo | `com.zing.zalo` | 支持多图 |
| Gmail / Outlook | `com.google.android.gm` / `com.microsoft.office.outlook` | 邮件类 |
| Telegram | `org.telegram.messenger` | 链接分享 |
| VKontakte | `com.vkontakte.android` | 链接分享 |
| Email | 系统邮件 | `ACTION_SENDTO` |
| Send to PC | 内置 | 电脑端拉取 |
| Copy Link | 内置 | 复制链接 |
| More | 系统分享面板 | `ACTION_SEND` |

- `supportMul` 决定是否支持 `ACTION_SEND_MULTIPLE`；`isEmailApp` 只认 Gmail/Outlook；
- 未安装应用会出现在“未安装列表”，并可跳转对应下载链接（`getDownloadLinkF`）；
- 渠道实现位于 `share/channel/item/*`：微信、QQ、钉钉、企业微信、邮件、链接、发送电脑、更多。

### 42.3 分享数据模式

| 数据类 | 内容 |
|---|---|
| `SingleImageShareData` | 单张图片路径 |
| `LongImageShareData` | 多页长图，`LongImageStitchClient` 拼接，默认 JPEG 质量 85，最大 100 页；按目标应用能力裁剪 |
| `PdfShareData` | PDF 路径 + 目标 Activity 白名单 |
| `SecurityImageShareData` / `SecurityPdfShareData` | 带安全水印/密码的图片或 PDF |
| `SharePageProperty` | 页面 id、旋转、边框、滤镜、路径等 |
| `ShareOtherArguments` | 分享标题、来源、附加参数 |

- 长图分享前会调用目标 App 的图片数量上限，超出时提示或分批；
- PDF/图片分享可附加水印、密码、页边距等参数（见 26 节）。

### 42.4 链接分享与安全链接

- 链接类分享：
  - `ShareNormalLink`：普通链接；
  - `ShareSecureLink`：安全链接，类型 `secure_link`，支持邮件主题、页面删除校验；
  - `ShareQrCode`：二维码；
  - `ShareCopyLink`：复制链接；
  - `SendToPc`：上传后由电脑端下载；
- `ShareDocLinkTask` 负责上传并生成链接，回调成功/失败；
- `ShareLinkPdfSettingDialog` 提供链接分享的 PDF 设置：
  - 是否带 CS logo；
  - 是否发送给好友；
  - 水印与页面设置；
- `ShareOptimization` 的上传细节见 26.3：`.jpage`、图片、office JSON 三类对象并发上传，失败可中断。

### 42.5 分享前压缩

- 图片压缩 `ImageCompressActivity`：
  - 两段式：`ImageCompressSelectFragment`（选择页/质量）→ `ImageCompressPreviewFragment`（预览/确认）；
  - MVI：`ImageCompressIntent/Action/State`；
  - 压缩器 `ImageCompressHelper`，支持安全水印 `SecurityWaterMarkModel`；
- PDF 压缩 `PdfCompressActivity`：
  - 同样两段式 `PdfCompressSelectFragment` → `PdfCompressPreviewFragment`；
  - `PdfCompressHelper` 负责实际压缩；
- 压缩结果可“另存为新文档”或直接分享。

### 42.6 打印

- 入口 `PrintNavigation`：
  - 判断 `PrintUtil.m8215580808O()`（是否支持 App 内打印）；
  - 不支持时直接进系统打印 `SystemPreviewActivity`；
  - 支持时弹 `PrintTypeDialog`，提供“App 内打印 / 系统打印 / 购买打印机”；
- App 内打印：`PrintUtil.printDocImpl` → `PrintAssistActivity` → `GpyDelegateImpl` / Quyin printkit；
- 系统打印：`SystemPreviewActivity` → `SystemPreviewFragment` → `CsPrintImageAdapter`（`PrintDocumentAdapter`）；
- 打印内容类型：`PRINT_CONTENT_NORMAL`、`PRINT_CONTENT_PAPER`、`PRINT_CONTENT_OFFICE`、`PRINT_CONTENT_CERTIFICATE`，分别对应不同促销配置；
- `PrintHandleHook` 通过代理 `android.print.IPrintManager` 和 `PrintDocumentAdapterDelegate` 的 Handler，拦截系统打印调用（用于进度/水印等增强）；
- `PrintUtil` 还会处理页面降采样、黑白转换、方向与 fit/fill 缩放（详见 26.4）。

### 42.7 对 PocketScan 的建议

1. 分享用系统 `ACTION_SEND`/`ACTION_SEND_MULTIPLE` + FileProvider 即可，不必枚举上百个渠道；最多额外做“微信/QQ/邮件/发送到电脑”快捷入口。
2. 分享格式保留 PDF、JPG、长图三种；Word 转档不作为本地能力。
3. 分享前提供简单压缩选项：原图 / 高质量 / 小体积，映射为 JPEG 质量与最长边限制。
4. 安全链接、二维码、复制链接不做；如需要，可生成带密码的 zip。
5. 打印只接系统 Print Framework，自定义 `PrintDocumentAdapter`，复用 26.4 的降采样/黑白/缩放策略；不接第三方打印 SDK。
6. 水印开关复用 `WatermarkStamper`，不做会员额度体系。

## 43. 账号与登录体系

### 43.1 登录方式与上次登录跳转

- 登录类型由 `LoginType` 枚举定义：

| 枚举 | type 字符串 | 含义 |
|---|---|---|
| `WE_CHAT` | `we_chat` | 微信登录 |
| `VALIDATE_CODE` | `validate_code` | 验证码登录 |
| `EMAIL` | `email` | 邮箱 |
| `PHONE` | `phone` | 手机号 |
| `A_KEY` | `a_key` | AKey / 企业密钥 |
| `GOOGLE` | `google` | Google |
| `NO_RECORD` | `no_record` | 从未登录 |

- 上次登录方式写入 `PreferenceUtil` 的 `last_login_type` 键：
  - 登录成功后 `recordLastLoginType(LoginType)`；
  - `hasNeverLogged()`、`isMobileLastLogin()`、`isEmailLastLogin()`、`isGoogleLastLogin()`、`isWeChatLastLogin()`、`isAKeyLastLogin()` 供登录页做默认入口与自动跳转。
- 登录方式页 `LoginWaysFragment`：
  - 提供 Google、手机号、邮箱三条入口，并按上次登录方式自动定位；
  - Bundle 参数 `forbid_auto_jump` 可禁止自动跳转；Companion 还有静态开关控制 Google 入口的显隐/位置；
  - 隐私协议由 `RCNPrivacyChecker` 校验，协议文案由 `AccountProtocolHelper` 绑定；`AgreementInterface` 负责勾选状态与登录按钮可用性；
  - 布局会根据 Google 服务可用性调整（`AccountUtils.m11072708O8o0()` 时把协议区挂到 `ll_google` 下方，否则挂到底部）。
- 登录路由统一走 `LoginRouteCenter` + `LoginMainArgs` + `CSLoginCaller`，宿主为 `LoginMainActivity`；各业务只传来源与参数，不直接拼登录页。
- 二维码登录确认 `QrCodeConfirmLoginFragment`：
  - 参数：`qr_id`、`qr_push_body`（HashMap）、`qr_push_error_tips`、`extra_web_login_from`；
  - 点击登录后调用 `QrWebLogin.m36451o(qrId, body)`，返回码语义：
    - `0` 成功，Toast 后按来源路由或 `setResult` 回传；
    - `206` 账号登录信息异常，弹“重新登录/取消”对话框；
    - `109` 使用服务端下发的 `qr_push_error_tips` 提示；
    - 其他失败统一提示扫码失败；
  - 来源码：`80081 cscan`、`80082 cs_ocr_result`、`80083 CSShare`、`80084 CSMore`、`80085 CSscantologin`、`80086 CSscantologinPop`、`80087 CSTaskCenter`、`80090 Office PC 编辑`、`80092 PC 导入`。

### 43.2 多账号切换

- 入口 `SwitchAccountActivity`，ARouter 路径 `/account_api/switch_account_list`，参数 `extra_from`；若 `AccountSwitchAbUtils.m110500080()` 关闭则直接 `finish()`。
- `SwitchAccountViewModel`：
  - 从本地凭证池读取 `AccountCredential` 列表，按最近使用排序；
  - 最多保留 5 个账号：`CollectionsKt.m118942OoO8o8(credentials, 5)`；
  - 状态 `SwitchAccountUiState`：`accounts`、`canAdd`（数量 < 5）、`isLoggedIn`、`currentUid`、`isSwitching` 等；
  - 切换前检查网络（`NetworkMonitorManager.OoO8()`），并用 `isSwitching` 防重入；
  - 若当前正在同步，先弹“中断同步并切换”确认，确认后走 `onInterruptSyncConfirmed`；
  - 登录成功回调 `onAddAccountLoginSucceeded`、`onReloginSucceeded`，失败/切换结果由事件 Channel 发出；
  - 删除账号 `removeAccount(uid)` 同时清理本地凭证。
- 切换执行链：
  - `SwitchLoginController` 负责真正切换登录态与修正 API 域名；
  - `PasswordFreeLoginHelper` 尝试免密登录；
  - `SwitchResult` 状态：`Success`、`TokenExpired`、`Deregistered`、`CredentialBroken`、`NetworkError`、`RiskOrError`；
  - 凭证模型 `AccountCredential` 字段：`uid`、`loginType`、`accountName`、`areaCode`、`accountType`、`nickName`、`tokenPwd`、`password`、`clientId`、`avatarUrl`、`wechatNickName`、`wechatAvatar`、`lastLoginTime`、`bindInfo`、`isLastLoginAccount`、`isActive`；
  - 凭证持久化：`AccountCredentialDbHelper` / `AccountCredentialDao` / `AccountCredentialRow`，字段经 `CredentialFieldCipher` 加密；`LoginArchiver`、`CurrentAccountSeeder` 负责归档与首启种子。
- “切换账号 / 退出登录”二选一对话框为 `SwitchOrLogoutDialogFragment`，仅在 AB 开启且凭证数 > 1 时出现；否则直接走退出流程。

### 43.3 账号管理（绑定 / 改绑 / 昵称 / 注销）

- `MyAccountFragment` 的账号设置项（`SettingPageRightTxtLinear.itemType`）：

| itemType | 功能 | 处理 |
|---|---|---|
| 0 | 昵称/账号 | 有登录态进资料编辑，否则拉起登录 |
| 1 | 会员权益 | 购买/续费页 |
| 2 | 微信 | 绑定/解绑 |
| 3 | 修改密码 | `/me/change_password` |
| 4 | 教育认证 | H5 |
| 5 | 云存储 | 扩容/兑换 |
| 6 | 积分 | 积分页/购买积分 |
| 7 | 传真余额 | 传真充值 |
| 8 | 优惠券 | 权益页或 H5 |
| 9 | 更换图标 | 图标选择 |
| 12 | 订阅管理 | Stripe 订阅管理 |
| 13 | 登录设备 | `SettingsActivity` 第 5 页 |
| 14 | 账号管理 | `SettingsActivity` 第 6 页 |
| 15 | 切换账号 | `/account_api/switch_account_list` |

- 底部登录/退出项（`SettingLogInOrOut.itemType`）：`10` 退出登录、`11` 登录、`15` 切换账号。
- 退出前若同步线程仍在运行（`SyncThread.m919700()` / `o0O0()`），先弹强制退出确认，再调用 `LogoutAccountDataTask`。
- `ChangeAccountFragment`：
  - 通过 `BindListResData` 展示手机、邮箱、微信、Google 的绑定状态；
  - 已绑定项可“更换”，未绑定项可“去绑定”；
  - 改绑手机/邮箱走 H5：`&type=mobile|email&had_low_purchase=0/1`；
  - 昵称编辑对话框限制 16 个字符，空昵称不提交；
  - 页面底部提供“删除账号”入口，跳注销流程；
  - 静态字段暂存改绑结果：`f67033o008808`（区号）、`f129064o880`（手机号）、`f67034o08`（邮箱）。
- 注销首页 `CloseAccountHomeFragment`：
  - 说明文案区分“普通注销”和“含真实签署文档注销”；
  - 展示不可注销原因（位掩码）：`801` 存在真实签署文档、`802` 企业/团队、`804` 订阅未取消、`808` 其他；
  - 请求注销返回码：`200` 成功进入确认页；`5xx` 服务不可用；`746` 账号异常；`801` 允许继续；其他进入失败页；
  - 失败页 `FailCancelAccountFragment` 按位展示原因，并提供“管理订阅”链接与“联系我们”入口。
- `LogoutAccountDataTask` 本地清理顺序（对 PocketScan 有参考价值）：
  1. 停止同步线程并等待（最多 60s）；
  2. 更新或删除 `Documents.SyncAccount` 的 `account_state`；
  3. 清空商品/权益缓存 `CSProductServices.clearProductMap()`；
  4. 移除账号相关 SharedPreferences：`Account_ID`、`account_login_password`、`token_Password`、`KEY_NICK_NAME`、`Account_UID`、`Area_Code`、`Account` 及大量同步混淆键；
  5. `WebStorage.deleteAllData()`、`AccountUtil` 置空、同步状态复位；
  6. 重置新手任务、广告入口、间隔任务、备份状态、企业数据切换；
  7. 最后发 `LoginOutEvent`，必要时重新拉起登录页。

### 43.4 登录设备与账号列表接口

- 设置页入口由 `MyAccountRepo` 控制：
  - `itemType 13` 登录设备：仅登录态、非企业、非定制渠道时展示，右侧“查看设备”；
  - `itemType 14` 账号管理：需 `AppConfigJsonUtils.m915128o8o().multi_account.display_entrance == 1`，且本地 `SyncAccountDao` 记录数 > 1。
- 登录设备 `DeviceListViewModel`：
  - 查询：`GET {api}/get_device_token_list`，参数 `token`、`client_app`；
  - 删除：`GET {api}/set_device_offline`，参数 `token`、`offline_client_id`、`offline_device_id`；
  - `DeviceLoginBean` 字段：`client_id`、`device_id`、`client_name`、`client_ip`、`current_device`；
  - 列表把 `current_device == 1` 排在最前，当前设备行不显示删除按钮；
  - 删除前二次确认，成功后本地移除并刷新。
- 账号管理 `AccountManagementViewModel`：
  - 查询：`POST {api}/bind_list_by_uid`，参数 `device_id`、`token`、`client_id`、`client_app`，请求体为 uid 列表（`AESEncUtil.EncType.SecurityCheck` 加密后逗号拼接）；
  - 响应 `HashMap<uid, AccountLoginData>`；
  - `AccountLoginData`：`uid`、`login_time`、`bind_list`；
  - `BindInfo`：`type`（`mobile` / `email` / `wechat` / `google` / `apple`）、`account`、`nickname`；
  - 列表分“当前账号”和“其他账号”两段，当前账号高亮；
  - 登录时间按语言格式化：俄语 `dd.MM.yyyy`、中文 `yyyy年MM月dd日`、其他 `MM/dd/yyyy`；
  - 每个账号还统计本地文档数（`SyncAccountDao` + `DocumentDao`）。
- `AccountListItem` 为账号列表行模型，包含分组标题、账号标题、绑定摘要、登录时间、文档数、是否当前账号等字段。

### 43.5 登录态抽象

- `AccountListener` 定义账号层对外能力：
  - `getAccountType()`、`getTokenPwd()`、`mo912778o8o()`（账号标识）、`mo91280888()`（UID）；
  - `Oo08()` / `oO80()` / `mo91275080()` 表示登录、同步、企业等状态；
  - `O8(long)` 更新账号 ID，`mo91278o00Oo(SyncApi.SyncProgress, Vector)` 回传同步进度。
- 业务侧统一通过 `SyncUtil` 判断登录态（`m92074O8oOo8O`）、取 UID/Token/区号；账号偏好分散在 `AccountPreference`、`PreferenceHelper`、`PreferenceUtil` 三套。
- 设备信息接口 `DeviceInfoResponse` 为 `ret/data/err` 结构，`DeviceInfoResponseData` 仅含 `device_info`，`DeviceInfoData` 仅含 `is_first_day`，用于判断设备首日。

### 43.6 对 PocketScan 的建议

1. PocketScan 定位单机工具，不做多账号体系；如未来接入账号，优先系统账号或自建 OAuth，不做“5 个凭证 + 免密切换”。
2. 本地可保留一个“账号资料”页（昵称、头像、绑定状态占位），不实现真实绑定与设备管理。
3. 退出登录只做本地数据清理，参考 43.3 的清理顺序：先停后台任务，再删账号表、偏好、WebView 存储与缓存。
4. 注销流程保留“不可注销原因 + 二次确认”，但不接服务端检查；本地可提示“先导出文档/关闭同步”。
5. 登录设备、账号管理、二维码登录、订阅管理均依赖云端，不在 PocketScan 复刻范围内。

## 44. 本地文件备份（BackUp）

> 这里的“备份”不是应用数据备份/恢复，而是把手机里的 PDF、Word、Excel、PPT 自动收录进扫描全能王的“备份”文件夹，并跟随账号同步上传到云端。`AndroidManifest` 中 `allowBackup=false`，系统级备份被关闭。

### 44.1 入口与开关

- 入口 Activity：`BackUpActivity`，ARouter 路径 `/backup/main`；
  - Extra `arg_to_setting_page=true` 时直接展示 `BackUpSettingFragment`，否则展示 `BackUpMainFragment`；
  - 进入前校验企业权限 `RestrictFunction.FuncBackupsData`（参数 `data_backup`），受限则直接结束。
- 开关/实验：`BackUpExp` 读取服务端 AppConfig 的 `show_backup`：
  - `1`：完整备份功能；
  - `2`：简化/入口变体（首页仍展示云空间）；
  - 定制渠道 `VendorHelper.m112393888()` 下关闭。
- 自动备份总开关：`BackUpHelper.m30462O00()`，默认 `false`；
  - 首次进入设置页 `m304550O0088o()` 会把 `pdf/word/excel/ppt` 四种类型一次性写入偏好，并把 `key_type_backup_initted` 置 false；
  - 仅移动网络开关：`key_switch_auto_backup_with_mobile`，默认 `false`，关闭时只在 Wi-Fi 下自动备份；
  - 云空间提示：`key_backup_show_cloud_space`，默认 `true`，可手动关闭首页云空间卡片。

### 44.2 扫描条件与去重

- 支持类型（`BackUpManager.OoO8`）：
  - PDF：`pdf`；
  - Word：`doc`、`docx`；
  - Excel：`xls`、`xlsx`；
  - PPT：`ppt`、`pptx`。
- 两条扫描路径：
  - `queryForTrace`：扫描全部支持类型；
  - `queryAllDocsByMediaStore`：只扫描用户在设置里勾选的类型。
- 扫描实现：
  - 通过 MediaStore 查询文档文件，封装为 `LocalDocItem`（路径、修改时间等）；
  - 过滤不存在的文件；
  - 计算文件 MD5 去重；
  - 再排除偏好中已记录的 MD5，避免重复收录。
- 已备份记录（按账号隔离，键名由 `SyncUtil.m921380OO8(context)` 加前缀）：
  - `key_saved_backup_files_md5`：已收录文件的 MD5 集合；
  - `key_saved_backup_files_title`：已收录文件所在目录集合；
  - `key_backup_success_time`：上次成功备份时间（本地化日期 + `HH:mm`）；
  - `key_backup_pdf_preview_tip`：记录 `yyyyMM`，用于控制 PDF 预览提示的每月展示。

### 44.3 备份目录与导入队列

- 目录结构：
  - 根目录固定 `dir_backup`，显示名为“备份”；
  - 设备子目录 `dir_backup_<md5(deviceId) 前 6 位>`，避免多设备互相覆盖；
  - 子目录标题为 `Build.BRAND + " " + Build.MODEL`。
- 启动流程 `BackUpManager.startLoadData`：
  1. 打开自动备份开关，重置本次进度；
  2. 可领取备份礼包；
  3. 状态置 `Searching(!hasSavedMd5)`；
  4. 后台同时执行两条扫描，合并结果并清空待处理列表；
  5. 若无待备份文件：有历史成功时间则 `Completed(false)`，否则 `NoBackUpFiles`；
  6. 否则下标归零，进入 `m30482o0OOo0()`：确保 `dir_backup` 与设备子目录存在，然后从第一个文件开始导入。
- 单文件导入：
  - 用 `PdfImportHelper.checkTypeAndImportOfficeByPath(..., importOriginPdf=true)` 导入，自动识别 PDF/Office；
  - 导入完成后调用 `PriorityUploadDocManager` 标记优先上传，并首次注册 `BackUpSyncDocUploadImpl` + `SyncThread` 触发云同步；
  - 每个文件处理完推进下标，直到全部完成，写入成功时间；
  - 失败/加密文件会走 `onExcludeEncrypted` 等回调结束当前项。
- 统计日志：按 `pdf_num`、`ppt_num`、`excel_num`、`word_num` 上报本次扫描数量。

### 44.4 状态机与界面

`BackUpStatus` 状态：

| 状态 | 含义 | 界面表现 |
|---|---|---|
| `Init(netUnavailable)` | 初始/不可自动备份 | 无网络提示或“开启自动备份” |
| `Searching(hasNoHistory)` | 正在扫描本机文件 | 搜索图标 + 旋转动画 |
| `BackUpping(index, total)` | 正在逐文件备份/上传 | 进度“index/total”，可暂停 |
| `Pause` | 用户暂停 | 显示“继续” |
| `OtherSyncing` | 其他同步任务占用 | 提示稍后 |
| `Completed(cloudFull)` | 完成 | `cloudFull=true` 提示云空间已满并引导扩容；否则显示成功时间 |
| `NoBackUpFiles` | 没有可备份文件 | 空状态提示 |

- 状态判断工具：`BackUpStatusKt`：
  - `isBackUpping`：仅 `BackUpping`；
  - `isCompleted`：仅 `Completed`；
  - `canAutoStart`：`Init/Completed/NoBackUpFiles` 且自动开关开启、Wi-Fi 或允许移动网络。
- `BackUpStatusView` 是可在导入页复用的状态条：
  - 按钮按状态切换“暂停/继续/刷新/设置/打开/扩容”；
  - PDF 导入页通过 `startLoadDataInImportPage` 回调直接拉起备份；
  - 进入设置页：`/backup/main?arg_to_setting_page=true`；
  - 云空间满时引导 `Function.NONVIP_EXPANSION` 购买。
- 自动启动 `BackUpManager.m30471O8ooOoo()` 条件：
  - 实验开启、已登录、有存储权限；
  - 云空间使用率 < 100%；
  - 当前状态为 `Init/Completed/NoBackUpFiles`；
  - 自动开关开启且网络满足“Wi-Fi 或允许移动网络”。

### 44.5 对 PocketScan 的建议

1. PocketScan 已实现简化版“本机文档收录”：多选 PDF/图片，按“URI + 大小 + 文件名”去重，逐个导入为独立文档；不做文件夹自动扫描、云上传与账号前缀目录。
2. 说明：Android 16 的 `ACTION_OPEN_DOCUMENT_TREE` 在该机型上会拒绝授权文件夹（“无法使用此文件夹”），因此改用 `OpenMultipleDocuments` 多选文件，避免依赖目录树授权。
3. 保留“自动备份 / 仅 Wi-Fi”开关可作为后续增强；若要做，扫描范围建议限定用户选定目录或相册。
4. 状态机可复用 `Init/Searching/BackUpping/Pause/Completed/NoBackUpFiles`，去掉云空间与扩容分支。
5. 若需要真正的应用数据备份，另做“导出 zip（数据库 + 页面图片 + 偏好）”，不要依赖系统 `allowBackup`。

## 45. 图片修复 / 上色（ImageRestore）

### 45.1 入口与两种模式

- 拍摄模式：`CaptureMode.IMAGE_RESTORE`，对应 `ImageRestoreCaptureScene`；
- 两种子模式由 `action_restore_type` 区分：
  - `0`：照片修复（老照片/黑白照片增强）；
  - `1`：照片上色（colorize）。
- 拍摄页顶部可切换“修复 / 上色”，并用 `PreferenceHelper` 记录上次模式与新手引导是否已展示；
- 引导浮层包含前后对比图、示例入口、开始按钮与“不再提示”复选框；
- 示例页 `ImageRestoreIntroductionActivity`：
  - 按国家/渠道选择不同示例图（国内、英文、通用）；
  - 修复模式展示 2~3 组前后对比，上色模式展示 1 组；
  - 点击“开始修复 / 开始上色”返回拍摄页并继续。
- 支持两条输入路径：
  - 相机拍摄：`restore_shutter_button`；
  - 相册导入：`restore_import`，走系统选图，再复制到应用临时目录。
- 拍摄/导入前会做登录合规检查 `LoginForComplianceDialog`；未登录时先拉起登录。

### 45.2 裁剪与额度提示

- 拍摄或导入后进入 `ImageEditActivity`，承载 `ImageRestoreTrimFragment`；
- 裁剪页能力：
  - 自动边框：`ScannerUtils.decodeImageS` + `detectImageS` 检测四角；
  - 手动边框：`ImageEditViewLayout` 拖动四角，放大镜 `MagnifierView` 辅助；
  - 左转/右转、自动/手动边框切换；
  - 记录裁剪框与旋转角，裁剪参数未变化时直接复用上次结果，避免重复请求。
- 额度体系：
  - `UserPropertyAPI.oO80()` 返回 4 个整数，分别用于上色余额、修复余额及对应上限；
  - 非会员显示“剩余 N 次”提示条，并可点击升级；
  - 服务端配置 `image_quality_restore_count` 控制免费次数，缺省 20；
  - 购买入口按模式区分：`Function.IMAGE_RESTORE` / `Function.IMAGE_RECOLOR`，来源 `FROM_IMAGE_RESTORE` / `FROM_IMAGE_RECOLOR`。
- 点击“下一步”时：
  - 先检查网络；
  - 修复模式在余额为 0 时直接拉起购买；
  - 否则先做 `IPOCheck`，再发起云端处理。

### 45.3 云端调用与错误处理

- 接口：`/image_quality_restore?platform=android&cs_ept_d=...`，上传裁剪后的图片；请求带 UUID，用于取消/去重；
- 处理中显示 `ProgressWithTipsFragment`，可取消；取消后丢弃迟到的回调；
- 成功返回：
  - `imagePath`：修复/上色后的图片；
  - `imageOnlyTrim`：裁剪后的原图，用于结果页“修复前”对比。
- 错误码：
  - `103`：额度不足，提示剩余次数并引导购买；
  - `200`：图片过小或未产出结果，直接结束；
  - 其他：上报 `CSRestoreWrong`，提示“服务器错误”。
- 内容安全：命中敏感内容时弹提示，提供“反馈”入口（`/me/feed_back`，类型 `LAB-Restore`，附图片路径）。

### 45.4 结果页与保存

- `ImageRestoreResultActivity` 入参：
  - `ParcelDocInfo`：目标文档信息；
  - `PagePara`：`imagePath`（修复后）、`imageOnlyTrim`（裁剪原图）、`rawPath`、`rotation`、裁剪框；
  - `extra_from`（`image_restore` / `colorize`）、`extra_from_import`、开始加载时间。
- 对比控件 `DragCompareImageView`：
  - 底图绘制修复后图片，上层按拖动比例裁剪绘制原图；
  - 中间滑动块使用 `icon_sliding_block_horizontal`；
  - 左上/右上绘制“修复前 / 修复后”或“上色前 / 上色后”标签；
  - 底部提示“拖动滑块查看对比”，首次进入有位移动画；
  - 拖动回调上报 `CSImageRestoreResult/drag_slider`。
- 操作：
  - 保存：把结果页图片插入文档（新建或已有），生成原图/裁剪图/缩略图路径与宽高，新文档自动打“照片”标签并触发同步；
  - 再拍一张：保存当前结果后返回拍摄；
  - 分享：`BottomImageShareDialog`，支持微信/朋友圈/QQ/WhatsApp/Line/Messenger/Twitter/Facebook/更多；非会员分享会叠加 `CamScanner_ImageRestore` / `CamScanner_Recolor` 水印；
  - 推荐：分享并附带推荐文案；
  - 保存到相册：`ShareSaveDCIM`。
- 返回键：弹“退出后本次修复不保留”确认框；
- 标题：默认取原文件名或“图片增强”，支持重命名，走敏感词校验。

### 45.5 对 PocketScan 的建议

1. 云端修复/上色不复刻；可做本地“老照片增强”滤镜（对比度、去噪、锐化、暖色），或后续接入自建模型。
2. 结果页的前后对比滑杆值得复用：原图与处理后图片叠放，按拖动比例裁切，配“前/后”标签与首次动画。
3. 保存链路可简化为：写入当前文档一页 + 保存到相册 + 系统分享。
4. 额度、会员购买、免费水印与推荐分享均依赖账号/商品体系，不在 PocketScan 范围内。

## 46. 会员 / 订阅 / 支付体系

### 46.1 权益与功能位

- 权益分层：普通用户、会员（Premium）、PDF VIP、企业/VIP 账号；积分为独立商品 `ProductEnum.POINT`；
- 免费体验：7 天试用、1 元试用、首购礼包、硬件捆绑优惠券（`HardwareVipBundleCN`）等；
- 功能位 `Function` 是购买入口的统一枚举（上百项），按场景分几类：
  - 文档能力：`PDF_TO_WORD`、`PDF_TO_EXCEL`、`PDF_TO_PPT`、`OCR`、`WORD_EXPORT`、`EXCEL_EXPORT`、`FROM_HD_SCAN`；
  - 水印/安全：`ADD_WATERMARK`、`PDF_WATERMARK_FREE`、`REPEAT_WATERMARK`、`FROM_SECURITY_MARK`、`PDF_PASSWORD`；
  - 云与空间：`CLOUD_UPGRADE`、`ICLOUD_SPACE`、`FROM_FUN_AUTO_UPLOAD`、`SYNC_CLOUD_STORAGE_LIMIT`；
  - 图片能力：`IMAGE_RESTORE`、`IMAGE_RECOLOR`、`DE_MOIRE`、`PICTURE_WATERMARK_FREE`；
  - 证件/票据：`ID_CARD`、`FROM_CERTIFICATE_*`、`SCAN_BILL`、`SCAN_BOOK`；
  - 入口/运营：`MARKETING`、`MAIN_WEEK`、`CS_NEW_COUPON_POP`、`VIP_UPGRADE`、`BUBBLE_VIP_EXPIRES`。

### 46.2 支付渠道与商品

- 支付渠道码（`payway`）：
  - `4`：Google Play / Google Pay（默认）；
  - `1`：支付宝；
  - `2`：微信；
  - `13`：华为 HMS；
  - `16`：抖音支付；
  - `99`：自动选择（优先 Google Play，未安装则 HMS）。
- 商品模型 `QueryProductsResult.ProductItem`：
  - `productId`：一个商品可对应多个渠道商品 ID；
  - `price_info`：首购价、原价、币种；
  - `consume`：`PayTypeUtils.O8()` 区分订阅与一次性消耗品；
  - `propertyId`：权益属性，用于判断是否是会员类商品；
  - `quitPurchaseProcess`：登录/切换账号时中断购买。
- 商品查询由 `CSProductServices` 统一负责：`initRequest`、`requestProductData`、`getProductItem(productId, payType)`、`getFirstCompatItem`（找当前渠道可用商品）、`getProductId`。
- 计费类型：订阅（subscription）与消耗品（consume）分别上报 `PurchaseTrackerUtil`。

### 46.3 购买入口与主流程

- 业务侧统一走 `PurchaseSceneAdapter`：
  - `purchaseVip(activity/fragment, PurchaseTracker, requestCode)`；
  - 内部转给 `CSMarketServices.purchaseVip(...)`，由市场模块决定购买页/弹窗/引导页；
  - 请求码用于各业务区分回调（如 100/101/102/103/105）。
- `CSPurchaseClient` 是购买流程的核心封装：
  1. 初始化：注册商品加载、支付环境探测（支付宝/微信/Google Play/HMS/抖音是否安装）；
  2. 登录拦截：未登录先走 `LoginHelper` 一键登录；购买后未登录则提示绑定手机号；
  3. 商品选择：校验 `ProductResultItem`、渠道兼容性、首购价；
  4. 下单：`CSPayConfiguration` + `PayOrderRequest` 创建订单并监听 `LivePayResponse`；
  5. 结果处理：`UpdateVipTask` 刷新 VIP 等级，按商品类型分发（会员/积分/电子签名/水印/硬件礼包）。
- `LivePayResponse` 关键返回码：
  - `20010`：成功；
  - `800010`：需换新商品 ID 重新下单（1 元试用等）；
  - `900010`：购买失败/低价限制，弹限制提示；
  - `20012`：可重试。
- 成功后的 UI：
  - 会员：升级成功弹窗、7 天试用成功弹窗、去权益页；
  - 积分：Toast“购买成功”、未登录提示绑定；
  - 水印：购买成功后刷新水印权益；
  - 电子签名：购买成功后结束当前页；
  - 硬件礼包：按 `pay_success_pop_flag` 展示优惠券/购买引导。
- 失败/异常：网络错误、商品不可用、平台限制、支付取消分别上报并提示；购买页关闭规则由 `CSPurchaseClient.m83052oO()` 按当前 Activity 类型判断（主界面、文档页、WebView 等不关闭）。

### 46.4 订阅管理（Stripe）

- 设置页“订阅管理”入口：`StripeSubscriptionManagementActivity/Fragment`；
- 数据模型 `StripeSubscriptionModel`：
  - `sub_id`、`category`、`subscription_name`；
  - `amount`、`currency`；
  - `expire_time`、`next_time`；
  - `isSubscribe`；
  - 周期单位常量 `day/month/year`。
- ViewModel：
  - `querySubscription()`：查询当前订阅；
  - `cancelSubscription(subId)`：取消订阅；
  - 两者均为 Flow + IO 调度，Fragment 负责列表/取消确认弹窗/结果提示。
- Web 侧支付成功通过 `StripePaySuccessControl` 桥接：H5 action `stripe_pay_success` → `activity.setResult(-1)`，返回设置页刷新权益。
- 取消订阅有二次确认弹窗 `StripeCancelSubscriptionDialogFragment`，成功后刷新列表。

### 46.5 H5 购买桥（PremiumBuy）

- WebView 内购买由 `PremiumBuy` 处理：
  - 渠道字符串映射：`alipay` → 1、`wechat` → 2、`douyinpay` → 16、其他 → 4（Google Play）；
  - 向 H5 回传 JSON：`product_id`、`intsig_key`（登录 token 加密）、`encrypt_uid`、`status`（成功 1/失败 2）、`ret`、可选 `recall_flag`；
  - 通过 `webViewFragment.oO0o(json)` 注入 JS 回调；
  - 2 秒防重入，避免 Web 侧连续触发下单。

### 46.6 对 PocketScan 的建议

1. 不做支付、订阅、积分、优惠券与会员权益；PocketScan 定位离线工具，全部功能默认可用。
2. 不引入免费水印/次数限制/云空间配额，避免把核心能力做成付费墙。
3. 若未来需要赞助/买断，只做一次性的应用内购买或捐赠入口，不复刻渠道分发、首购价、试用、恢复购买和多层权益。
4. 订阅管理、Stripe、H5 购买桥均依赖账号与服务端，不在复刻范围。
5. 可借鉴的只有“功能位枚举”的组织方式：用统一入口标识记录用户从哪个功能发起操作，便于本地埋点与后续扩展。

## 47. 逆向覆盖范围小结

| 链路 | 状态 | 文档章节 |
|---|---|---|
| 边框检测（Java + native） | 完整 | 5、7 |
| 实时检测 + 自动拍摄 | 完整 | 5 |
| 裁剪/透视/去弯 | 完整（含模型判定） | 9 |
| 增强/滤镜编排与分派 | 完整（含超清滤镜降级） | 3、13 |
| 去阴影 | 完整（含新旧模型开关） | 3、13 |
| 页面场景分类 | 接口与调用链完整，模型不可复用 | 13.4 |
| 拍摄质量检测 | 完整 | 8 |
| 图片编码质量 | 完整 | 10 |
| 长图拼接（LargeScan） | 采样/调用链完整；PocketScan 已实现简化版 | 14 |
| 文档方向检测 | 调用链与开关完整；PocketScan 已用 OCR 打分实现 | 15 |
| 证件扫描模式 | 采集链与拼版模板完整；PocketScan 已实现身份证版 | 16 |
| 页面场景分类 | 两套体系与 50 类标签完整；PocketScan 已实现 OCR 智能标题 | 17 |
| 二维码 / 条码 | 双引擎与 17 种格式完整；PocketScan 已实现页面二维码识别 | 18 |
| 白板 / 书写垫 | 书写垫背景替换依赖 native；PocketScan 已实现白板增强滤镜与手写标注 | 19、21.6 |
| OCR | 接口与架构完整，模型不可复用 | 11 |
| PDF 导出 / 文本层 | 完整（API 层），业务调用在 Flutter 侧 | 12 |
| PDF 导入 / 读取 | API 完整但需授权 key；PocketScan 已用 PdfRenderer 实现导入 | 20 |
| 签名 / 水印 | 水印链路完整；PocketScan 已实现手写签名、文字水印与手写标注 | 21 |
| 发票 / 票据识别 | 识别、查验、编辑、Excel/PDF 导出链路完整（识别与 xlsx 生成在云端）；PocketScan 已实现本地字段抽取 + CSV 导出 | 22 |
| 图片转 Word / Excel / PPT | `/image2json` 参数、JSON 版面结构、预览编辑与导出链路完整（还原与转档在云端）；PocketScan 未实现 | 23 |
| 拍照翻译 | Android 侧采集/裁剪/路由完整，翻译与重绘在 Flutter；PocketScan 未实现 | 24 |
| 书籍 / 双页拆分 | 检测、方向判定、裁剪增强与入库链路完整（检测在 native）；PocketScan 已实现竖直书脊拆分 | 25 |
| 分享 / 打印 | 分享类型、免费水印、链接上传与系统打印链路完整；PocketScan 已实现长图导出、页面 JPG 导出与分享 | 26 |
| 云同步（TianShu） | 状态字段、触发条件、同步线程、上传对象与补偿链路完整；PocketScan 未实现 | 27 |
| 文档加密 / 电子签名 | 文件夹锁、单文档密码、ESign 流程与数据模型完整（签署/公证在云端）；PocketScan 未实现 | 28 |
| 证件照制作 | 拍摄、制作接口、SKU 规格与排版链路完整（抠图/换装/美颜在云端）；PocketScan 未实现 | 29 |
| 智能擦除 / 错题扫描 | 擦除接口、题目检测、框选与保存链路完整（模型在云端）；PocketScan 未实现 | 30 |
| 公式识别 | 拍摄、formula_ocr/formula_extract、结果编辑与分享链路完整（识别在云端）；PocketScan 未实现 | 31 |
| 银行流水识别 | 批量识别、结果结构与 Excel 导出链路完整（识别/导出在云端）；PocketScan 未实现 | 32 |
| 录音笔记 | 本版本无独立模块，仅有硬件扫描仪录音文案与手写笔记引擎 | 33 |
| 扫描计数 | 分类/匹配接口与交互完整（计数模型在云端）；PocketScan 未实现 | 33 |
| 文档转换工具 | 转换器分发与执行流程完整（转档在云端）；PocketScan 未实现 | 33 |
| 文档管理 / 搜索 | 目录、标签、本地/语义搜索与删除链路完整；PocketScan 已实现标题/OCR 搜索、标签筛选与软删除回收站 | 34、48.3、48.4 |
| AI 解题 / 问答 | 拍摄、裁边、语言选择与结果路由完整（解题在 H5/服务端）；PocketScan 未实现 | 35 |
| 相机拍摄引擎 | 模式分发、相机后端选择、闪光/分辨率/变焦/设置项与拍摄入库队列完整；PocketScan 使用 CameraX，已实现双击对焦、双指缩放、拖拽预览、网格线与水平仪 | 36、48.5 |
| 多图编辑 / 页面管理 | 页面模型、拖动排序、多选旋转/删除、异步处理队列与保存语义完整；PocketScan 已实现页面管理（长按拖动排序、全选/多选、批量旋转与删除、页码重排） | 37、37.7 |
| 主界面与模板 | 路由、首页模块、新建/导入菜单、文件夹模板与预设数据结构完整（模板内容由服务端下发）；PocketScan 未实现文件夹与模板 | 38 |
| 设置中心 / 偏好体系 | 扫描、导出/PDF、OCR、安全、存储设置的键名与默认值完整（云服务/自动上传依赖账号，不深挖） | 39 |
| 文档导入链路 | 系统文档、相册、PDF、微信、外部打开的入口、类型判断、转换矩阵与入库链路完整（Office/微信依赖外部能力） | 40 |
| 云同步细节 | 同步前检查、消息类型、文件夹版本/重试、优先上传、补偿同步、图片下载、Office 同步与自动上传（云端接口不可复用） | 41 |
| 分享与打印细节 | 面板格式/工厂、渠道包名与 Intent、数据模式、安全链接、压缩流程与打印入口完整；PocketScan 已实现长图/JPG/PDF 分享、系统打印与加密 PDF | 42、48.5 |
| 账号与登录体系 | 登录方式与上次登录跳转、二维码登录确认、多账号切换（最多 5）、绑定/改绑/昵称、登录设备与账号管理接口、注销检查与本地清理完整（云端接口不可复用） | 43 |
| 本地文件备份 | 入口与实验开关、MediaStore 扫描类型、MD5 去重、备份目录、逐文件导入队列、上传与状态机完整（云端上传不可复用）；PocketScan 已实现本地 zip 备份/恢复 | 44、48.6 |
| 图片修复 / 上色 | 双模式采集、裁剪与手动边框、云端修复调用与错误码、前后对比滑杆、保存/分享/相册链路完整（修复与上色在云端）；PocketScan 未实现 | 45 |
| 会员 / 订阅 / 支付 | 权益分层、Function 功能位、渠道码、商品模型、购买/登录拦截/结果码、Stripe 订阅管理、H5 购买桥完整（支付与权益在云端）；PocketScan 不复刻 | 46 |

## 48. PocketScan 本轮扩展（页面管理 / 数据安全 / 导出）

本轮按第 37、34、36、42、44 节逆向结论补齐了一批本地能力，均已编译通过，真机验证状态见 48.7。

### 48.1 页面管理补齐

| 能力 | 实现 |
|---|---|
| 单页快捷菜单 | 正常模式下每张页面卡片右侧「更多」：左转 90°、右转 90°、复制页面、重拍、删除页面 |
| 复制页面 | `DocumentRepository.copyPages`：按页面顺序逐页解码原图，另存为新页面文件并插入到原页之后，后续 `orderIndex` 顺延；管理页底部新增「复制」批量入口 |
| 重拍 | 新增 `retake/{documentId}/{pageId}` 路由，复用拍摄页；拍完直接 `updatePageBitmap(pageId, 新图, ORIGINAL)` 原位替换并返回，不新建页面 |
| 排序/旋转/删除 | 沿用第 37.7 节实现；删除改为软删除（见 48.3） |

### 48.2 算法修复

- 双页拆分（`DoublePageSplitter`）：原实现只找暗谷且要求严格局部极大，遇到"书缝是白边亮缝"的书页或正文暗块会漏检/误检。新实现：
  1. 只在中部 40%~60% 搜索；
  2. 取与左右两侧（4%~10% 宽度）平均明暗差最大的一列，暗谷、亮缝都支持；
  3. 用上/中/下三段分别复核，至少两段反差 >3 才接受；
  4. 整列反差阈值 14。
  实测 4058×2868 书页在 55% 处检出亮缝（反差 21.9），单页扫描图反差均 <12 被拒绝。
- 去阴影黑弧带：`ImageStore.savePage` 在 JPEG 编码前统一铺白底，`renderCropped` 透视输出也先铺白，消除透明像素被 JPEG 压成黑色造成的边缘黑弧。

### 48.3 软删除与最近删除

- `pages` 表新增 `deletedAt`（Room v4 迁移），删除页面只写时间戳、保留图片文件；
- 文档详情「更多 → 最近删除」列出已删页面，可恢复（追加到末尾）或彻底删除（删库行 + 图片）；
- 正常列表、导出、OCR、页面管理均自动过滤已删页面；页码在删除后自动压紧。

### 48.4 搜索、标签

- `documents` 表新增 `tags`（Room v5 迁移），文档详情「更多 → 标签」用逗号分隔编辑；
- 首页新增搜索框：匹配标题与各页 OCR 缓存文本；标签行按现有标签筛选；
- 文档卡片展示标签，搜索结果为空时显示提示。

### 48.5 相机、打印、加密 PDF

- 拍摄页新增网格线（三分构图）与水平仪（重力传感器计算倾角，±1.5° 变绿）；
- 文档详情「更多 → 打印」：导出 PDF 后通过 `PdfPrintAdapter` 交给系统 `PrintManager`；
- 「更多 → 加密导出 PDF」：输入至少 4 位密码，使用 PDFBox-Android 以 128 位加密写入标准安全字典后分享。

### 48.6 备份、增强调节、OCR 导出

- 首页「更多 → 备份到文件 / 从备份恢复」：zip 内含数据库三件套与全部页面图；恢复前关闭数据库，替换后重启进程；
- 编辑页滤镜行新增「调节」：对比度 0.5~2.0、亮度 -60~80，预览用颜色矩阵叠加、保存时作用于滤镜之后；
- OCR 结果弹窗新增「导出 TXT」（分享文本文件），仍保留复制；
- 新增 `pc-controller/tools/device-snapshot.ps1`：一键保存/恢复设备数据库与页面图，替代手工 base64 流程。

### 48.7 验证状态

- 编译：`:app:assembleDebug` 通过（含 PDFBox-Android 依赖解析）；
- 真机（1200×2670）已验证：
  - Room v3→v4（`deletedAt`）、v4→v5（`tags`）迁移正常，首页、搜索框、标签行显示正确；
  - 搜索：输入 `PDF` 仅命中标题含 PDF 的文档；标签输入 `work` 保存后首页出现 chip，卡片显示标签，点 chip 过滤生效；
  - 单页菜单：左转/右转/复制/重拍/删除均可用；复制后页数 +1 并提示「已复制 1 页」；
  - 软删除：删除后页数减 1，「最近删除」可恢复（追加末尾），再次删除后可「彻底删除」且回收站显示「暂无已删除页面」；
  - 重拍：从页面菜单进入拍摄页，网格线与水平仪图标存在；网格叠层显示三分线，水平线随整机倾角旋转，倾角 >1.5° 时显示白色；
  - 双页拆分：此前失败的书页拆分成功（2 页），提示「已拆分 1 页双页」；
  - 网格/水平仪：网格正常；水平仪倾角公式修正为 `atan2(ax, ay)`，实拍画面中水平线方向与重力投影一致；
  - 打印：进入系统打印界面并显示文档预览；
  - 加密 PDF：分享面板出现，导出文件含 `/Encrypt`（Python latin-1 校验）；
  - 增强调节：弹窗可调对比度/亮度并实时预览，保存流程无报错；
  - 应用内备份：`/sdcard/Download/PocketScan_backup_20261204_2309.zip`（约 7.3MB）含 db 三件套 + 13 个页面；应用内恢复后自动重启，文档与标签完整；
  - 快照脚本：`device-snapshot.ps1` 的 save/restore 已可用（修复见下）。
- 快照脚本数据损坏问题：原实现把 base64 文本通过 PowerShell stdin 管道喂给 `adb shell ... base64 -d`，大数据量下写入会被截断/污染导致 db 损坏。改为先 `adb push` 到 `/data/local/tmp/ps_restore.b64`，`chmod 644` 后用 `run-as ... base64 -d <tmp> > <目标>` 解码，并校验远端 db 大小 ≥4096 字节；实测破坏 db 后恢复 40960 字节，启动后 12 个文档正常显示。
- 未实现/限制：多语言 OCR 仅有中英模型；可搜索 PDF 文本层需要内嵌中文字体，本轮未做；软删除没有自动清理策略，需要手动清空。
