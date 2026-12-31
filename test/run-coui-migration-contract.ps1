# 本地受限 Windows 环境用 PowerShell 原生启动 JDK，避免 Node 子进程不可用。
$ErrorActionPreference = 'Stop'
$migrationManifest = Join-Path ([System.IO.Path]::GetTempPath()) ('coui-migration-commands-' + [guid]::NewGuid().ToString('N') + '.json')
$migrationRun = $null
try {
    & node (Join-Path $PSScriptRoot 'coui-migration-contract.mjs') --prepare $migrationManifest
    if ($LASTEXITCODE -ne 0) { throw '准备迁移契约测试失败' }
    $migrationRun = Get-Content -LiteralPath $migrationManifest -Raw -Encoding UTF8 | ConvertFrom-Json
    foreach ($migrationStep in $migrationRun.commands) {
        $migrationExecutable = [string]$migrationStep.command
        $migrationArguments = [string[]]$migrationStep.args
        & $migrationExecutable @migrationArguments
        if ($LASTEXITCODE -ne 0) { throw "迁移契约测试命令失败，退出码 $LASTEXITCODE" }
    }
} finally {
    if ($null -ne $migrationRun) {
        $migrationTempRoot = [System.IO.Path]::GetFullPath([System.IO.Path]::GetTempPath()).TrimEnd('\') + '\'
        $migrationResolved = [System.IO.Path]::GetFullPath([string]$migrationRun.temp)
        if ($migrationResolved.StartsWith($migrationTempRoot, [StringComparison]::OrdinalIgnoreCase) -and
            [System.IO.Path]::GetFileName($migrationResolved).StartsWith('coui-migration-contract-')) {
            Remove-Item -LiteralPath $migrationResolved -Recurse -Force
        }
    }
    if (Test-Path -LiteralPath $migrationManifest) { Remove-Item -LiteralPath $migrationManifest -Force }
}
