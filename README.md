# Allagan-ocs-client · 亚拉戈远程控制终端（Android 客户端）

Moonlight for Android 的修改版：**只接管登录界面**，把「填地址 + 配对 PIN + 英文界面」换成「输入 8 位用户码 → 自动解析地址 → 连接」。

串流本身完全由上游内核完成（协议、编解码、输入、音频一行未改）。

## 它做了什么

1. 启动页输入用户码（PC 上「设置 → 用户码」显示的 8 位）；
2. 向地址服务 `POST /resolve` 换取 `host:port`，**强制 ECDSA P-256 验签**；
3. 把地址交给原生「添加电脑」，后续配对/串流沿用 Moonlight 原流程；
4. 提供「手动添加主机」兜底入口（解析不可用时仍可用）。

地址服务的实现见主仓库 `ocs-stream/server/`。

## 当前状态

| 项 | 状态 |
|---|---|
| 启动入口 | ✅ `cn.allagan.ocs.ResolverActivity`（用户码页） |
| 解析链路 | ✅ 真机验证：`REV939TH` → `240e:34c:1922:22d1::570:47989` |
| 最新测试包 | v0.1.2-debug（19 MB） |
| 待办 | 首次配对 PIN 自动下发（DEC-26）、图标/主题美化 |

## 构建

见 [`docs/BUILD.md`](docs/BUILD.md)。核心步骤：

```powershell
git clone https://github.com/Axixi2233/moonlight-android.git upstream
cd upstream
git checkout 261201
git submodule update --init --depth 1
powershell -File <本仓库>\apply-fork.ps1 -Source . -Endpoint "https://api.example.com/resolve" -PublicKey "<base64>"
gradlew.bat assembleNonRootDebug
```

## 许可

**GPL-3.0**。完整许可见 [`LICENSE.txt`](LICENSE.txt)，上游声明与分发义务见 [`NOTICE.md`](NOTICE.md)，修改清单见 [`docs/CHANGES.md`](docs/CHANGES.md)。

> 本仓库不包含上游源码本体：按 `docs/BUILD.md` 的步骤从上游 `261201` 拉取后打补丁，可**复现**分发的 APK（除签名外）。

