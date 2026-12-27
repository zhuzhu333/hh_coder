<#
.SYNOPSIS
  安全/沙箱检查一键脚本（e2e/tests/06-security.spec.ts）。
.DESCRIPTION
  等价于 `scripts/e2e-local.ps1 -SecurityOnly`：确保依赖/镜像/后端/前端/e2e 环境就绪（缺失时构建），
  然后只运行 06-security.spec.ts（真实 Docker 容器检查 + 容器内出网/内部阻断探测 + 文件穿越/跨用户隔离/日志脱敏），
  结果写入 e2e/.artifacts/security-report.json 并打印摘要；任一检查失败则脚本以非 0 退出。
.EXAMPLE
  pwsh -File scripts/security-check.ps1
  pwsh -File scripts/security-check.ps1 -SkipBuild
#>
[CmdletBinding()]
param(
  [switch]$SkipBuild,
  [switch]$SkipDeps,
  [switch]$SkipFrontendBuild
)

$ErrorActionPreference = 'Stop'
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$ReportPath = Join-Path $RepoRoot 'e2e\.artifacts\security-report.json'

$forward = @{ SecurityOnly = $true }
if ($SkipBuild) { $forward.SkipBuild = $true }
if ($SkipDeps) { $forward.SkipDeps = $true }
if ($SkipFrontendBuild) { $forward.SkipFrontendBuild = $true }

& (Join-Path $PSScriptRoot 'e2e-local.ps1') @forward
$exitCode = $LASTEXITCODE

if (Test-Path $ReportPath) {
  $report = Get-Content $ReportPath -Raw | ConvertFrom-Json
  Write-Host ''
  Write-Host "安全/沙箱检查报告：$ReportPath" -ForegroundColor Cyan
  Write-Host "汇总：$($report.summary.passed)/$($report.summary.total) 通过，失败 $($report.summary.failed)"
  foreach ($check in $report.checks) {
    $mark = if ($check.ok) { 'PASS' } else { 'FAIL' }
    $color = if ($check.ok) { 'Green' } else { 'Red' }
    Write-Host ("  [{0}] {1} — {2}" -f $mark, $check.id, $check.detail) -ForegroundColor $color
  }
} else {
  Write-Warning "未找到安全报告：$ReportPath（06-security.spec.ts 可能未执行成功）"
  if ($exitCode -eq 0) { $exitCode = 1 }
}
exit $exitCode
