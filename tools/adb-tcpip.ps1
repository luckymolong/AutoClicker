# -*- coding: utf-8 -*-
<#
.SYNOPSIS
    让手机 adbd 在 5555 端口监听（adb tcpip 5555），供「自动连点器」ADB 模式连接。

.DESCRIPTION
    自动查找 adb.exe，检查已连接的设备是否已授权，执行 adb tcpip 5555，
    并打印手机 IP 与 App 内连接参数提示。

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File tools\adb-tcpip.ps1

.NOTES
    手机重启后 adbd 会恢复 USB 模式，需要重新运行本脚本。
    详细说明见 docs\ADB配置指南.md。
#>

chcp 65001 > $null
$ErrorActionPreference = 'Stop'

$ProjectRoot = Split-Path -Parent $PSScriptRoot
$Port = 5555

function Resolve-AdbPath {
    $cmd = Get-Command adb -ErrorAction SilentlyContinue
    if ($null -ne $cmd) { return $cmd.Source }

    $candidates = New-Object System.Collections.Generic.List[string]
    if ($env:ANDROID_HOME) {
        $candidates.Add((Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'))
    }
    if ($env:ANDROID_SDK_ROOT) {
        $candidates.Add((Join-Path $env:ANDROID_SDK_ROOT 'platform-tools\adb.exe'))
    }
    if ($env:LOCALAPPDATA) {
        $candidates.Add((Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'))
    }
    $candidates.Add('C:\Users\ASUS1\AppData\Local\Android\Sdk\platform-tools\adb.exe')
    $candidates.Add('C:\Android\Sdk\platform-tools\adb.exe')

    foreach ($candidate in $candidates) {
        if ($candidate -and (Test-Path -LiteralPath $candidate -PathType Leaf)) {
            return $candidate
        }
    }
    return $null
}

function Get-PhoneIp {
    param([string]$AdbPath)
    $ip = ''
    try {
        $lines = @(& $AdbPath shell ip -f inet addr show wlan0 2>$null)
        foreach ($line in $lines) {
            if ($line -match 'inet\s+([0-9]+\.[0-9]+\.[0-9]+\.[0-9]+)') { return $Matches[1] }
        }
        $lines = @(& $AdbPath shell ip route 2>$null)
        foreach ($line in $lines) {
            if ($line -match 'src\s+([0-9]+\.[0-9]+\.[0-9]+\.[0-9]+)') { return $Matches[1] }
        }
    } catch {
        return ''
    }
    return $ip
}

Write-Host ''
Write-Host '================================================' -ForegroundColor Cyan
Write-Host ' 自动连点器 - 手机 adbd 切换 TCP 监听 (tcpip)' -ForegroundColor Cyan
Write-Host '================================================' -ForegroundColor Cyan
Write-Host ''

$Adb = Resolve-AdbPath
if (-not $Adb) {
    Write-Host '[错误] 没有找到 adb.exe。' -ForegroundColor Red
    Write-Host '  请安装 Android SDK Platform-Tools，并把它的 platform-tools 目录加入 PATH；'
    Write-Host '  或设置环境变量 ANDROID_HOME 指向 SDK 目录后重新运行。'
    exit 1
}
Write-Host ('adb 路径 : {0}' -f $Adb)
Write-Host ''

& $Adb start-server 2>$null | Out-Null

Write-Host '当前 adb 设备列表：'
$deviceLines = @(& $Adb devices -l 2>$null)
if ($deviceLines.Count -eq 0) {
    Write-Host '  (无输出)'
} else {
    foreach ($line in $deviceLines) { Write-Host ('  {0}' -f $line) }
}
Write-Host ''

$unauthorized = @($deviceLines | Where-Object { $_ -match '^\S+\s+unauthorized' })
$online       = @($deviceLines | Where-Object { $_ -match '^\S+\s+device(\s|$)' })

if ($unauthorized.Count -gt 0) {
    Write-Host '[提示] 有设备处于 unauthorized 状态：' -ForegroundColor Yellow
    Write-Host '  请在手机上点「允许 USB 调试」（勾选「一律允许使用这台计算机进行调试」）；'
    Write-Host '  仍不行时：开发者选项 → 撤销 USB 调试授权，重新插线后再允许。'
    Write-Host ''
}

if ($online.Count -eq 0) {
    Write-Host '[错误] 没有检测到已授权的 USB 调试设备。' -ForegroundColor Red
    Write-Host '  检查清单：'
    Write-Host '    1) 数据线是否支持数据传输（不是仅充电线）；'
    Write-Host '    2) 手机是否已开启「开发者选项 → USB 调试」；'
    Write-Host '    3) 手机屏幕是否弹出并确认了「允许 USB 调试」；'
    Write-Host '    4) 执行 adb kill-server 后重新 adb devices。'
    exit 1
}

if ($online.Count -gt 1) {
    Write-Host ('[警告] 检测到 {0} 台设备。adb tcpip 会失败，请先拔掉其他设备，' -f $online.Count) -ForegroundColor Yellow
    Write-Host '       或用 adb -s <设备序列号> tcpip 5555 手动指定设备。'
    Write-Host '  可用的设备：'
    foreach ($line in $online) { Write-Host ('    {0}' -f ($line -split '\s+')[0]) }
    Write-Host ''
}

$phoneIp = Get-PhoneIp -AdbPath $Adb
if ($phoneIp) { Write-Host ('手机 Wi-Fi IP（记录备用）: {0}' -f $phoneIp) } else { Write-Host '手机 IP 获取失败（不影响本机回环连接）。' }
Write-Host ''

Write-Host ('[执行] adb tcpip {0} ...' -f $Port)
& $Adb tcpip $Port
$exitCode = $LASTEXITCODE
if ($exitCode -ne 0) {
    Write-Host ('[错误] adb tcpip 失败（exit={0}）。' -f $exitCode) -ForegroundColor Red
    Write-Host '  常见原因：设备未授权、连接了多台设备、USB 连接不稳定。'
    exit $exitCode
}

Start-Sleep -Milliseconds 1000

Write-Host ''
Write-Host ('[完成] 手机 adbd 应已在 {0} 端口监听。' -f $Port) -ForegroundColor Green
Write-Host ''
Write-Host 'App 内连接参数（自动连点器 →「ADB 调试」）：' -ForegroundColor Cyan
Write-Host '  主机 : 127.0.0.1'
Write-Host ('  端口 : {0}' -f $Port)
if ($phoneIp) {
    Write-Host ('  可选 : 从电脑或局域网内其他设备连接时使用 {0}:{1}' -f $phoneIp, $Port)
}
Write-Host ''
Write-Host '下一步：' -ForegroundColor Cyan
Write-Host '  1) 运行 tools\export-adbkey.ps1 导出 adbkey 私钥到 dist\adbkey.pem；'
Write-Host '  2) 把 adbkey.pem 传到手机，在 App 内「导入 adbkey」；'
Write-Host '  3) 在 App 内连接 127.0.0.1:5555，然后把引擎切到「ADB」。'
Write-Host ''
Write-Host '提示：' -ForegroundColor Yellow
Write-Host '  - 执行 adb tcpip 后 USB 调试连接会断开，这是正常现象；'
Write-Host '  - 手机重启后需重新运行本脚本；恢复 USB 模式可执行: adb usb；'
Write-Host '  - adbd 已在手机本机监听，App 连接的是回环地址，不需要局域网。'
Write-Host ''
Write-Host ('详细说明见: {0}' -f (Join-Path $ProjectRoot 'docs\ADB配置指南.md'))
Write-Host ''

exit 0
