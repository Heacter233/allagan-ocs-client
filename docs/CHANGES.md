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
