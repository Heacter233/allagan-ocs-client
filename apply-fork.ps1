# 把解析壳打到上游 Moonlight（幂等）
#
#   在 PowerShell 中执行本脚本 -Source E:\Dev\_fork\moonlight `
#        -Endpoint http://8.137.207.199:8787/resolve `
#        -PublicKey "<服务器 ECDSA P-256 公钥 base64>" `
#        -TcpMap "47984=47984,47989=47989,48010=48010" `
#        -UdpMap "47998=47998,47999=47999,48000=48000"
#
# ⚠️ 本文件有两个副本，改动必须**同时**同步（否则两套构建产物会分叉）：
#      E:\Dev\ocs-stream\packaging\client-fork\apply-fork.ps1   （打包/安装器侧，权威）
#      E:\Dev\allagan-ocs-client\apply-fork.ps1                  （客户端仓库侧，给外部用户）
#    代码文件同理：packaging\client-fork\files\ 必须与 allagan-ocs-client\files\ 一致。
#
# 说明：
#   - 兼容 Windows PowerShell 5.1 与 pwsh 7；所有写文件都是 UTF-8 **无 BOM**（BOM 会让 javac/aapt 失败）
#   - 幂等：重复执行不会重复插入；不带 -Endpoint/-PublicKey/-TcpMap/-UdpMap 重跑时**保留** local.properties 里已有的 OCS_*
#   - 首屏结构：CardsActivity 是 launcher；ResolverActivity 只是「添加电脑」子页；
#     OcsDebugActivity 必须存在（从 CardsActivity 连点标题 7 次进入），否则 DEBUG 面板进不去
#   - 会话上报（Game.java）依赖上游版本的具体位置，脚本只做“缺失告警”，需人工确认（见文末）
#   - 构建产物的 native 库从 `packaging/client-fork/jniLibs/arm64-v8a` 拷贝；该目录不存在时会告警
#
# 用法：全量重打（推荐 -DryRun 先看一遍）

[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$Source,
    [string]$Endpoint = "",
    [string]$PublicKey = "",
    [string]$TcpMap = "",
    [string]$UdpMap = "",
    [string]$Version = "",
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$pkg = Join-Path $Source 'app\src\main\java\cn\allagan\ocs'
$utf8 = New-Object System.Text.UTF8Encoding($false)

function Write-Text([string]$path, [string]$text) {
    [System.IO.File]::WriteAllText($path, $text, $utf8)
}

function Edit-File([string]$path, [string]$from, [string]$to, [string]$label) {
    if (-not (Test-Path $path)) { throw "[$label] 文件不存在：$path" }
    $text = [System.IO.File]::ReadAllText($path)
    if ($to -ne "" -and $text.Contains($to)) { Write-Host "[跳过] $label（已应用）"; return }
    if ($to -eq "" -and -not $text.Contains($from)) { Write-Host "[跳过] $label（已应用）"; return }
    if (-not $text.Contains($from)) { throw "[$label] 找不到锚点，可能上游结构变了" }
    if ($DryRun) { Write-Host "[预演] $label"; return }
    Write-Text $path $text.Replace($from, $to)
    Write-Host "[完成] $label"
}

if (-not (Test-Path (Join-Path $Source 'app\build.gradle'))) { throw "不像上游仓库：$Source" }

# 1) 拷贝壳代码
if ($DryRun) {
    Write-Host "[预演] 复制 cn.allagan.ocs"
} else {
    New-Item -ItemType Directory -Force -Path $pkg | Out-Null
    Copy-Item (Join-Path $here 'files\cn\allagan\ocs\*.java') $pkg -Force
    Write-Host "[完成] 复制 cn.allagan.ocs"
}

# 1b) 必须存在的壳文件（少一个就说明 files\ 目录不同步）
foreach ($required in @('OcsDebug.java', 'OcsDebugActivity.java', 'OcsSession.java', 'LoopbackProxy.java')) {
    if (-not (Test-Path (Join-Path $here "files\cn\allagan\ocs\$required"))) {
        throw "files\cn\allagan\ocs\$required 缺失：packaging 侧的 files 目录没同步（以 allagan-ocs-client\files 为准）"
    }
}

# 1c) native 库（EasyTier JNI）
$jniSrc = Join-Path $here 'jniLibs\arm64-v8a'
$jniDst = Join-Path $Source 'app\src\main\jniLibs\arm64-v8a'
if (Test-Path $jniSrc) {
    if (-not $DryRun) {
        New-Item -ItemType Directory -Force -Path $jniDst | Out-Null
        Copy-Item (Join-Path $jniSrc '*.so') $jniDst -Force
        Write-Host "[完成] 复制 jniLibs"
    }
} elseif (Test-Path (Join-Path $jniDst "libocs_easytier_jni.so")) {
    Write-Host "[跳过] jniLibs：目标里已有 libocs_easytier_jni.so"
} else {
    Write-Warning "未找到 $jniSrc，且目标 fork 里也没有 libocs_easytier_jni.so；P2P 会降级。用 tools/build-jni-android.ps1 生成后放到 packaging/client-fork/jniLibs/arm64-v8a"
}

# 2) Manifest
$manifest = Join-Path $Source 'app\src\main\AndroidManifest.xml'
$mtext = [System.IO.File]::ReadAllText($manifest)

# 2a) 权限
if (-not $mtext.Contains('android.permission.FOREGROUND_SERVICE')) {
    $perm = @'
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_SYSTEM_EXEMPTED" />

'@
    $anchor = '    <application'
    if (-not $mtext.Contains($anchor)) { throw "[Manifest] 找不到 <application>" }
    $mtext = $mtext.Replace($anchor, $perm + $anchor)
    Write-Host "[完成] Manifest: 前台服务权限"
}

# 2b) 去掉 PcView 的 MAIN（保留其它 activity 的 launcher）
$beforeMain = $mtext
$mtext = [regex]::Replace($mtext, '(?s)(<activity\b[^>]*\.PcView[^>]*>)(.*?)(</activity>)', {
    param($m)
    $inner = $m.Groups[2].Value -replace '\s*<action android:name="android\.intent\.action\.MAIN"\s*/>', ''
    $m.Groups[1].Value + $inner + $m.Groups[3].Value
})
if ($mtext -ne $beforeMain) { Write-Host "[完成] Manifest: PcView 去掉 MAIN" } else { Write-Host "[跳过] Manifest: PcView 本来就没有 MAIN" }

# 2c) 注册壳组件（已存在则跳过）
$components = @'
    <activity
        android:name="cn.allagan.ocs.ResolverActivity"
        android:exported="false"
        android:label="添加电脑"
        android:windowSoftInputMode="stateVisible" />

    <activity
        android:name="cn.allagan.ocs.DeviceActivity"
        android:exported="false"
        android:label="设备" />

    <activity
        android:name="cn.allagan.ocs.CardsActivity"
        android:exported="true"
        android:label="亚拉戈远程控制终端">
        <intent-filter>
            <action android:name="android.intent.action.MAIN" />
            <category android:name="android.intent.category.LAUNCHER" />
        </intent-filter>
    </activity>

    <activity
        android:name="cn.allagan.ocs.OcsDebugActivity"
        android:exported="false"
        android:label="DEBUG" />

    <service
        android:name="cn.allagan.ocs.EasyTierVpnService"
        android:exported="true"
        android:permission="android.permission.BIND_VPN_SERVICE"
        android:foregroundServiceType="systemExempted">
        <intent-filter>
            <action android:name="android.net.VpnService" />
        </intent-filter>
    </service>

'@
if (-not $mtext.Contains('cn.allagan.ocs.CardsActivity')) {
    $mtext = $mtext.Replace('    </application>', $components + '    </application>')
    Write-Host "[完成] Manifest: 注册壳组件"
} else {
    Write-Host "[跳过] Manifest: 壳组件已存在"
}

# 2d) 老 fork 补丁：DEBUG 面板单独缺失时补上（组件块已包含时这里会跳过）
if (-not $mtext.Contains('cn.allagan.ocs.OcsDebugActivity')) {
    $debugAct = @'
    <activity
        android:name="cn.allagan.ocs.OcsDebugActivity"
        android:exported="false"
        android:label="DEBUG" />

'@
    $mtext = $mtext.Replace('    </application>', $debugAct + '    </application>')
    Write-Host "[完成] Manifest: 补注册 OcsDebugActivity"
}

if (-not $DryRun) { Write-Text $manifest $mtext }

# 3) PcView：把解析来的地址转给「添加电脑」
$pcview = Join-Path $Source 'app\src\main\java\com\limelight\PcView.java'
if ([System.IO.File]::ReadAllText($pcview).Contains('ocsHost')) {
    Write-Host "[跳过] PcView: 已接入（不同版本的注释文字都算）"
} else {
Edit-File $pcview '        super.onCreate(savedInstanceState);' @'
        super.onCreate(savedInstanceState);

        // 亚拉戈解析壳：带上地址直达「添加电脑」
        String ocsHost = getIntent().getStringExtra("cn.allagan.ocs.EXTRA_HOST");
        if (ocsHost != null && !ocsHost.isEmpty()) {
            android.content.Intent add = new android.content.Intent(this, com.limelight.preferences.AddComputerManually.class);
            add.putExtra("cn.allagan.ocs.EXTRA_HOST", ocsHost);
            startActivity(add);
        }
'@ 'PcView: 读取 EXTRA_HOST'
}

# 4) AddComputerManually：地址预填（是否自动提交由上游/现状决定，脚本只保证预填）
$add = Join-Path $Source 'app\src\main\java\com\limelight\preferences\AddComputerManually.java'
if ([System.IO.File]::ReadAllText($add).Contains('ocsHost')) {
    Write-Host "[跳过] AddComputerManually: 已接入（预填 / 预填+提交都算）"
} else {
Edit-File $add '            findViewById(R.id.scanPairingQr).setEnabled(true);' @'
            findViewById(R.id.scanPairingQr).setEnabled(true);

            // 亚拉戈解析壳：地址由外面传进来，预填但由用户确认
            String ocsHost = getIntent().getStringExtra("cn.allagan.ocs.EXTRA_HOST");
            if (ocsHost != null && !ocsHost.isEmpty() && hostText != null) {
                hostText.setText(ocsHost);
            }
'@ 'AddComputerManually: 预填地址'
}

# 5) build.gradle：applicationId + BuildConfig
$gradle = Join-Path $Source 'app\build.gradle'
Edit-File $gradle 'applicationId "com.limelight"' 'applicationId "cn.allagan.ocs"' 'build.gradle: applicationId'
Edit-File $gradle '        minSdk 21' @'
        def localProps = new Properties()
        def localPropsFile = rootProject.file('local.properties')
        if (localPropsFile.exists()) { localPropsFile.withInputStream { localProps.load(it) } }
        def ocsEndpoint = localProps.getProperty('OCS_ENDPOINT') ?: project.findProperty('OCS_ENDPOINT') ?: ''
        def ocsPubkey = localProps.getProperty('OCS_PUBKEY') ?: project.findProperty('OCS_PUBKEY') ?: ''
        def ocsTcpMap = localProps.getProperty('OCS_TCP_MAP') ?: project.findProperty('OCS_TCP_MAP') ?: ''
        def ocsUdpMap = localProps.getProperty('OCS_UDP_MAP') ?: project.findProperty('OCS_UDP_MAP') ?: ''
        buildConfigField "String", "OCS_ENDPOINT", "\"${ocsEndpoint}\""
        buildConfigField "String", "OCS_PUBKEY", "\"${ocsPubkey}\""
        buildConfigField "String", "OCS_TCP_MAP", "\"${ocsTcpMap}\""
        buildConfigField "String", "OCS_UDP_MAP", "\"${ocsUdpMap}\""

        minSdk 21
'@ 'build.gradle: 注入 OCS_* 字段'

# 5c) 版本号：传了 -Version 就写进 versionName（不传则保持原值，避免版本回退）
if ($Version) {
    $gtext = [System.IO.File]::ReadAllText($gradle)
    $m = [regex]::Match($gtext, 'versionName\s+"([^"]+)"')
    if (-not $m.Success) { Write-Warning 'build.gradle 里找不到 versionName，跳过版本号写入' }
    elseif ($m.Groups[1].Value -eq $Version) { Write-Host "[跳过] build.gradle: versionName 已是 $Version" }
    elseif ($DryRun) { Write-Host "[预演] build.gradle: versionName -> $Version" }
    else {
        $gtext = $gtext.Remove($m.Groups[1].Index, $m.Groups[1].Length).Insert($m.Groups[1].Index, $Version)
        Write-Text $gradle $gtext
        Write-Host "[完成] build.gradle: versionName -> $Version"
    }
}

# 6) local.properties：不带参数重跑时保留已有 OCS_*（原来会被清空）
$local = Join-Path $Source 'local.properties'
if (-not $DryRun) {
    $lines = @()
    if (Test-Path $local) { $lines = @(Get-Content $local) }
    $keep = @($lines | Where-Object { $_ -match '^OCS_' })
    $rest = @($lines | Where-Object { $_ -notmatch '^OCS_' })

    $new = @()
    if ($Endpoint)  { $new += "OCS_ENDPOINT=$Endpoint" }  else { $new += @($keep | Where-Object { $_ -match '^OCS_ENDPOINT=' }) }
    if ($PublicKey) { $new += "OCS_PUBKEY=$PublicKey" } else { $new += @($keep | Where-Object { $_ -match '^OCS_PUBKEY=' }) }
    if ($TcpMap)    { $new += "OCS_TCP_MAP=$TcpMap" }   else { $new += @($keep | Where-Object { $_ -match '^OCS_TCP_MAP=' }) }
    if ($UdpMap)    { $new += "OCS_UDP_MAP=$UdpMap" }   else { $new += @($keep | Where-Object { $_ -match '^OCS_UDP_MAP=' }) }

    if ($new.Count -lt 4) {
        Write-Warning "local.properties 只保留到 $($new.Count)/4 个 OCS_* 字段；缺的字段会导致 App 内没有端点/公钥/端口表"
    }
    Write-Text $local (($rest + $new) -join "`r`n")
    Write-Host "[完成] local.properties（未传参的字段已保留原值）"
}

# 7) 会话上报：告警而不是静默跳过
$game = Join-Path $Source 'app\src\main\java\com\limelight\Game.java'
if ((Test-Path $game) -and -not ([System.IO.File]::ReadAllText($game).Contains('cn.allagan.ocs.OcsSession'))) {
    Write-Warning 'Game.java 未接入 OcsSession（会话上报不会生效）。该补丁依赖上游行号，需按 docs/10-client-fork.md 手工确认。'
}

# 8) 结构自检：launcher 必须是 CardsActivity，ResolverActivity 不能带 MAIN
$final = [System.IO.File]::ReadAllText($manifest)
if ($final -match '(?s)<activity[^>]*cn\.allagan\.ocs\.ResolverActivity[^>]*>(.*?)</activity>') {
    if ($Matches[1] -match 'android\.intent\.action\.MAIN') {
        Write-Warning 'Manifest 里 ResolverActivity 还带 MAIN/LAUNCHER：首屏会被解析页挡住，请删掉那段 intent-filter'
    }
}
if ($final -notmatch '(?s)<activity[^>]*cn\.allagan\.ocs\.CardsActivity.*?android\.intent\.action\.MAIN') {
    Write-Warning 'Manifest 里 CardsActivity 没有 MAIN：桌面上会没有图标/首屏不是卡片页'
}

Write-Host ""
Write-Host "下一步：按 docs/10-client-fork.md 运行 gradle assembleNonRootDebug（或 assembleNonRootRelease + 自有签名）"
