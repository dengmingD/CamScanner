# 国内镜像源配置记录

本机所有包管理器已切换至国内镜像，境外访问基本消除。以下配置均已实测验证。

## 1. 配置总览

| 类别 | 镜像源 | 配置文件 | 状态 |
|---|---|---|---|
| Python / pip | 阿里云 | `C:\Users\51325\pip\pip.ini` | 已有 |
| npm | npmmirror | `C:\Users\51325\.npmrc` | 已有 |
| Maven | 阿里云 central + google | `C:\Users\51325\.m2\settings.xml` | 本次新建 |
| Gradle | 阿里云 | `scanner-app\settings.gradle.kts` | 已有（项目级） |
| Docker | DaoCloud / 轩辕 / 1ms / rat / 1panel | `C:\Users\51325\.docker\daemon.json` | 本次更新 |

## 2. 关键镜像地址

### Python（pip）
```
https://mirrors.aliyun.com/pypi/simple/
```

### npm
```
https://registry.npmmirror.com
```

### Maven / Gradle
```
https://maven.aliyun.com/repository/central
https://maven.aliyun.com/repository/google
https://maven.aliyun.com/repository/public
https://maven.aliyun.com/repository/gradle-plugin
```

### Docker Hub
```
https://docker.m.daocloud.io
https://docker.xuanyuan.me
https://docker.1ms.run
https://hub.rat.dev
https://docker.1panel.live
```

## 3. 配置内容

### `%USERPROFILE%\.m2\settings.xml`

mirror 按顺序匹配：`central` → 阿里云 central，`gradle-plugin` → 阿里云 gradle-plugin；profile 中额外声明阿里云 google 仓库。

注意：**不能** 再写一条 `mirrorOf=*` 的兜底 mirror。实测它会连带覆盖 `google` 仓库，导致 `com.android.tools.smali`、`r8`、`bundletool` 等 Google Maven 制品解析失败。

### `%USERPROFILE%\.docker\daemon.json`

```json
{
  "builder": { "gc": { "defaultKeepStorage": "20GB", "enabled": true } },
  "experimental": false,
  "registry-mirrors": [
    "https://docker.m.daocloud.io",
    "https://docker.xuanyuan.me",
    "https://docker.1ms.run",
    "https://hub.rat.dev",
    "https://docker.1panel.live"
  ]
}
```

修改后需重启 Docker Desktop 生效。

## 4. 实测结果

| 项目 | 测试方式 | 结果 |
|---|---|---|
| pip | `pip download six` | 2.4s |
| npm | `npm view react version` | 8.0s |
| Maven | 下载 jadx-cli 全依赖（108 个 jar） | 通过，单包峰值 910KB/s |
| Maven 单包 | junit-4.13.2.jar（384KB） | 阿里云 760KB/s / 腾讯 702KB/s / 华为 623KB/s |
| Docker | `docker pull alpine:3.20` | 28.3s，成功 |

### Docker 镜像站探测（`/v2/` 探测）

| 地址 | 响应 | 结论 |
|---|---|---|
| docker.m.daocloud.io | 401 | 可用 |
| docker.xuanyuan.me | 401 | 可用 |
| docker.1ms.run | 401 | 可用 |
| hub.rat.dev | 302 | 可用 |
| docker.1panel.live | 200 | 可用 |
| dockerpull.org | 超时 | 不可用 |
| dockerproxy.net | 超时 | 不可用 |
| dockermirrors.ustc.edu.cn | 立即失败 | 已停服 |

401 是 registry 未带 token 的正常响应，表示服务在线。

### 已失效的 GitHub 加速通道

`ghfast.top`、`gh-proxy.com`、`ghproxy.net`、`gitdl.cn` 实测均超时或仅 30KB/s，无法下载 GitHub Release 资产。需要 GitHub 上的制品时，优先找该项目的 Maven Central / npm / PyPI 发布版本，用国内镜像获取。

## 5. 复现步骤

```powershell
# 1. pip
python -m pip config set global.index-url https://mirrors.aliyun.com/pypi/simple/
python -m pip config set global.trusted-host mirrors.aliyun.com

# 2. npm
npm config set registry https://registry.npmmirror.com

# 3. Maven：写入 %USERPROFILE%\.m2\settings.xml（内容见第 3 节）

# 4. Docker：写入 %USERPROFILE%\.docker\daemon.json（内容见第 3 节），重启 Docker Desktop

# 5. 验证
python -m pip download --no-deps six -d .\tmp
npm view react version
mvn -B dependency:get "-Dartifact=io.github.skylot:jadx-cli:1.5.1" "-Dtransitive=true"
docker pull alpine:3.20
```

PowerShell 传 `-D` 参数给 Maven 时必须加引号，否则 `io.github` 会被解析成 `.github`。
