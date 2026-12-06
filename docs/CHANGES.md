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
