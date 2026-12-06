# -*- coding: utf-8 -*-
<#
.SYNOPSIS
    构建「自动连点器」Release APK，并把产物复制到 dist\自动连点器-v1.4.0.apk。

.DESCRIPTION
    1) 定位 JDK 17（默认使用 Eclipse Adoptium jdk-17.0.21.9-hotspot）；
    2) 在项目根目录执行 gradlew.bat :app:assembleRelease --console=plain；
    3) 把 app\build\outputs\apk\release\app-release.apk 复制为
       dist\自动连点器-v1.4.0.apk。

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File tools\build-apk.ps1

.NOTES
    需要 JDK 17、Android SDK Platform 36 + Build-Tools 36.0.0，
    且 local.properties 中的 sdk.dir 指向 SDK 目录。
#>

chcp 65001 > $null
$ErrorActionPreference = 'Stop'

$ProjectRoot  = Split-Path -Parent $PSScriptRoot
$Gradlew      = Join-Path $ProjectRoot 'gradlew.bat'
$ReleaseApk   = Join-Path $ProjectRoot 'app\build\outputs\apk\release\app-release.apk'
$DebugApk     = Join-Path $ProjectRoot 'app\build\outputs\apk\debug\app-debug.apk'
$DistDir      = Join-Path $ProjectRoot 'dist'
$DistApk      = Join-Path $DistDir '自动连点器-v1.4.0.apk'
$DefaultJdk   = 'C:\Program Files\Eclipse Adoptium\jdk-17.0.21.9-hotspot'

function Find-JdkHome {
    if ($env:JAVA_HOME) {
        $java = Join-Path $env:JAVA_HOME 'bin\java.exe'
        if (Test-Path -LiteralPath $java -PathType Leaf) { return $env:JAVA_HOME }
    }
    if (Test-Path -LiteralPath (Join-Path $DefaultJdk 'bin\java.exe') -PathType Leaf) {
        return $DefaultJdk
    }
    $roots = @()
    $adoptium = 'C:\Program Files\Eclipse Adoptium'
    if (Test-Path -LiteralPath $adoptium -PathType Container) {
        $dirs = Get-ChildItem -LiteralPath $adoptium -Directory -ErrorAction SilentlyContinue
        foreach ($dir in $dirs) {
            if ($dir.Name -like 'jdk-17*') { $roots += $dir.FullName }
        }
    }
    foreach ($root in $roots) {
        if (Test-Path -LiteralPath (Join-Path $root 'bin\java.exe') -PathType Leaf) { return $root }
    }
    return $null
}

Write-Host ''
Write-Host '================================================' -ForegroundColor Cyan
Write-Host ' 自动连点器 - 构建 Release APK' -ForegroundColor Cyan
Write-Host '================================================' -ForegroundColor Cyan
Write-Host ('项目根目录 : {0}' -f $ProjectRoot)
Write-Host ''

if (-not (Test-Path -LiteralPath $Gradlew -PathType Leaf)) {
    Write-Host ('[错误] 找不到 gradlew.bat：{0}' -f $Gradlew) -ForegroundColor Red
    Write-Host '  请在项目根目录（E:\AutoClicker）下运行本脚本。'
    exit 1
}

$jdkHome = Find-JdkHome
if (-not $jdkHome) {
    Write-Host '[错误] 没有找到可用的 JDK 17。' -ForegroundColor Red
    Write-Host ('  默认路径：{0}' -f $DefaultJdk)
    Write-Host '  请安装 Eclipse Adoptium JDK 17，或设置 JAVA_HOME 后重新运行。'
    exit 1
}
$env:JAVA_HOME = $jdkHome
$env:Path = (Join-Path $jdkHome 'bin') + ';' + $env:Path
Write-Host ('JDK        : {0}' -f $jdkHome)

$localProps = Join-Path $ProjectRoot 'local.properties'
if (Test-Path -LiteralPath $localProps -PathType Leaf) {
    $sdkLine = Select-String -LiteralPath $localProps -Pattern 'sdk.dir' -ErrorAction SilentlyContinue
    if ($sdkLine) { Write-Host ('Android SDK: {0}' -f $sdkLine.Line.Trim()) }
} else {
    Write-Host '[警告] 未找到 local.properties，请确认 Android SDK 路径已配置。' -ForegroundColor Yellow
}
Write-Host ''

Set-Location -LiteralPath $ProjectRoot
Write-Host '[执行] gradlew.bat :app:assembleRelease --console=plain'
Write-Host ''
& $Gradlew ':app:assembleRelease' '--console=plain'
$buildExit = $LASTEXITCODE

Write-Host ''
if ($buildExit -ne 0) {
    Write-Host ('[错误] Gradle 构建失败（exit={0}）。' -f $buildExit) -ForegroundColor Red
    Write-Host '  排查建议：'
    Write-Host '    1) 确认 JAVA_HOME 指向 JDK 17；'
    Write-Host '    2) 确认 local.properties 的 sdk.dir 指向 Android SDK（Platform 36 / Build-Tools 36.0.0）；'
    Write-Host '    3) 不要同时运行其他 Gradle 构建（可能锁冲突）；'
    Write-Host '    4) 查看上方日志中的第一个 error 行。'
    exit $buildExit
}

if (-not (Test-Path -LiteralPath $ReleaseApk -PathType Leaf)) {
    Write-Host ('[错误] 构建成功但未找到 Release APK：{0}' -f $ReleaseApk) -ForegroundColor Red
    exit 1
}

if (-not (Test-Path -LiteralPath $DistDir -PathType Container)) {
    New-Item -ItemType Directory -Path $DistDir -Force | Out-Null
}
Copy-Item -LiteralPath $ReleaseApk -Destination $DistApk -Force

$size = (Get-Item -LiteralPath $DistApk).Length
Write-Host '[完成] 构建成功。' -ForegroundColor Green
Write-Host ''
Write-Host '产物：' -ForegroundColor Cyan
Write-Host ('  Release : {0}' -f $ReleaseApk)
Write-Host ('  复制为  : {0} ({1} 字节)' -f $DistApk, $size)
if (Test-Path -LiteralPath $DebugApk -PathType Leaf) {
    Write-Host ('  Debug   : {0}' -f $DebugApk)
}
Write-Host ''
Write-Host '安装到手机：' -ForegroundColor Cyan
Write-Host ('  adb install -r "{0}"' -f $DistApk)
Write-Host ''
Write-Host '注意：Release 签名读取自根目录 `keystore.properties` 或环境变量 KEYSTORE_*；' -ForegroundColor Yellow
Write-Host '      未配置时产出未签名 APK。签名文件与口令不会进入仓库。'
Write-Host ''

exit 0
