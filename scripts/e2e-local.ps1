<#
.SYNOPSIS
  一键本地验证 HH Coder M1 应用工坊 E2E（Windows / PowerShell 7+）。
.DESCRIPTION
  流程：docker compose 起 PG/Redis → 构建应用运行时镜像（缺失时）→ Maven 打包后端 → 构建 Next.js 前端 →
  fixture 单测 + mock 模型协议自测 → Playwright 全量 E2E（脚本化模型 + 真实后端/AgentScope/Docker 运行时/浏览器）。
  mock/后端/前端由 e2e/global-setup.ts 在缺失时自动启动（已运行的会被复用，不会被重启），globalTeardown 只清理
  本次启动的进程。重复执行安全：已构建产物会复用，可用 -SkipBuild 跳过构建。
.EXAMPLE
  pwsh -File scripts/e2e-local.ps1
  pwsh -File scripts/e2e-local.ps1 -SkipBuild -Grep "02-app-2048"
  pwsh -File scripts/e2e-local.ps1 -SecurityOnly
#>
[CmdletBinding()]
param(
  [switch]$SkipBuild,
  [switch]$SkipDeps,
  [switch]$SkipFixtures,
  [switch]$SkipFrontendBuild,
  [switch]$KeepServices,
  [switch]$StopDeps,
  [switch]$SecurityOnly,
  [string]$Grep = ''
)

$ErrorActionPreference = 'Stop'
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$E2eDir = Join-Path $RepoRoot 'e2e'
$Artifacts = Join-Path $E2eDir '.artifacts'
$LogsDir = Join-Path $Artifacts 'logs'
New-Item -ItemType Directory -Force -Path $LogsDir | Out-Null

function Write-Step([string]$Message) {
  Write-Host ''
  Write-Host "==> $Message" -ForegroundColor Cyan
}

function Invoke-Checked([string]$Label, [scriptblock]$Action) {
  & $Action
  if ($LASTEXITCODE -ne 0) {
    throw "$Label 失败（exit code $LASTEXITCODE）"
  }
}

# ---- 工具链（JAVA_HOME / Maven / Node）---------------------------------------
if (-not $env:JAVA_HOME -and (Test-Path 'D:\java\jdk\bin\java.exe')) {
  $env:JAVA_HOME = 'D:\java\jdk'
}
if ($env:JAVA_HOME) {
  $env:Path = (Join-Path $env:JAVA_HOME 'bin') + ';' + $env:Path
}
$MavenCmd = $null
if (Test-Path 'D:\tools\maven\apache-maven-3.9.16\bin\mvn.cmd') {
  $MavenCmd = 'D:\tools\maven\apache-maven-3.9.16\bin\mvn.cmd'
} elseif (Get-Command mvn -ErrorAction SilentlyContinue) {
  $MavenCmd = 'mvn'
}
if (-not (Get-Command node -ErrorAction SilentlyContinue)) { throw '未找到 node（需要 Node 24）' }
if (-not (Get-Command npm -ErrorAction SilentlyContinue)) { throw '未找到 npm' }
# Windows 上优先 npm.cmd / npx.cmd，避免 PowerShell 执行策略拦截 npm.ps1
$NpmCmd = 'npm'
$NpxCmd = 'npx'
if ($env:OS -eq 'Windows_NT') {
  if (Get-Command npm.cmd -ErrorAction SilentlyContinue) { $NpmCmd = 'npm.cmd' }
  if (Get-Command npx.cmd -ErrorAction SilentlyContinue) { $NpxCmd = 'npx.cmd' }
}
Write-Host "仓库: $RepoRoot"
Write-Host "Node: $(& node -v) / npm: $(& $NpmCmd -v)"
if ($env:JAVA_HOME) { Write-Host "JAVA_HOME: $env:JAVA_HOME" }

$BackendJar = Join-Path $RepoRoot 'bootstrap\target\bootstrap-1.0-SNAPSHOT.jar'
$FrontDir = Join-Path $RepoRoot 'front'
$E2eLog = Join-Path $LogsDir 'e2e-local.log'

try {
  Push-Location $RepoRoot

  # ---- 1. 依赖（PostgreSQL 17 / Redis 7）-------------------------------------
  if (-not $SkipDeps) {
    Write-Step '启动 PostgreSQL/Redis（docker compose up -d --wait）'
    Invoke-Checked 'docker compose up' { docker compose up -d --wait }
  }

  # ---- 2. 应用运行时镜像 -----------------------------------------------------
  Write-Step '检查应用运行时镜像 hh-coder-app-runtime:local'
  $imageExists = $false
  try {
    docker image inspect hh-coder-app-runtime:local *> $null
    $imageExists = ($LASTEXITCODE -eq 0)
  } catch {
    $imageExists = $false
  }
  if (-not $imageExists) {
    Invoke-Checked '构建应用运行时镜像' { docker build -t hh-coder-app-runtime:local (Join-Path $RepoRoot 'docker\app-runtime') }
  } else {
    Write-Host '运行时镜像已存在，跳过构建（如需重建：docker build -t hh-coder-app-runtime:local docker/app-runtime）'
  }

  if (-not $SkipBuild) {
    # ---- 3. 后端 -------------------------------------------------------------
    if (-not $MavenCmd) { throw '未找到 Maven（期望 D:\tools\maven\apache-maven-3.9.16\bin\mvn.cmd 或 PATH 中 mvn）' }
    Write-Step '构建后端（mvn -B -DskipTests package）'
    Invoke-Checked 'Maven 构建' { & $MavenCmd -B -DskipTests package }
    if (-not (Test-Path $BackendJar)) { throw "后端 jar 未生成：$BackendJar" }

    # ---- 4. 前端 -------------------------------------------------------------
    if (-not $SkipFrontendBuild) {
      Write-Step '构建 Next.js 前端（npm ci（首次）/ npm run build）'
      Push-Location $FrontDir
      try {
        if (-not (Test-Path (Join-Path $FrontDir 'node_modules'))) {
          Invoke-Checked 'front npm ci' { & $NpmCmd ci --no-audit --no-fund }
        }
        Invoke-Checked 'front npm run build' { & $NpmCmd run build }
      } finally {
        Pop-Location
      }
    }
  } else {
    Write-Host '跳过后端/前端构建（-SkipBuild）'
    if (-not (Test-Path $BackendJar)) { throw "未找到后端 jar：$BackendJar；请去掉 -SkipBuild 或先 mvn -DskipTests package" }
    if (-not (Test-Path (Join-Path $FrontDir '.next\BUILD_ID'))) { throw '未找到 front/.next/BUILD_ID；请去掉 -SkipBuild 或先 cd front && npm run build' }
  }

  # ---- 5. e2e 依赖 + Chromium ------------------------------------------------
  Write-Step '准备 e2e 依赖与 Chromium'
  Push-Location $E2eDir
  try {
    if (-not (Test-Path (Join-Path $E2eDir 'node_modules'))) {
      Invoke-Checked 'e2e npm ci' { & $NpmCmd ci --no-audit --no-fund }
    }
    Invoke-Checked 'Playwright Chromium' { & $NpxCmd playwright install chromium }
  } finally {
    Pop-Location
  }

  # ---- 6. fixture 单测 + mock 协议自测 ---------------------------------------
  if (-not $SkipFixtures) {
    Write-Step '生成物逻辑单测（2048 game / todo reducer）'
    Push-Location $E2eDir
    try {
      Invoke-Checked 'fixture 单测' { & $NpmCmd run test:fixtures }
      Write-Step 'mock 模型 OpenAI 协议自测'
      Invoke-Checked 'mock 自测' { & $NpmCmd run mock:selftest }
    } finally {
      Pop-Location
    }
  }

  # ---- 7. Playwright ---------------------------------------------------------
  Write-Step '运行 Playwright E2E（真实后端/AgentScope/Docker 运行时/Next.js/Chromium；模型边界为脚本化 mock）'
  $env:E2E_NO_AUTOSTART = '0'
  if ($KeepServices) { $env:E2E_KEEP_SERVICES = '1' } else { Remove-Item Env:E2E_KEEP_SERVICES -ErrorAction SilentlyContinue }
  Push-Location $E2eDir
  try {
    $pwArgs = @('playwright', 'test')
    if ($SecurityOnly) {
      $pwArgs += 'tests/06-security.spec.ts'
    } elseif ($Grep) {
      $pwArgs += @('-g', $Grep)
    }
    # reporter 由 e2e/playwright.config.ts 统一配置：list（控制台）+ html（.artifacts/playwright-report）+ json（.artifacts/results.json）
    # Windows PowerShell 5.1：在 $ErrorActionPreference='Stop' 下把原生命令 stderr 合并进管道会被当作终止错误，
    # 因此这里临时改为 Continue（退出码仍由 $LASTEXITCODE 严格判定，失败会以非 0 退出脚本）。
    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
      & $NpxCmd @pwArgs 2>&1 | Tee-Object -FilePath $E2eLog
      $e2eExit = $LASTEXITCODE
    } finally {
      $ErrorActionPreference = $prevEap
    }
  } finally {
    Pop-Location
  }

  Write-Host ''
  Write-Host "E2E 退出码: $e2eExit"
  Write-Host "日志/报告: $Artifacts"
  Write-Host "  - Playwright HTML 报告: $(Join-Path $Artifacts 'playwright-report')"
  Write-Host "  - JSON 结果: $(Join-Path $Artifacts 'results.json')"
  Write-Host "  - 服务日志: $LogsDir"
  Write-Host "  - 安全报告: $(Join-Path $Artifacts 'security-report.json')（仅运行 06 时生成）"
  if ($e2eExit -ne 0) { exit $e2eExit }
} finally {
  if ($StopDeps) {
    Write-Step '停止 Docker 依赖（-StopDeps）'
    try { docker compose stop | Out-Null } catch { Write-Warning "docker compose stop 失败：$($_.Exception.Message)" }
  }
}
