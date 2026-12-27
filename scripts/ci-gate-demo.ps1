<#
.SYNOPSIS
  本地门禁失败演示（T-13 / §9.3）：证明“失败测试 / 构建失败”会让门禁以非 0 退出（阻断），
  并静态审计 .github/workflows/ci.yml 不含 continue-on-error、强制 exit 0、跳过测试等吞失败写法。
.DESCRIPTION
  说明：本仓库在本次交付环境无 GitHub 远端/凭据，未能在 GitHub Actions 上真实触发流水线；
  本脚本在本地用与 CI 等价的命令（node --test / tsc / npm run）演示失败阻断，并记录输出到
  e2e/.artifacts/gate-demo/report.txt。真实 GitHub Actions 运行记录见 e2e/README.md「未执行项」。
.EXAMPLE
  pwsh -File scripts/ci-gate-demo.ps1
#>
[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$E2eDir = Join-Path $RepoRoot 'e2e'
$DemoDir = Join-Path $E2eDir '.artifacts\gate-demo'
$ReportPath = Join-Path $DemoDir 'report.txt'
New-Item -ItemType Directory -Force -Path $DemoDir | Out-Null

$lines = New-Object System.Collections.Generic.List[string]
function Say([string]$Message, [string]$Color = 'Gray') {
  Write-Host $Message -ForegroundColor $Color
  $lines.Add($Message) | Out-Null
}

Say "== 门禁失败演示（本地等价命令；$(Get-Date -Format o)）==" 'Cyan'

# ---- 1. 失败测试必须阻断 -----------------------------------------------------
$failingTest = Join-Path $DemoDir 'intentional-failure.test.mjs'
@'
// 故意失败用例：仅用于验证门禁会以非 0 退出（不进入 e2e 正式用例目录 / 不参与 CI）。
import assert from 'node:assert/strict';
import { test } from 'node:test';

test('门禁演示：故意失败的测试', () => {
  assert.equal(1, 2, 'intentional failure for CI gate demo');
});
'@ | Set-Content -Path $failingTest -Encoding utf8

Say "`n[1] 失败测试 → 期望门禁失败（node --test）" 'Cyan'
$output = & node --test $failingTest 2>&1 | Out-String
$failExit = $LASTEXITCODE
Say $output.Trim()
if ($failExit -eq 0) { throw '门禁失败演示未生效：失败用例返回 exit 0（CI 会被错误地放行）' }
Say "结果：node --test exit=$failExit（非 0）→ 若在 CI 中该步骤失败，job 失败并阻断合并 ✓" 'Green'

# ---- 2. 失败构建必须阻断 -----------------------------------------------------
$badBuild = Join-Path $DemoDir 'intentional-build-error.ts'
@'
// 故意类型错误：验证构建/类型检查失败会以非 0 退出（不进入 e2e 正式源码）。
export const demoBrokenValue: number = 'this is not a number';
'@ | Set-Content -Path $badBuild -Encoding utf8

Say "`n[2] 失败构建 → 期望类型检查失败（tsc --noEmit）" 'Cyan'
$tscBin = Join-Path $RepoRoot 'e2e\node_modules\typescript\bin\tsc'
if (-not (Test-Path $tscBin)) { throw "未找到 TypeScript：$tscBin（请先 cd e2e && npm ci）" }
Push-Location $DemoDir
try {
  $tscOut = & node $tscBin --noEmit --strict --target ES2022 --module ESNext --moduleResolution Bundler intentional-build-error.ts 2>&1 | Out-String
  $tscExit = $LASTEXITCODE
} finally {
  Pop-Location
}
Say $tscOut.Trim()
if ($tscExit -eq 0) { throw '构建失败演示未生效：故意类型错误返回 exit 0' }
if ($tscOut -notmatch 'error TS\d+') { throw '构建失败演示未产生 TypeScript 类型错误输出，不能作为有效演示' }
Say "结果：tsc exit=$tscExit（非 0，TS 类型错误）→ 构建/类型检查失败会让 CI job 失败 ✓" 'Green'

# ---- 3. 正常门禁必须通过（对照组）--------------------------------------------
Say "`n[3] 对照组：正常 fixture 单测 / mock 协议自测应通过（exit 0）" 'Cyan'
Push-Location $E2eDir
try {
  $fixtureOut = & npm run test:fixtures 2>&1 | Out-String
  $fixtureExit = $LASTEXITCODE
  $mockOut = & npm run mock:selftest 2>&1 | Out-String
  $mockExit = $LASTEXITCODE
} finally {
  Pop-Location
}
$fixtureTail = ($fixtureOut -split "`n" | Select-Object -Last 9) -join "`n"
$mockTail = ($mockOut -split "`n" | Select-Object -Last 2) -join "`n"
Say $fixtureTail.Trim()
Say $mockTail.Trim()
if ($fixtureExit -ne 0) { throw "fixture 单测未通过（exit=$fixtureExit）" }
if ($mockExit -ne 0) { throw "mock 协议自测未通过（exit=$mockExit）" }
Say "结果：fixture exit=$fixtureExit、mock selftest exit=$mockExit → 正常代码通过，失败演示非假阳性 ✓" 'Green'

# ---- 4. CI 配置静态审计：不允许吞失败 ----------------------------------------
Say "`n[4] CI 配置静态审计（.github/workflows/ci.yml + real-model.yml）" 'Cyan'
$forbidden = @(
  @{ Name = 'continue-on-error'; Pattern = 'continue-on-error' },
  @{ Name = '强制 exit 0'; Pattern = 'exit\s+0\b' },
  @{ Name = '强制成功'; Pattern = 'exit\s+\$\{?\s*0' },
  @{ Name = '吞失败 || true'; Pattern = '\|\|\s*true' },
  @{ Name = '跳过测试（skipTests 用于 e2e 打包允许，此处仅检查 -DskipTests 以外跳过）'; Pattern = 'skipTests\s*=\s*true|skipITs|maven\.test\.skip' }
)
foreach ($file in @('.github\workflows\ci.yml', '.github\workflows\real-model.yml')) {
  $path = Join-Path $RepoRoot $file
  if (-not (Test-Path $path)) { throw "缺少 CI 配置：$file" }
  $content = Get-Content $path -Raw
  foreach ($rule in $forbidden) {
    if ($content -match $rule.Pattern) {
      throw "CI 配置 $file 命中禁止模式：$($rule.Name)（禁止吞失败/跳过测试）"
    }
  }
  Say "  $file：未出现 continue-on-error / 强制 exit 0 / || true / 跳过测试 ✓"
}
# e2e job 的构建使用 -DskipTests 仅为跳过“已由 backend/app-runtime job 跑过的单测”，E2E 本身真实运行；此处确认 ci.yml 含 e2e/backend/frontend/app-runtime 四个 job
$ci = Get-Content (Join-Path $RepoRoot '.github\workflows\ci.yml') -Raw
foreach ($job in @('backend:', 'app-runtime:', 'frontend:', 'e2e:')) {
  if ($ci -notmatch "(?m)^  $([regex]::Escape($job))") { throw "ci.yml 缺少 job：$job" }
}
Say '  ci.yml 包含 backend / app-runtime / frontend / e2e 四个 job ✓'
Say '  说明：本环境无 GitHub 远端/凭据，GitHub Actions 真实运行未执行；真实运行结果需在远端触发后补充（见 README 未执行项）。' 'Yellow'

Say "`n门禁失败演示结论：失败测试/失败构建均非 0 退出（阻断）；正常用例通过；CI 配置无吞失败写法。" 'Green'
$lines.Add('') | Out-Null
$lines.Add("结论：失败测试/失败构建均非 0 退出（阻断）；正常用例通过；CI 配置无吞失败写法。") | Out-Null
Set-Content -Path $ReportPath -Value ($lines -join "`n") -Encoding utf8
Write-Host "`n演示记录：$ReportPath" -ForegroundColor Cyan
