# -*- coding: utf-8 -*-
<#
.SYNOPSIS
    导出电脑端 adbkey 私钥到项目 dist 目录，供「自动连点器」ADB 模式导入。

.DESCRIPTION
    读取 %USERPROFILE%\.android\adbkey（adb 默认私钥，PEM 2048 位 RSA），
    复制为 <项目根>\dist\adbkey.pem，并打印 App 内导入步骤。

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File tools\export-adbkey.ps1

.NOTES
    adbkey 是私钥，请勿外传；仅用于自己的测试设备。
    详细说明见 docs\ADB配置指南.md。
#>

chcp 65001 > $null
$ErrorActionPreference = 'Stop'

$ProjectRoot = Split-Path -Parent $PSScriptRoot
$DistDir     = Join-Path $ProjectRoot 'dist'
$SourceKey   = Join-Path $env:USERPROFILE '.android\adbkey'
$TargetKey   = Join-Path $DistDir 'adbkey.pem'

Write-Host ''
Write-Host '================================================' -ForegroundColor Cyan
Write-Host ' 自动连点器 - 导出电脑端 adbkey' -ForegroundColor Cyan
Write-Host '================================================' -ForegroundColor Cyan
Write-Host ('项目根目录 : {0}' -f $ProjectRoot)
Write-Host ('来源私钥   : {0}' -f $SourceKey)
Write-Host ('导出目标   : {0}' -f $TargetKey)
Write-Host ''

if (-not (Test-Path -LiteralPath $SourceKey -PathType Leaf)) {
    Write-Host '[错误] 没有找到电脑端 adbkey 私钥。' -ForegroundColor Red
    Write-Host '  处理方法：'
    Write-Host '    1) 手机用 USB 连接电脑，执行 adb devices 并允许 USB 调试，adb 会自动生成密钥；'
    Write-Host '    2) 或手动生成：adb keygen "%USERPROFILE%\.android\adbkey"'
    Write-Host '  完成后再运行本脚本。'
    exit 1
}

if (-not (Test-Path -LiteralPath $DistDir -PathType Container)) {
    New-Item -ItemType Directory -Path $DistDir -Force | Out-Null
    Write-Host ('[信息] 已创建目录: {0}' -f $DistDir) -ForegroundColor DarkGray
}

Copy-Item -LiteralPath $SourceKey -Destination $TargetKey -Force

$size      = (Get-Item -LiteralPath $TargetKey).Length
$firstLine = (Get-Content -LiteralPath $TargetKey -TotalCount 1 -Encoding UTF8)
if ($firstLine -ne $null) { $firstLine = $firstLine.Trim() } else { $firstLine = '' }

Write-Host ('[完成] 已导出 adbkey：{0}（{1} 字节）' -f $TargetKey, $size) -ForegroundColor Green

if ($firstLine -match 'ENCRYPTED') {
    Write-Host '[警告] 该私钥带密码保护（加密 PEM），App 不支持，请导出未加密的私钥。' -ForegroundColor Yellow
} elseif ($firstLine -notmatch 'BEGIN .*PRIVATE KEY') {
    Write-Host ('[警告] 文件首行不是 PEM 私钥标记：{0}' -f $firstLine) -ForegroundColor Yellow
    Write-Host '       请确认复制的是 adbkey（私钥），而不是 adbkey.pub（公钥）或 DER 格式。'
}

Write-Host ''
Write-Host '下一步（在手机上操作）：' -ForegroundColor Cyan
Write-Host '  1) 把 dist\adbkey.pem 传到手机（USB 文件传输 / 微信文件传输助手 / 网盘 均可）；'
Write-Host '  2) 打开「自动连点器」→ 点「ADB 调试」行；'
Write-Host '  3) 点「导入 adbkey」，在系统文件选择器里选中 adbkey.pem；'
Write-Host '  4) 主机填 127.0.0.1，端口填 5555，点「连接」；'
Write-Host '  5) 看到「已连接 127.0.0.1:5555」后，把引擎切到「ADB」即可开始连点。'
Write-Host ''
Write-Host '注意：' -ForegroundColor Yellow
Write-Host '  - 手机重启后 adbd 会恢复 USB 模式，需要重新运行 tools\adb-tcpip.ps1；'
Write-Host '  - 若 App 提示「adbkey 未被授权」，先在电脑上用同一把 key 完成 adb devices 授权，再重新导出；'
Write-Host '  - adbkey 是私钥，等同于手机调试权限，请勿外传；使用完可删除 dist\adbkey.pem。'
Write-Host ''
Write-Host ('详细说明见: {0}' -f (Join-Path $ProjectRoot 'docs\ADB配置指南.md'))
Write-Host ''

exit 0
