# HH Coder App Runtime image (M1)
#
# A long-lived Node 24 sandbox that runs generated Vite + React + TypeScript
# applications and provides headless Chromium for console/page-error checks and
# screenshots. One container is started per APP room by the backend; the app
# source root is bind-mounted at /app and node_modules lives in a per-app named
# volume at /app/node_modules.
#
# Build from the repository root:
#   docker build -t hh-coder-app-runtime:local docker/app-runtime
#
# Base image: prefers the public ECR mirror of the official Node 24 bookworm-slim
# image (already present on the local Docker Desktop). Override when needed:
#   docker build --build-arg BASE_IMAGE=node:24-bookworm-slim -t hh-coder-app-runtime:local docker/app-runtime
#
# Runtime contract: see docker/app-runtime/README.md

ARG BASE_IMAGE=public.ecr.aws/docker/library/node:24-bookworm-slim
FROM ${BASE_IMAGE}

# Pinned headless-browser driver used by console-check.mjs / screenshot.mjs /
# check.mjs / interact.mjs.
# (System Chromium is installed from Debian; playwright-core drives it via CDP,
# so no Playwright browser download is needed and the image stays reproducible.)
ARG PLAYWRIGHT_CORE_VERSION=1.66.1

# Optional Debian mirror override (e.g. --build-arg APT_MIRROR=http://mirrors.cloud.tencent.com/debian).
# Use http:// URLs here: the base image has no system CA bundle until ca-certificates is
# installed, so apt cannot verify HTTPS mirrors before that step.
# When empty, the build probes a few well-known mirrors and picks the first one that
# is actually fast from this build host (fast in mainland China / CI), falling back
# to deb.debian.org.
ARG APT_MIRROR=""
ARG APT_SECURITY_MIRROR=""

ENV DEBIAN_FRONTEND=noninteractive \
    PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1 \
    CHROMIUM_PATH=/usr/bin/chromium \
    HOME=/home/node \
    npm_config_update_notifier=false \
    npm_config_fund=false \
    npm_config_audit=false

# System packages:
#   chromium + fonts  -> headless browser for console-check.mjs / screenshot.mjs / check.mjs / interact.mjs
#   iptables/iproute2 -> egress firewall (applied by entrypoint.sh when run with --cap-add=NET_ADMIN)
#   curl              -> outbound connectivity checks / app tooling
#   procps, util-linux, netcat-openbsd -> process inspection, privilege drop (setpriv), diagnostics
#
# Network notes:
#   * deb.debian.org can be very slow or return transient 502s from some networks (observed
#     at ~300 KB/s in mainland China). We therefore probe candidate mirrors and pick a fast
#     one; override explicitly with --build-arg APT_MIRROR=... if needed.
#   * A failed apt install is retried once with --fix-missing; already-downloaded .debs stay
#     in /var/cache/apt/archives, so a transient 502 only re-fetches the missing packages.
RUN set -eux; \
    if [ -z "$APT_MIRROR" ]; then \
      for m in \
        http://mirrors.tuna.tsinghua.edu.cn/debian \
        http://mirrors.cloud.tencent.com/debian \
        http://mirrors.ustc.edu.cn/debian \
        http://repo.huaweicloud.com/debian \
        http://mirrors.aliyun.com/debian \
        http://deb.debian.org/debian; do \
        if node -e 'const u=process.argv[1];const t=Date.now();fetch(u,{signal:AbortSignal.timeout(6000)}).then(r=>r.arrayBuffer()).then(b=>{const kb=b.byteLength/1024/((Date.now()-t)/1000);process.exit(kb>1500?0:1)}).catch(()=>process.exit(1))' "$m/dists/bookworm/main/binary-amd64/Packages.gz"; then \
          APT_MIRROR="$m"; break; \
        fi; \
      done; \
    fi; \
    if [ -z "$APT_MIRROR" ]; then APT_MIRROR="http://deb.debian.org/debian"; fi; \
    if [ -z "$APT_SECURITY_MIRROR" ]; then APT_SECURITY_MIRROR="${APT_MIRROR%/debian}/debian-security"; fi; \
    echo "APT mirror: $APT_MIRROR (security: $APT_SECURITY_MIRROR)"; \
    printf 'Types: deb\nURIs: %s\nSuites: bookworm bookworm-updates\nComponents: main\nSigned-By: /usr/share/keyrings/debian-archive-keyring.gpg\n\nTypes: deb\nURIs: %s\nSuites: bookworm-security\nComponents: main\nSigned-By: /usr/share/keyrings/debian-archive-keyring.gpg\n' \
      "$APT_MIRROR" "$APT_SECURITY_MIRROR" > /etc/apt/sources.list.d/debian.sources; \
    apt-get update; \
    apt-get install -y --no-install-recommends -o Acquire::Retries=4 \
      ca-certificates chromium curl fonts-dejavu-core fonts-liberation fonts-wqy-microhei \
      iptables iproute2 netcat-openbsd procps util-linux \
      || { echo "apt install hit a transient error, retrying missing packages..."; sleep 3; apt-get install -y --no-install-recommends --fix-missing -o Acquire::Retries=6 \
        ca-certificates chromium curl fonts-dejavu-core fonts-liberation fonts-wqy-microhei \
        iptables iproute2 netcat-openbsd procps util-linux; }; \
    rm -rf /var/lib/apt/lists/* /var/cache/apt/archives/*.deb; \
    command -v chromium >/dev/null; \
    command -v setpriv >/dev/null; \
    command -v iptables-restore >/dev/null

# Runtime helper tooling: playwright-core is resolved by the scripts in /opt/app-runtime.
RUN mkdir -p /opt/app-runtime \
 && cd /opt/app-runtime \
 && printf '%s\n' '{"name":"hh-coder-app-runtime-tools","private":true,"version":"1.0.0"}' > package.json \
 && npm install --no-audit --no-fund "playwright-core@${PLAYWRIGHT_CORE_VERSION}" \
 && npm cache clean --force \
 && rm -rf /root/.npm /tmp/*

# npm network resilience defaults (runtime `npm ci`/`npm install` inside the container).
# Transient registry connection resets (ECONNRESET / ETIMEDOUT / 5xx) have been observed
# in this environment when the runtime container boots and runs `npm ci`; npm retries
# these automatically with exponential backoff. Overridable per container via `-e`.
# NOTE: this ENV block intentionally lives AFTER the heavy apt / playwright layers so
# changing npm retry policy rebuilds only the cheap tail layers (cached rebuild ~seconds).
ENV NPM_CONFIG_FETCH_RETRIES=5 \
    NPM_CONFIG_FETCH_RETRY_MINTIMEOUT=10000 \
    NPM_CONFIG_FETCH_RETRY_MAXTIMEOUT=60000 \
    NPM_CONFIG_FETCH_RETRY_FACTOR=2 \
    NPM_CONFIG_FETCH_TIMEOUT=120000

# Entrypoint + verification scripts (LF line endings enforced defensively).
COPY entrypoint.sh console-check.mjs screenshot.mjs check.mjs interact.mjs /opt/app-runtime/
RUN sed -i 's/\r$//' /opt/app-runtime/entrypoint.sh \
 && sed -i 's/\r$//' /opt/app-runtime/console-check.mjs \
 && sed -i 's/\r$//' /opt/app-runtime/screenshot.mjs \
 && sed -i 's/\r$//' /opt/app-runtime/check.mjs \
 && sed -i 's/\r$//' /opt/app-runtime/interact.mjs \
 && chmod 0755 /opt/app-runtime/entrypoint.sh /opt/app-runtime/console-check.mjs /opt/app-runtime/screenshot.mjs \
      /opt/app-runtime/check.mjs /opt/app-runtime/interact.mjs \
 && mkdir -p /app /home/node/.npm /home/node/.cache \
 && chown -R node:node /home/node

WORKDIR /app
EXPOSE 5173

# The container starts as root so entrypoint.sh can:
#   - apply the egress firewall (needs --cap-add=NET_ADMIN; best-effort, never blocks startup),
#   - chown the node_modules volume to `node`,
#   - then drop privileges to the unprivileged `node` user and run the app there.
# The backend never passes --user=root to the app process; `docker exec` commands
# (npm run build, console-check, screenshot, check, interact) run as root inside the
# container by default, while the dev server and npm install run as `node`.
ENTRYPOINT ["/opt/app-runtime/entrypoint.sh"]
