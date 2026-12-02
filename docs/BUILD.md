# 构建与签名

## 前置

| 项 | 版本 |
|---|---|
| JDK | 17（`JAVA_HOME` 指向它） |
| Android SDK | platform 34/35，`ANDROID_HOME` 可用 |
| Gradle | 用上游自带的 `gradlew`（8.7），首次会下载依赖 |

## 一条命令出 debug 包

```powershell
git clone https://github.com/Axixi2233/moonlight-android.git upstream
cd upstream
git checkout 261201
git submodule update --init --depth 1

# 打补丁（幂等，重复执行会跳过）
powershell -ExecutionPolicy Bypass -File ..\apply-fork.ps1 -Source . `
  -Endpoint "https://api.<你的域名>/resolve" `
  -PublicKey "<服务器 ECDSA P-256 公钥 base64>"

.\gradlew.bat assembleNonRootDebug
# 产物：app/build/outputs/apk/nonRoot/debug/*.apk
```

## Release 签名

1. 生成自己的 keystore（**不要提交到仓库**）：

   ```bash
   keytool -genkeypair -v -keystore allagan.jks -alias allagan -keyalg RSA -keysize 2048 -validity 10000
   ```

2. `local.properties`（不进版本库）里写端点与公钥：

   ```properties
   OCS_ENDPOINT=https://api.example.com/resolve
   OCS_PUBKEY=<base64>
   ```

3. 在 `app/build.gradle` 加 `signingConfigs`（或直接用 Android Studio 的签名向导），然后：

   ```bash
   gradlew.bat assembleNonRootRelease
   ```

## 发布要求（GPL-3.0 合规）

- 每个 release 必须同时可获取**完整对应源码**：上游 `Axixi2233/moonlight-android@261201` + 本仓库的 `apply-fork.ps1` 与 `files/`；
- APK 内保留本仓库 NOTICE 与上游版权声明；
- 公布签名证书指纹（`keytool -list -v -keystore allagan.jks` 的 SHA-256）。
