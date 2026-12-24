#!/usr/bin/env bash
# 一键本地验证 HH Coder M1 应用工坊 E2E（Linux/macOS；Windows 用 scripts/e2e-local.ps1）。
# 流程：docker compose 起 PG/Redis → 构建运行时镜像（缺失时）→ mvn -DskipTests package → front npm ci/build →
#       e2e npm ci + Chromium → fixture 单测 + mock 协议自测 → Playwright 全量 E2E。
# mock/后端/前端由 e2e/global-setup.ts 在缺失时自动启动；已运行的服务复用；teardown 只清理本次启动的进程。
# 用法：bash scripts/e2e-local.sh [--skip-build] [--skip-deps] [--skip-fixtures] [--security-only] [--grep <pattern>]
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
E2E_DIR="$REPO_ROOT/e2e"
ARTIFACTS="$E2E_DIR/.artifacts"
LOGS_DIR="$ARTIFACTS/logs"
mkdir -p "$LOGS_DIR"

SKIP_BUILD=0
SKIP_DEPS=0
SKIP_FIXTURES=0
SECURITY_ONLY=0
GREP=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --skip-build) SKIP_BUILD=1; shift ;;
    --skip-deps) SKIP_DEPS=1; shift ;;
    --skip-fixtures) SKIP_FIXTURES=1; shift ;;
    --security-only) SECURITY_ONLY=1; shift ;;
    --grep) GREP="${2:-}"; shift 2 ;;
    *) echo "未知参数: $1" >&2; exit 2 ;;
  esac
done

log() { echo; echo "==> $*"; }

JAR="$REPO_ROOT/bootstrap/target/bootstrap-1.0-SNAPSHOT.jar"

if [[ "$SKIP_DEPS" -eq 0 ]]; then
  log "启动 PostgreSQL/Redis（docker compose up -d --wait）"
  (cd "$REPO_ROOT" && docker compose up -d --wait)
fi

log "检查应用运行时镜像 hh-coder-app-runtime:local"
if ! docker image inspect hh-coder-app-runtime:local >/dev/null 2>&1; then
  docker build -t hh-coder-app-runtime:local "$REPO_ROOT/docker/app-runtime"
else
  echo "运行时镜像已存在，跳过构建"
fi

if [[ "$SKIP_BUILD" -eq 0 ]]; then
  log "构建后端（mvn -B -DskipTests package）"
  (cd "$REPO_ROOT" && mvn -B -DskipTests package)
  [[ -f "$JAR" ]] || { echo "后端 jar 未生成：$JAR" >&2; exit 1; }

  log "构建 Next.js 前端"
  (
    cd "$REPO_ROOT/front"
    if [[ ! -d node_modules ]]; then npm ci --no-audit --no-fund; fi
    npm run build
  )
else
  echo "跳过后端/前端构建"
  [[ -f "$JAR" ]] || { echo "未找到后端 jar：$JAR" >&2; exit 1; }
  [[ -f "$REPO_ROOT/front/.next/BUILD_ID" ]] || { echo "未找到 front/.next/BUILD_ID" >&2; exit 1; }
fi

log "准备 e2e 依赖与 Chromium"
(
  cd "$E2E_DIR"
  if [[ ! -d node_modules ]]; then npm ci --no-audit --no-fund; fi
  npx playwright install --with-deps chromium
)

if [[ "$SKIP_FIXTURES" -eq 0 ]]; then
  log "生成物逻辑单测 + mock 模型协议自测"
  (cd "$E2E_DIR" && npm run test:fixtures && npm run mock:selftest)
fi

log "运行 Playwright E2E（真实后端/AgentScope/Docker 运行时/Next.js/Chromium；模型边界为脚本化 mock）"
export E2E_NO_AUTOSTART=0
cd "$E2E_DIR"
if [[ "$SECURITY_ONLY" -eq 1 ]]; then
  npx playwright test tests/06-security.spec.ts --reporter=list,html,json 2>&1 | tee "$LOGS_DIR/e2e-local.log"
elif [[ -n "$GREP" ]]; then
  npx playwright test -g "$GREP" --reporter=list,html,json 2>&1 | tee "$LOGS_DIR/e2e-local.log"
else
  npx playwright test --reporter=list,html,json 2>&1 | tee "$LOGS_DIR/e2e-local.log"
fi

echo
echo "日志/报告: $ARTIFACTS"
echo "  - Playwright HTML 报告: $ARTIFACTS/playwright-report"
echo "  - JSON 结果: $ARTIFACTS/results.json"
echo "  - 服务日志: $LOGS_DIR"
echo "  - 安全报告: $ARTIFACTS/security-report.json（仅运行 06 时生成）"
