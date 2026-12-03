# 把解析壳打上游（幂等）
#
#   .\apply-fork.ps1 -Source E:\Dev\_fork\moonlight `
#                    -Endpoint https://api.example.com/resolve `
#                    -PublicKey "<服务器 ECDSA P-256 公钥 base64>"
#
# 做四件事：拷新包、给 3 个上游文件打 2 行补丁、改 applicationId/注入 BuildConfig、写 local.properties。
# 不碰协议层与串流层（见 docs/10）。

[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$Source,
    [string]$Endpoint = "",
    [string]$PublicKey = ""
    [string]$TcpMap = "",
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$pkg = Join-Path $Source 'app\src\main\java\cn\allagan\ocs'

if (-not (Test-Path (Join-Path $Source 'app\build.gradle'))) { throw "不像上游仓库：$Source" }

function Edit-File([string]$path, [string]$from, [string]$to, [string]$label) {
    $text = Get-Content $path -Raw
    $applied = if ($to -eq "") { -not $text.Contains($from) } else { $text.Contains($to) }
    if ($applied) { Write-Host "[跳过] $label（已应用）"; return }
    if (-not $text.Contains($from)) { throw "[$label] 找不到锚点，可能上游结构变了：$from" }
    if ($DryRun) { Write-Host "[预演] $label"; return }
    Set-Content -Path $path -Value $text.Replace($from, $to) -Encoding UTF8
    Write-Host "[完成] $label"
}

# 1) 新包
if ($DryRun) { Write-Host "[预演] 复制 cn.allagan.ocs" } else {
    New-Item -ItemType Directory -Force -Path $pkg | Out-Null
    Copy-Item (Join-Path $here 'files\cn\allagan\ocs\*.java') $pkg -Force
    Write-Host "[完成] 复制 cn.allagan.ocs"
}

# 2) Manifest：PcView 取消桌面入口 + 注册 ResolverActivity
$manifest = Join-Path $Source 'app\src\main\AndroidManifest.xml'
$mainAction = '            <action android:name="android.intent.action.MAIN" />'
Edit-File $manifest $mainAction '' 'Manifest: PcView 去掉 MAIN'
$resolver = @'
        <activity
            android:name="cn.allagan.ocs.ResolverActivity"
            android:exported="true"
            android:label="亚拉戈远程控制终端"
            android:windowSoftInputMode="stateVisible">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>

'@
Edit-File $manifest '    </application>' ($resolver + '    </application>') 'Manifest: 注册 ResolverActivity'

# 3) PcView：把解析来的地址转给它
$pcview = Join-Path $Source 'app\src\main\java\com\limelight\PcView.java'
Edit-File $pcview '        super.onCreate(savedInstanceState);' @'
        super.onCreate(savedInstanceState);

        // 亚拉戈解析壳：直接带上地址进原生的「添加电脑」
        String ocsHost = getIntent().getStringExtra("cn.allagan.ocs.EXTRA_HOST");
        if (ocsHost != null && !ocsHost.isEmpty()) {
            android.content.Intent add = new android.content.Intent(this, com.limelight.preferences.AddComputerManually.class);
            add.putExtra("cn.allagan.ocs.EXTRA_HOST", ocsHost);
            startActivity(add);
        }
'@ 'PcView: 读取 EXTRA_HOST'

# 4) AddComputerManually：预填 + 自动提交
$add = Join-Path $Source 'app\src\main\java\com\limelight\preferences\AddComputerManually.java'
Edit-File $add '            findViewById(R.id.scanPairingQr).setEnabled(true);' @'
            findViewById(R.id.scanPairingQr).setEnabled(true);

            // 亚拉戈解析壳：地址由外面传进来，直接填好并提交
            String ocsHost = getIntent().getStringExtra("cn.allagan.ocs.EXTRA_HOST");
            if (ocsHost != null && !ocsHost.isEmpty() && hostText != null) {
                hostText.setText(ocsHost);
                handleDoneEvent();
            }
'@ 'AddComputerManually: 预填并提交'

# 5) build.gradle：applicationId + BuildConfig 注入
$gradle = Join-Path $Source 'app\build.gradle'
Edit-File $gradle 'applicationId "com.limelight"' 'applicationId "cn.allagan.ocs"' 'build.gradle: applicationId -> cn.allagan.ocs'
Edit-File $gradle '        minSdk 21' @'
        def localProps = new Properties()
        def localPropsFile = rootProject.file('local.properties')
        if (localPropsFile.exists()) { localPropsFile.withInputStream { localProps.load(it) } }
        def ocsEndpoint = localProps.getProperty('OCS_ENDPOINT') ?: project.findProperty('OCS_ENDPOINT') ?: ''
        def ocsPubkey = localProps.getProperty('OCS_PUBKEY') ?: project.findProperty('OCS_PUBKEY') ?: ''
        def ocsTcpMap = localProps.getProperty('OCS_TCP_MAP') ?: project.findProperty('OCS_TCP_MAP') ?: ''
        buildConfigField "String", "OCS_ENDPOINT", "\"${ocsEndpoint}\""
        buildConfigField "String", "OCS_PUBKEY", "\"${ocsPubkey}\"
        buildConfigField "String", "OCS_TCP_MAP", "\"${ocsTcpMap}\""

        minSdk 21
'@ 'build.gradle: 注入 OCS_ENDPOINT / OCS_PUBKEY'

# 6) local.properties（不进版本库）
$local = Join-Path $Source 'local.properties'
if (-not $DryRun) {
    $lines = @()
    if (Test-Path $local) { $lines = Get-Content $local | Where-Object { $_ -notmatch '^OCS_' } }
    if ($Endpoint) { $lines += "OCS_ENDPOINT=$Endpoint" }
    if ($PublicKey) { $lines += "OCS_PUBKEY=$PublicKey" }
if ($TcpMap) { $lines += "OCS_TCP_MAP=$TcpMap" }
    Set-Content -Path $local -Value $lines -Encoding UTF8
    Write-Host "[完成] local.properties"
}

Write-Host "`n下一步：./gradlew assembleNonRootDebug（或 assembleNonRootRelease + 自有签名）"




