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
