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
| 配置 | 文字（默认当天日期）、九宫格位置、透明度 10%~100%、字号 2%~12% 页宽、黑/灰/红/蓝、是否平铺 |
| 合成 | `WatermarkStamper.stamp` 复制 ARGB 页面后绘制；平铺按"文字宽度 + 2 倍字号"横向、4 倍字号纵向重复 |
| 顺序 | 先水印、后签名，再写库；保存后清除水印配置 |

- 代码：[WatermarkDialog.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/feature/editor/WatermarkDialog.kt)、[WatermarkStamper.kt](file:///d:/work/projects/CamScanner/scanner-app/app/src/main/java/com/example/pocketscan/core/watermark/WatermarkStamper.kt)；
- 真机验证：1200×1600 白页使用默认配置（居中、35% 不透明、5% 字号）保存后，页面中心区域深色像素 1.04%、整页 0.25%，肉眼仅见中部日期文字；页面尺寸不变；
- 局限：位置只有九宫格、不支持旋转/拖动；水印只在保存时合成，不单独存档；由于 PDF/长图都基于页面图片，导出会自然带上水印；
- 已知问题（本轮发现、未修）：空白页选择"去阴影"滤镜保存会在页面右侧产生一条黑色弧带，属于既有 DESHADOW 实现的问题，与水印无关。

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

## 34. 逆向覆盖范围小结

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
| 白板 / 书写垫 | 书写垫背景替换依赖 native；PocketScan 已实现白板滤镜 | 19 |
| OCR | 接口与架构完整，模型不可复用 | 11 |
| PDF 导出 / 文本层 | 完整（API 层），业务调用在 Flutter 侧 | 12 |
| PDF 导入 / 读取 | API 完整但需授权 key；PocketScan 已用 PdfRenderer 实现导入 | 20 |
| 签名 / 水印 | 水印链路完整；PocketScan 已实现手写签名与文字水印 | 21 |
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
