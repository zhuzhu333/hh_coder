#!/bin/sh
# HH Coder App Runtime entrypoint.
#
# Responsibilities (see docker/app-runtime/README.md and docs/superpowers/plans/2026-12-25-app-studio-m1-tasks.md §5):
#   1. (root phase) Apply egress firewall: allow loopback/DNS/established/public,
#      reject private / link-local / metadata ranges. Best-effort: if iptables or
#      NET_ADMIN is unavailable, warn and continue without blocking startup.
#   2. (root phase) Prepare writable HOME/npm cache and the node_modules volume,
#      then drop privileges to the unprivileged `node` user.
#   3. (node phase) Sync dependencies: compare sha256(package.json + package-lock.json)
#      with node_modules/.hh-lock-hash; run `npm ci` (or `npm install` when no lock)
#      --no-audit --no-fund --prefer-offline on mismatch with a configurable timeout
#      (HH_INSTALL_TIMEOUT, default 300s). --prefer-offline only prefers cached
#      packages; npm still fetches on a cache miss.
#   4. (node phase) Start the Vite dev server: `npm run dev -- --host 0.0.0.0 --port $APP_PORT`.
#
# Environment:
#   APP_PORT                 container dev-server port (default 5173)
#   VITE_HMR_PORT            host preview port mapped to 5173; read by vite.config.ts for HMR clientPort
#   HH_EGRESS_MODE           public (default) | off/disabled/none (skip firewall, NOT recommended)
#   NPM_REGISTRY             optional npm registry override (e.g. https://registry.npmjs.org/)
#   HH_INSTALL_TIMEOUT       dependency install timeout (default 300s; accepts 300, 300s, 5m, 1h)
#   HH_WAIT_FOR_APP_SECONDS  how long to wait for /app/package.json at startup (default 15)
#   NPM_CONFIG_FETCH_RETRIES / _RETRY_MINTIMEOUT / _RETRY_MAXTIMEOUT / _RETRY_FACTOR /
#   _FETCH_TIMEOUT          npm network retry/timeout defaults (5 / 10000 / 60000 / 2 / 120000 ms);
#                           defined in the image ENV and re-defaulted here, overridable via -e
#
# The container is expected to start as root (image default) so that the firewall can
# be installed with --cap-add=NET_ADMIN and the node_modules volume can be prepared
# before dropping to `node`. If started directly as a non-root user, the root phase is
# skipped (firewall is not applied) and the script still tries to run the app.

set -u

APP_DIR="/app"
APP_USER="node"
APP_HOME="/home/node"
LOCK_HASH_FILE="$APP_DIR/node_modules/.hh-lock-hash"

log()  { printf '[app-runtime] %s\n' "$*"; }
warn() { printf '[app-runtime] WARN: %s\n' "$*" >&2; }
err()  { printf '[app-runtime] ERROR: %s\n' "$*" >&2; }

APP_PORT="${APP_PORT:-5173}"
HH_EGRESS_MODE="${HH_EGRESS_MODE:-public}"
HH_INSTALL_TIMEOUT="${HH_INSTALL_TIMEOUT:-300s}"
NPM_REGISTRY="${NPM_REGISTRY:-}"
VITE_HMR_PORT="${VITE_HMR_PORT:-}"

# ---------------------------------------------------------------------------
# Normalize / validate environment
# ---------------------------------------------------------------------------
case "$APP_PORT" in
  ''|*[!0-9]*) warn "invalid APP_PORT='$APP_PORT'; falling back to 5173"; APP_PORT=5173 ;;
esac
case "$HH_EGRESS_MODE" in
  public) ;;
  off|disabled|none) ;;
  *) warn "unknown HH_EGRESS_MODE='$HH_EGRESS_MODE'; treating as 'public' for safety"; HH_EGRESS_MODE=public ;;
esac
_TIMEOUT_NUM="${HH_INSTALL_TIMEOUT%[smh]}"
case "$_TIMEOUT_NUM" in
  ''|*[!0-9]*) warn "invalid HH_INSTALL_TIMEOUT='$HH_INSTALL_TIMEOUT'; falling back to 300s"; HH_INSTALL_TIMEOUT="300s" ;;
esac
if [ -n "$VITE_HMR_PORT" ]; then
  case "$VITE_HMR_PORT" in
    *[!0-9]*) warn "invalid VITE_HMR_PORT='$VITE_HMR_PORT'; ignoring it"; VITE_HMR_PORT="" ;;
  esac
fi

# npm network resilience: transient registry resets (ECONNRESET/ETIMEDOUT/5xx) have been
# observed during `npm ci` at container boot. Keep the same defaults as the image ENV
# (Dockerfile) here too, so they also apply if the image env is overridden/unset; an
# explicit `-e NPM_CONFIG_FETCH_RETRIES=...` from the caller always wins.
# `NPM_REGISTRY` / `NPM_CONFIG_REGISTRY` are not touched here: NPM_REGISTRY is exported
# to npm_config_registry further below, NPM_CONFIG_REGISTRY is passed through by npm.
export NPM_CONFIG_FETCH_RETRIES="${NPM_CONFIG_FETCH_RETRIES:-5}"
export NPM_CONFIG_FETCH_RETRY_MINTIMEOUT="${NPM_CONFIG_FETCH_RETRY_MINTIMEOUT:-10000}"
export NPM_CONFIG_FETCH_RETRY_MAXTIMEOUT="${NPM_CONFIG_FETCH_RETRY_MAXTIMEOUT:-60000}"
export NPM_CONFIG_FETCH_RETRY_FACTOR="${NPM_CONFIG_FETCH_RETRY_FACTOR:-2}"
export NPM_CONFIG_FETCH_TIMEOUT="${NPM_CONFIG_FETCH_TIMEOUT:-120000}"

# ---------------------------------------------------------------------------
# Egress firewall (root + NET_ADMIN only; best effort)
# ---------------------------------------------------------------------------
# DNS is allowed ONLY to the resolver(s) configured in /etc/resolv.conf:
#   * classic Docker (Linux) points /etc/resolv.conf at the embedded resolver
#     127.0.0.11, which is already covered by the loopback rules;
#   * Docker Desktop points /etc/resolv.conf at a private gateway address
#     (observed: 192.168.65.7), which the private-range REJECT rules would
#     otherwise block. Allowing only port 53 to that exact IP keeps DNS working
#     while still blocking PG/Redis/backend/other host services on the same IP.
emit_ipv4_rules() {
  cat <<'IPTABLES_EOF'
*filter
:OUTPUT ACCEPT [0:0]
-A OUTPUT -o lo -j ACCEPT
-A OUTPUT -d 127.0.0.0/8 -j ACCEPT
-A OUTPUT -m conntrack --ctstate ESTABLISHED,RELATED -j ACCEPT
IPTABLES_EOF
  if [ -r /etc/resolv.conf ]; then
    while read -r key ns _rest; do
      [ "$key" = "nameserver" ] || continue
      case "$ns" in
        ''|127.*|*[!0-9.]*) continue ;;
      esac
      printf -- '-A OUTPUT -d %s/32 -p udp --dport 53 -j ACCEPT\n' "$ns"
      printf -- '-A OUTPUT -d %s/32 -p tcp --dport 53 -j ACCEPT\n' "$ns"
    done < /etc/resolv.conf
  fi
  cat <<'IPTABLES_EOF'
-A OUTPUT -d 10.0.0.0/8 -j REJECT
-A OUTPUT -d 172.16.0.0/12 -j REJECT
-A OUTPUT -d 192.168.0.0/16 -j REJECT
-A OUTPUT -d 169.254.0.0/16 -j REJECT
-A OUTPUT -d 100.64.0.0/10 -j REJECT
-A OUTPUT -d 198.18.0.0/15 -j REJECT
-A OUTPUT -j ACCEPT
COMMIT
IPTABLES_EOF
}

emit_ipv6_rules() {
  cat <<'IP6TABLES_EOF'
*filter
:OUTPUT ACCEPT [0:0]
-A OUTPUT -o lo -j ACCEPT
-A OUTPUT -d ::1/128 -j ACCEPT
-A OUTPUT -m conntrack --ctstate ESTABLISHED,RELATED -j ACCEPT
IP6TABLES_EOF
  if [ -r /etc/resolv.conf ]; then
    while read -r key ns _rest; do
      [ "$key" = "nameserver" ] || continue
      case "$ns" in
        *:*) ;;
        *) continue ;;
      esac
      case "$ns" in
        *%*) continue ;;
      esac
      printf -- '-A OUTPUT -d %s/128 -p udp --dport 53 -j ACCEPT\n' "$ns"
      printf -- '-A OUTPUT -d %s/128 -p tcp --dport 53 -j ACCEPT\n' "$ns"
    done < /etc/resolv.conf
  fi
  cat <<'IP6TABLES_EOF'
-A OUTPUT -d fc00::/7 -j REJECT
-A OUTPUT -d fe80::/10 -j REJECT
-A OUTPUT -d ff00::/8 -j REJECT
-A OUTPUT -j ACCEPT
COMMIT
IP6TABLES_EOF
}

apply_egress_firewall() {
  if [ "$HH_EGRESS_MODE" != "public" ]; then
    warn "HH_EGRESS_MODE=$HH_EGRESS_MODE: egress firewall skipped; private/LAN/metadata ranges are NOT blocked"
    return 0
  fi
  if ! command -v iptables-restore >/dev/null 2>&1 || ! command -v iptables >/dev/null 2>&1; then
    warn "iptables is not installed; egress firewall NOT applied (public egress allowed, private ranges NOT blocked)"
    return 0
  fi

  # IPv4: allow loopback + DNS resolver(s) + replies to inbound preview connections,
  # reject private/LAN/metadata/CGNAT/benchmark ranges, allow the public internet.
  # iptables-restore is atomic: either the whole ruleset is applied or none of it is,
  # so a failure never leaves a half-configured firewall behind.
  if emit_ipv4_rules | iptables-restore -w 5; then
    log "egress firewall applied (HH_EGRESS_MODE=public): allow loopback/DNS(resolv.conf)/established/public; reject 10.0.0.0/8 172.16.0.0/12 192.168.0.0/16 169.254.0.0/16 100.64.0.0/10 198.18.0.0/15"
  else
    warn "iptables rules could not be applied (missing --cap-add=NET_ADMIN or kernel/iptables mismatch); egress firewall NOT applied - continuing without private-network isolation"
    return 0
  fi

  # IPv6: best effort. Only attempted when a global IPv6 address is actually present.
  if command -v ip >/dev/null 2>&1 && ip -6 addr show scope global 2>/dev/null | grep -q 'inet6'; then
    if command -v ip6tables-restore >/dev/null 2>&1 && emit_ipv6_rules | ip6tables-restore -w 5; then
      log "egress firewall applied for IPv6: allow DNS(resolv.conf); reject fc00::/7 fe80::/10 ff00::/8"
    else
      warn "IPv6 is enabled but IPv6 egress rules could not be applied; IPv6 private ranges may be reachable"
    fi
  fi
  return 0
}

# ---------------------------------------------------------------------------
# Root phase: firewall, permissions, drop privileges
# ---------------------------------------------------------------------------
if [ "$(id -u)" = "0" ]; then
  apply_egress_firewall

  export HOME="$APP_HOME"
  export npm_config_cache="$APP_HOME/.npm"
  export npm_config_update_notifier=false
  export npm_config_fund=false
  export npm_config_audit=false
  if [ -n "$NPM_REGISTRY" ]; then
    export npm_config_registry="$NPM_REGISTRY"
  fi

  # Writable HOME / npm cache for the unprivileged user.
  mkdir -p "$APP_HOME/.npm" "$APP_HOME/.cache" 2>/dev/null || true
  chown "$APP_USER:$APP_USER" "$APP_HOME" "$APP_HOME/.npm" "$APP_HOME/.cache" 2>/dev/null || true

  # Application root and the node_modules volume mountpoint.
  mkdir -p "$APP_DIR" 2>/dev/null || true
  mkdir -p "$APP_DIR/node_modules" 2>/dev/null || true
  if ! chown "$APP_USER:$APP_USER" "$APP_DIR/node_modules" 2>/dev/null; then
    warn "could not chown $APP_DIR/node_modules to '$APP_USER'; dependency install may fail"
  fi
  if [ -f "$LOCK_HASH_FILE" ] && ! chown "$APP_USER:$APP_USER" "$LOCK_HASH_FILE" 2>/dev/null; then
    warn "could not chown $LOCK_HASH_FILE to '$APP_USER'"
  fi

  # On Linux bind mounts created by the host/backend, /app may be owned by a different
  # uid than the container's node user (1000). On Windows Docker Desktop bind mounts
  # are world-writable, so this check passes and nothing is chowned. Only when the app
  # root is genuinely not writable as node do we repair ownership (never recursing into
  # the node_modules volume).
  if command -v setpriv >/dev/null 2>&1; then
    if ! setpriv --reuid="$APP_USER" --regid="$APP_USER" --init-groups -- test -w "$APP_DIR" 2>/dev/null; then
      warn "$APP_DIR is not writable by user '$APP_USER'; repairing ownership (top-level + existing app files, excluding node_modules)"
      chown "$APP_USER:$APP_USER" "$APP_DIR" 2>/dev/null || true
      find "$APP_DIR" -mindepth 1 -maxdepth 1 ! -name node_modules \
        -exec chown -R "$APP_USER:$APP_USER" {} + 2>/dev/null || true
    fi
  fi

  log "runtime starting: appDir=$APP_DIR port=$APP_PORT hmrHostPort=${VITE_HMR_PORT:-none} egressMode=$HH_EGRESS_MODE npmRegistry=${NPM_REGISTRY:-default}"

  # Marker so the re-executed node-user phase knows it was dropped by this script
  # (as opposed to the container being started directly as a non-root user).
  export HH_RUNTIME_DROPPED=1

  if command -v setpriv >/dev/null 2>&1; then
    exec setpriv --reuid="$APP_USER" --regid="$APP_USER" --init-groups -- "$0" "$@"
  elif command -v runuser >/dev/null 2>&1; then
    exec runuser -u "$APP_USER" -- "$0" "$@"
  else
    err "cannot drop privileges: neither setpriv nor runuser is available"
    exit 1
  fi
fi

# ---------------------------------------------------------------------------
# Node-user phase
# ---------------------------------------------------------------------------
if [ "${HH_RUNTIME_DROPPED:-}" != "1" ]; then
  warn "entrypoint was not started as root (uid=$(id -u)): egress firewall and node_modules volume ownership setup were skipped; run the container as root (image default) with --cap-add=NET_ADMIN for full isolation; npm install may fail if the node_modules volume is root-owned"
fi

cd "$APP_DIR" || { err "cannot enter $APP_DIR"; exit 1; }

if [ -z "${HOME:-}" ] || [ ! -w "${HOME:-/nonexistent}" ]; then
  export HOME="$APP_HOME"
fi
export npm_config_cache="${npm_config_cache:-$APP_HOME/.npm}"
export npm_config_update_notifier=false
export npm_config_fund=false
export npm_config_audit=false
if [ -n "$NPM_REGISTRY" ]; then
  export npm_config_registry="$NPM_REGISTRY"
fi
mkdir -p "$npm_config_cache" 2>/dev/null || true

# Wait briefly for the starter files: the backend writes the template before or
# while starting the container, so a few empty seconds at boot are tolerated.
WAIT_SECONDS="${HH_WAIT_FOR_APP_SECONDS:-15}"
case "$WAIT_SECONDS" in ''|*[!0-9]*) WAIT_SECONDS=15 ;; esac
waited=0
while [ ! -f "$APP_DIR/package.json" ] && [ "$waited" -lt "$WAIT_SECONDS" ]; do
  sleep 1
  waited=$((waited + 1))
done
if [ ! -f "$APP_DIR/package.json" ]; then
  err "$APP_DIR/package.json not found after ${WAIT_SECONDS}s; the app root must be mounted at $APP_DIR"
  exit 1
fi

# ---------------------------------------------------------------------------
# Dependency sync: sha256(package.json + package-lock.json) vs .hh-lock-hash
# ---------------------------------------------------------------------------
compute_dep_hash() {
  (
    cd "$APP_DIR" || exit 1
    if [ -f package-lock.json ]; then
      echo "lock=1"
      sha256sum package.json package-lock.json
    else
      echo "lock=0"
      sha256sum package.json
    fi
  ) | sha256sum | cut -d' ' -f1
}

DEP_HASH="$(compute_dep_hash 2>/dev/null || true)"
case "$DEP_HASH" in
  ''|*[!0-9a-f]*) err "failed to compute dependency hash for $APP_DIR/package.json"; exit 1 ;;
esac

CURRENT_HASH=""
if [ -f "$LOCK_HASH_FILE" ]; then
  CURRENT_HASH="$(tr -d '\r\n' < "$LOCK_HASH_FILE" 2>/dev/null || true)"
fi

if [ "$DEP_HASH" = "$CURRENT_HASH" ] && [ -d "$APP_DIR/node_modules" ]; then
  log "dependencies up to date (package.json+lock hash $DEP_HASH); skipping install"
else
  if [ -n "$CURRENT_HASH" ]; then
    log "dependency inputs changed (hash ${CURRENT_HASH} -> ${DEP_HASH}); syncing node_modules ..."
  else
    log "no dependency marker in node_modules volume; installing dependencies (hash $DEP_HASH) ..."
  fi

  if [ -f "$APP_DIR/package-lock.json" ]; then
    set -- npm ci
  else
    set -- npm install
  fi
  # --prefer-offline: reuse npm cache when present (faster node_modules rebuilds);
  # a cache miss still fetches from the registry, so cold installs keep working.
  set -- "$@" --no-audit --no-fund --prefer-offline

  if command -v timeout >/dev/null 2>&1; then
    timeout --signal=TERM --kill-after=10 "$HH_INSTALL_TIMEOUT" "$@"
    install_rc=$?
  else
    "$@"
    install_rc=$?
  fi

  if [ "$install_rc" -ne 0 ]; then
    if [ "$install_rc" -eq 124 ] || [ "$install_rc" -eq 137 ]; then
      err "dependency installation timed out after $HH_INSTALL_TIMEOUT ($1 $2); increase HH_INSTALL_TIMEOUT, configure NPM_REGISTRY or check network egress"
    else
      err "dependency installation failed (exit $install_rc; command: $*)"
    fi
    exit 1
  fi

  if ! printf '%s\n' "$DEP_HASH" > "$LOCK_HASH_FILE" 2>/dev/null; then
    warn "dependencies installed, but the dependency hash marker could not be written to $LOCK_HASH_FILE"
  fi
  log "dependencies installed (package.json+lock hash $DEP_HASH)"
fi

# ---------------------------------------------------------------------------
# In-container HMR port bridge (optional, best effort)
#
# A browser outside the container reaches the dev server through the host preview
# port (host VITE_HMR_PORT -> container APP_PORT), so vite.config.ts points the HMR
# client at VITE_HMR_PORT. A browser *inside* the container (console-check.mjs on
# http://127.0.0.1:5173) would then try ws://127.0.0.1:<VITE_HMR_PORT>/ and fail,
# which shows up as noisy console errors / failed requests in the platform's
# app_console tool. A tiny TCP bridge on 127.0.0.1:VITE_HMR_PORT -> 127.0.0.1:APP_PORT
# lets in-container checks reach the same HMR WebSocket and keeps them clean.
# ---------------------------------------------------------------------------
if [ -n "$VITE_HMR_PORT" ] && [ "$VITE_HMR_PORT" != "$APP_PORT" ]; then
  node -e '
    const net = require("node:net");
    const listenPort = Number(process.argv[1]);
    const targetPort = Number(process.argv[2]);
    const server = net.createServer((client) => {
      const upstream = net.connect({ host: "127.0.0.1", port: targetPort });
      client.on("error", () => { try { upstream.destroy(); } catch {} });
      upstream.on("error", () => { try { client.destroy(); } catch {} });
      client.on("close", () => { try { upstream.destroy(); } catch {} });
      upstream.on("close", () => { try { client.destroy(); } catch {} });
      client.pipe(upstream);
      upstream.pipe(client);
    });
    server.on("error", (error) => {
      console.error("[app-runtime] WARN: in-container HMR bridge on 127.0.0.1:" + listenPort + " unavailable: " + error.message);
      process.exit(0);
    });
    server.listen(listenPort, "127.0.0.1", () => {
      console.log("[app-runtime] in-container HMR bridge 127.0.0.1:" + listenPort + " -> 127.0.0.1:" + targetPort);
    });
  ' "$VITE_HMR_PORT" "$APP_PORT" &
  sleep 0.3
fi

# ---------------------------------------------------------------------------
# Start the dev server (HMR WebSocket shares the dev-server port; the host maps
# VITE_HMR_PORT -> container 5173 and vite.config.ts points the HMR client at it).
# ---------------------------------------------------------------------------
log "starting dev server: npm run dev -- --host 0.0.0.0 --port $APP_PORT"
exec npm run dev -- --host 0.0.0.0 --port "$APP_PORT"
