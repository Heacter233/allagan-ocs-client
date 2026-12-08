# 修改清单（相对上游 Axixi2233/moonlight-android @ 261201）

| 文件 | 改动 | 规模 |
|---|---|---|
| `AndroidManifest.xml` | 去掉 `PcView` 的 MAIN 动作；新增 `cn.allagan.ocs.ResolverActivity` 作为唯一入口（MAIN/LAUNCHER） | ~12 行 |
| `app/src/main/java/com/limelight/PcView.java` | `onCreate` 读取 `cn.allagan.ocs.EXTRA_HOST`，把地址转给原生「添加电脑」 | ~8 行 |
| `app/src/main/java/com/limelight/preferences/AddComputerManually.java` | `onServiceConnected` 里预填地址并自动提交 | ~7 行 |
| `app/build.gradle` | `applicationId` → `cn.allagan.ocs`；开启 `buildConfig`；注入 `OCS_ENDPOINT` / `OCS_PUBKEY` | ~6 行 |
| 新增 `cn/allagan/ocs/ResolverActivity.java` | 启动页：用户码输入 → 解析 → 交给原内核；设置入口；上游声明 | 新文件 |
| 新增 `cn/allagan/ocs/ResolverClient.java` | `POST /resolve`，强制 ECDSA P-256 验签、3 秒超时、±5 分钟时效 | 新文件 |
| 新增 `cn/allagan/ocs/Config.java` | 端点优先级：设置 > 构筑者预制 > 无 | 新文件 |

**没有改动的**：串流协议、编解码、输入、音频、配对流程、`moonlight-core` JNI 全部沿用上游。

协议细节见主仓库 `ocs-stream/docs/09-distribution-and-addressing.md`。

## 2026-12-03 修正（v0.1.2）

| 问题 | 根因 | 修法 |
|---|---|---|
| 装完打开仍是原版界面 | ResolverActivity 的 `<intent-filter>` 只有 `LAUNCHER` 没有 `MAIN`；PcView 仍保留 `MAIN/LAUNCHER` | 给 ResolverActivity 补 `android.intent.action.MAIN`；移除 PcView 的 MAIN 与 launcher 分类 |
| 应用名仍显示「月光」 | 未改 label | ResolverActivity 加 `android:label="亚拉戈远程控制终端"` |


## 修改清单补全（2026-12-06 审计）

新增/修改的壳文件（11 个 Java + 1 个 native 库 + 2 处上游 hook）：

| 文件 | 说明 |
|---|---|
| `CardsActivity.java` | 卡片式首页（launcher） |
| `DeviceActivity.java` | 设备中间页（连接方式/探测/连接/配对/会话上报） |
| `ResolverActivity.java` | 用户码解析入口（"添加电脑"） |
| `OcsCard.java` | 卡片持久化与回环地址分配 |
| `OcsSession.java` | 会话上报（开始/结束/60s 续报） |
| `ResolverClient.java` | 地址服务解析与签名校验 |
| `LoopbackProxy.java` | 127.0.0.N 回环端口转发 |
| `Config.java` | 构建期配置读取 |
| `EasyTierNative.java` | JNI 声明 |
| `EasyTierManager.java` | EasyTier 状态封装 |
| `EasyTierVpnService.java` | VpnService 宿主（当前 P2P 走端口转发，未启用 VPN 路线） |
| `libocs_easytier_jni.so` | EasyTier JNI 库（Apache-2.0/MIT 系，见上游 EasyTier 仓库 LICENSE） |
| 上游修改 | `Game.java`（会话上报两处 hook）、`PcView.java`（EXTRA_HOST）、`AddComputerManually.java`（地址预填）、`AndroidManifest.xml`（组件/权限）、`app/build.gradle`（applicationId/BuildConfig） |

## 2026-12-08 · 局域网 mDNS 探测 + 候选竞速（v0.1.50 / 508）

| 文件 | 改动 |
|---|---|
| 新增 `cn/allagan/ocs/LanDiscovery.java` | 用系统 `NsdManager` 查 `_nvstream._tcp`（Moonlight/Sunshine 实际广播的服务类型，另外兼容查 `_moonlight._tcp`），拿到局域网 IP:端口；只回调一次，异常也回空列表 |
| 新增 `cn/allagan/ocs/Reach.java` | 候选地址竞速：局域网候选立刻起探，其余 250ms 后并行，**首个 TCP 47989 连通即采用**；失败区分「拒绝连接（服务没起）」与「超时（网络不通）」 |
| `cn/allagan/ocs/ResolverClient.java` | 解析服务端新增的 `candidates[]`（kind/host/port/priority）；老服务端没有该字段时按 `host/port/method` 兜底 |
| `cn/allagan/ocs/ResolverActivity.java` | 连接流程改为：mDNS 与地址解析并行 → 候选竞速 → 全失败后等 mDNS 结果再竞速一次；失败提示带每次探测的结果 |

设计取舍：mDNS **只在其它地址全失败后才采用**。因为 mDNS 只能证明「这个局域网里有一台串流电脑」，
不能证明它就是用户输入的用户码对应的那台；在酒店/宿舍这类公共 WiFi 上，直接连陌生机器会连到别人的电脑。
