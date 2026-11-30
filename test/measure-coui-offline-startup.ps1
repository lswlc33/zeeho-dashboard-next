# 只测已安装的离线首装隔离包，不安装 APK、不清数据，也不改模拟器设置。
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-\d+$')][string]$Serial,
    [ValidateRange(3, 20)][int]$Runs = 5,
    [string]$Adb = 'E:\Android\Sdk\platform-tools\adb.exe'
)

$ErrorActionPreference = 'Stop'
$pkg = 'io.github.lswlc33.zeehocoui.emptyfirstrun20261130'
$activity = "$pkg/io.github.lswlc33.zeehowebnext.CouiMainActivity"

function Invoke-Adb([string[]]$Arguments) {
    $output = & $Adb -s $Serial @Arguments
    if ($LASTEXITCODE -ne 0) { throw "adb $($Arguments[0]) 退出 $LASTEXITCODE" }
    return $output
}

$avd = Invoke-Adb @('emu', 'avd', 'name')
if (-not ($avd -cmatch '^zeeho_probe\s*$')) { throw '只允许专用 zeeho_probe 模拟器。' }
$packages = Invoke-Adb @('shell', 'pm', 'list', 'packages', $pkg)
if ($packages -cnotcontains "package:$pkg") { throw '必须先安装本轮离线首装包。' }
$permissions = (Invoke-Adb @('shell', 'dumpsys', 'package', $pkg)) -join "`n"
if ($permissions -match '(?m)^\s+android\.permission\.INTERNET\b') { throw '拒绝含 INTERNET 权限的测试包。' }

$measurements = @()
try {
    for ($i = 1; $i -le $Runs; $i++) {
        Invoke-Adb @('shell', 'am', 'force-stop', $pkg) | Out-Null
        $launched = (Invoke-Adb @('shell', 'am', 'start', '-W', '-n', $activity)) -join "`n"
        if ($launched -notmatch '(?m)^Status: ok\s*$' -or $launched -notmatch '(?m)^LaunchState: COLD\s*$') {
            throw "第 $i 次未得到有效进程冷启动：$launched"
        }
        $match = [regex]::Match($launched, '(?m)^TotalTime: (\d+)\s*$')
        if (!$match.Success) { throw "第 $i 次缺少 TotalTime。" }
        $measurements += [int]$match.Groups[1].Value
    }
} finally {
    Invoke-Adb @('shell', 'am', 'force-stop', $pkg) | Out-Null
}

$sorted = @($measurements | Sort-Object)
$p50 = $sorted[[int][Math]::Floor(($sorted.Count - 1) / 2)]
if (($sorted.Count % 2) -eq 0) { $p50 = ($p50 + $sorted[$sorted.Count / 2]) / 2 }
[ordered]@{
    serial = $Serial
    package = $pkg
    measurement = 'adb am start -W TotalTime; process cold, private data retained; emulator only'
    totalMs = $measurements
    minMs = $sorted[0]
    medianMs = $p50
    maxMs = $sorted[-1]
} | ConvertTo-Json
