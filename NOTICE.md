# NOTICE · 版权与许可

本仓库是 **Moonlight for Android** 的修改版（fork），用于「亚拉戈远程控制终端 / Allagan-ocs-stream」项目。

## 上游

| 项目 | 地址 | 许可 | 版权 |
|---|---|---|---|
| Moonlight for Android（阿西西 fork） | https://github.com/Axixi2233/moonlight-android （tag `261201`） | GPL-3.0 | © Moonlight Stream Project / Axixi2233 contributors |
| Moonlight for Android（原版） | https://github.com/moonlight-stream/moonlight-android | GPL-3.0 | © Moonlight Stream Project |
| moonlight-common-c | https://github.com/moonlight-stream/moonlight-common-c | GPL-3.0 | © Moonlight Stream Project |

## 本仓库的修改

在 **登录/连接入口界面**、**地址解析**之外，另新增了以下改动（串流协议与内核未改动）：

- OCS 解析壳：`ResolverActivity` / `DeviceActivity` / `CardsActivity`（自动登录、中继解析、设备页）
- **FF14 混合按键布局**：`Ff14OverlayView`、`assets/config/config_ff14.txt`（键盘摇杆 + 功能键 + 小键盘映射）
- **在线更新**：`AppUpdater`（签名清单校验 + 整包下载 + 系统安装器）
- **局域网 mDNS 探测 + 候选竞速**：`LanDiscovery`（NsdManager 查 `_nvstream._tcp`）、`Reach`（LAN 先探、其余 250ms 后并行的 TCP 竞速），`ResolverClient` 解析服务端 `candidates[]`
- 魔法阵连接按钮：`MagicCircleView`
- 换 `applicationId` 为 `cn.allagan.ocs`、使用自有签名

当前版本：**0.1.50（versionCode 508）**

修改部分同样以 **GPL-3.0** 发布，版权归 Allagan-ocs-stream 贡献者。

## 分发义务

任何人分发本项目的 APK 时，必须：

1. 同时提供完整对应源码（本仓库 + 上游 `261201`）；
2. 保留本 NOTICE、`LICENSE.txt` 与上游版权声明；
3. 在应用内可见位置展示上游来源与许可（`ResolverActivity` 底部已内置）；
4. 公布签名证书指纹。

## 联系方式

项目主仓库：https://github.com/Heacter233/ocs-stream

## 随包分发的第三方二进制

- `libocs_easytier_jni.so`（arm64-v8a）：由本仓库 `ocs-stream/src/Ocs.EasyTierJni` 基于 EasyTier v2.6.4 构建，许可遵循上游 [EasyTier](https://github.com/EasyTier/EasyTier) 的 LICENSE；对应源码见该仓库与 `ocs-stream` 的 JNI crate。
- `libtailcat.so`：BSD-3-Clause，版权 Tailscale Inc，许可见 `assets/licenses/Tailcat/LICENSE`。
