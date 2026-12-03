# PocketScan 架构与 MVP 说明

PocketScan 是个人自用的 Android 文档扫描应用：仅本人使用，不商用、不开源、不对外分发。允许参考并复用扫描全能王（`com.intsig.camscanner`）的代码、资源、UI 与商标，以还原其扫描体验。目标工作流：拍照 → 裁剪矫正 → 增强 → 多页管理 → 导出 PDF。

## 1. 模块拆分

MVP 阶段先采用**单 `app` 模块 + 按 feature 分包**，保证工程轻、能快速跑通；下表中的包边界与后续多模块拆分一一对应，后续可直接迁移。

| 逻辑模块 | 当前包 | 职责 | 后续拆分 |
|---|---|---|---|
| app | `com.example.pocketscan` | Application、Activity、导航、依赖装配 | `:app` |
| core-model | `core/model` | `ScanDocument`、`ScanPage`、`PageFilter` | `:core:model` |
| core-data | `core/data` | Room 实体/DAO、Repository、图片存储、PDF 导出 | `:core:data` |
| core-ui | `core/ui` | Material3 主题、通用 UI 令牌 | `:core:ui` |
| feature-home | `feature/home` | 文档列表、空状态、新建扫描入口 | `:feature:home` |
| feature-capture | `feature/capture` | CameraX 预览、拍照、权限 | `:feature:capture` |
| feature-document | `feature/document` | 文档详情、页面列表、导出/分享 | `:feature:document` |
| feature-editor | `feature/editor` | 四角裁剪、透视矫正、滤镜、保存 | `:feature:editor` |

后续规划：

- `:core:imaging`：把透视变换、边缘检测、滤镜抽成独立图像管线；P1 接入 OpenCV 做自动边缘检测。
- `:feature:ocr`：ML Kit / Tesseract OCR，输出可搜索 PDF。
- `:feature:settings`：默认滤镜、图片质量、导出目录。
- `:feature:cloud`：可选的账号与同步（服务端另建）。

## 2. 数据模型

```
DocumentEntity 1 ─── n PageEntity
  id                 id
  title              documentId
  createdAt          imagePath
  updatedAt          orderIndex
                     filter
```

- 图片文件存放在 `filesDir/pages/`，数据库只存路径，避免把大图塞进 Room。
- 删除文档时级联删除页面记录，并清理对应图片文件。
- `PageFilter` 目前包含：原图、黑白、增强。

## 3. MVP 用户流程

1. 首页：文档列表，空状态提示；右下角“新建扫描”。
2. 拍摄：CameraX 预览，申请相机权限，拍照后创建文档/页面。
3. 编辑：显示照片，四角可拖动；选择滤镜；点击“应用并保存”执行透视矫正与滤镜。
4. 文档详情：页面缩略图列表，可继续添加页面。
5. 导出：把所有页面按顺序写入 A4 PDF，调用系统分享。

## 4. MVP 已实现范围

- [x] Gradle Kotlin DSL 工程骨架、版本目录
- [x] Room 文档/页面数据模型与 Repository
- [x] 首页文档列表与空状态
- [x] CameraX 拍照与相机权限
- [x] 四角拖拽裁剪 + `Matrix.setPolyToPoly` 透视矫正
- [x] 原图 / 黑白 / 增强三种滤镜
- [x] 多页文档详情
- [x] A4 PDF 导出与系统分享

## 5. 后续迭代

**P1（体验完善）**
- OpenCV 自动边缘检测与初始四角建议
- 页面排序、删除、重拍
- 相册导入
- 导出质量/尺寸设置
- 拍照闪光灯、网格线、实时边框提示

**P2（能力扩展）**
- ML Kit OCR、文字选择与复制
- 可搜索 PDF
- 水印、签名、页码
- 批量导出与目录管理
- 可选云同步（自建后端）

## 6. 构建环境

- JDK 17
- Android SDK（compileSdk 35、build-tools）
- Android Studio Ladybug 或更新版本
- Gradle 8.9+（建议直接用 Android Studio 同步）

当前机器上未检测到 Android SDK 与 Gradle，所以工程骨架已生成，但还不能在本机直接 `assembleDebug`。安装 Android Studio / Android SDK 后，用 Android Studio 打开 `scanner-app` 即可同步构建。

## 7. 使用范围声明

- 本项目为**个人自用**，仅本人使用，不商用、不开源、不发布、不对外分发。
- 允许复用扫描全能王的代码、资源、UI 与商标，用于个人本机还原其扫描体验。
- 使用 OpenCV、ML Kit、CameraX 等开源/官方组件时，遵循其各自许可证。
- 若后续有分发、上架、商用或公开托管需求，须先重新评估第三方代码、UI 与商标的授权问题，并替换为自研或授权素材。
