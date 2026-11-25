# 运行生产窗口管理器的生命周期测试，仅使用本机 JDK，不依赖网络或 Android 设备。
$ErrorActionPreference = 'Stop'
$leaseJavaHome = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { 'E:\Java\jdk-21.0.12.1+1' }
$leaseRepo = Split-Path -Parent $PSScriptRoot
$leaseTemp = Join-Path ([IO.Path]::GetTempPath()) ('coui-window-lease-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $leaseTemp | Out-Null
try {
    & (Join-Path $leaseJavaHome 'bin\javac.exe') -encoding UTF-8 -d $leaseTemp (Join-Path $leaseRepo 'app-shell\webnext\src\main\java\io\github\lswlc33\zeehowebnext\BackgroundWindowLease.java') (Join-Path $PSScriptRoot 'BackgroundWindowLeaseTest.java')
    if ($LASTEXITCODE -ne 0) { throw '窗口生命周期测试编译失败' }
    & (Join-Path $leaseJavaHome 'bin\java.exe') -cp $leaseTemp io.github.lswlc33.zeehowebnext.BackgroundWindowLeaseTest
    if ($LASTEXITCODE -ne 0) { throw '窗口生命周期测试未通过' }
} finally {
    $leaseTempRoot = [IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\') + '\'
    $leaseResolved = [IO.Path]::GetFullPath($leaseTemp)
    if ($leaseResolved.StartsWith($leaseTempRoot, [StringComparison]::OrdinalIgnoreCase) -and
        [IO.Path]::GetFileName($leaseResolved).StartsWith('coui-window-lease-')) {
        Remove-Item -LiteralPath $leaseResolved -Recurse -Force
    }
}
