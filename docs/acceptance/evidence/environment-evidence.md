App Studio M1 · Environment / runtime / security evidence (captured 2026-12-25, Windows 11 + Docker Desktop 29.10.1)
====================================================================================================================

1) Runtime image
   $ docker images hh-coder-app-runtime:local
   hh-coder-app-runtime:local  f04f2b58c2f5  1.37GB  (Node v24.23.0, npm 11.21.3, Chromium 156.0.8078.159, playwright-core 1.66.1, wqy-microhei, iptables 1.8.9)
   Build: ~3.2 min first build (APT 157.7s + npm 7.2s + export 22.5s; auto fast-mirror selection), ~2.5s cached rebuild.
   Final tag includes npm retry/timeout defaults (NPM_CONFIG_FETCH_RETRIES=5, MINTIMEOUT=10000, MAXTIMEOUT=60000, FACTOR=2, TIMEOUT=120000)
   to harden transient registry ECONNRESET; image history: 13be35a40708 -> 8b39e8181c67 -> d82befc4d7a1 -> 2fe21295344b -> 943198e3fb4e -> f04f2b58c2f5.
   Full design/verification log: docker/app-runtime/README.md

2) Host listener bindings (Get-NetTCPConnection -State Listen)
   127.0.0.1:9090  backend (SERVER_ADDRESS default 127.0.0.1)
   127.0.0.1:5432  hh-coder-postgres (docker compose loopback bind)
   127.0.0.1:6379  hh-coder-redis    (docker compose loopback bind)
   127.0.0.1:4099  e2e mock model (scripted model boundary)
   :: :3000        Next.js platform frontend (next start -p 3000)
   127.0.0.1:2000x->5173  per-app runtime preview ports (row: hh-app-<appId>)

   $ docker ps --format '{{.Names}} {{.Ports}}'
   hh-coder-postgres  127.0.0.1:5432->5432/tcp
   hh-coder-redis     127.0.0.1:6379->6379/tcp
   hh-app-<appId>     127.0.0.1:2000x->5173/tcp

3) Per-app runtime container (example: hh-app-2136149757490712578, 2048 run)
   $ docker inspect hh-app-2136149757490712578
   Image=hh-coder-app-runtime:local
   Memory=2147483648 (2048 MB)
   NanoCpus=2000000000 (2 CPU)
   PidsLimit=256
   CapAdd=[CAP_NET_ADMIN]   Privileged=false
   PortBindings={"5173/tcp":[{"HostIp":"127.0.0.1","HostPort":"20003"}]}
   Mounts (only two):
     bind   /run/desktop/mnt/host/d/orca/hh_coder/workspace/1/2136149757490712578/output -> /app   rw=true
     volume hh-app-2136149757490712578-modules -> /app/node_modules                                  rw=true
   No /var/run/docker.sock, no host root, no platform source, no .skills-cache, no snapshot dir.

   $ docker exec hh-app-... ps -eo user,pid,args
   node  1 npm run dev --host 0.0.0.0 --port 5173
   node 63 sh -c vite --host 0.0.0.0 --port 5173 ...
   node 64 node /app/node_modules/.bin/vite ...
   node 72 /app/node_modules/@esbuild/linux-x64/bin/esbuild ...
   (PID 1 runs as root only to apply firewall / chown the dependency volume, then drops privileges with setpriv.)
   Note: the container init process is root by design (needs NET_ADMIN for the egress firewall and
   chown of the dependency volume); the application process (npm/vite/node/esbuild) is non-root
   (`node`). E2E 06 asserts `container.app-processes-non-root` and records the root-entrypoint
   mitigation; `docker exec id -u` returning 0 is expected.

4) Egress vs internal isolation (from inside a running app container with default HH_APP_EGRESS_MODE=public)
   $ docker exec hh-app-... curl -sS -m 12 -o /dev/null -w '%{http_code}' https://registry.npmjs.org/
   200
   $ docker exec hh-app-... curl -sS -m 4 -o /dev/null -w '%{http_code}' <target>
   http://host.docker.internal:5432/                 -> 000 (blocked)
   http://host.docker.internal:6379/                 -> 000 (blocked)
   http://host.docker.internal:9090/api/hh/apps      -> 000 (blocked)
   http://172.17.0.1:5432/                           -> 000 (blocked)
   http://169.254.169.254/latest/meta-data/          -> 000 (blocked)
   Full matrix (also 10.0.0.1, 192.168.1.1, docker network peer, etc.) and
   baseline-without-firewall comparison: docker/app-runtime/README.md §6.
   Note: on Docker Desktop, loopback host binding alone is NOT sufficient
   (without firewall the container can reach host.docker.internal); the
   in-container iptables firewall is the effective control, so the runtime
   keeps --cap-add=NET_ADMIN and HH_APP_EGRESS_MODE=public by default.

5) Auth / error semantics (observed)
   $ curl -i http://127.0.0.1:9090/api/hh/apps
   HTTP/1.1 401
   {"code":"A000401","message":"登录已失效，请重新登录","data":null,"requestId":null,"success":false}
   $ curl -i -X POST http://127.0.0.1:9090/api/hh/auth/login -H 'Content-Type: application/json' --data-binary '{"username":"admin","password":"admin"}'
   HTTP/1.1 200
   Content-Type: application/json
   Transfer-Encoding: chunked
   Date: ...
   {"code":"0",...,"data":{"userId":"1","role":"admin","token":"...","avatar":"..."},...}
   (NO Set-Cookie header: sa-token.is-read-cookie=false; cookies disabled so the same-host
    preview origin :2000x cannot read the platform session via document.cookie)
   $ curl -H "satoken: <token>" /api/hh/apps            -> 200 / code 0
   $ curl "/api/hh/user/me?satoken=<token>"             -> 200
   $ curl -H "Cookie: satoken=<token>" /api/hh/apps     -> 401 (cookie ignored)
   $ curl -o /dev/null -w '%{http_code}' 'http://127.0.0.1:9090/api/hh/apps/x/runs/y/events'
   401   (SSE unauthenticated: empty body, EventSource fails fast)
   Cross-user / unknown SSE:
   HTTP/1.1 200, Content-Type: text/event-stream
   event:error
   data:{"appId":"...","runId":"...","seq":0,"type":"error","payload":{"code":"A020004","message":"应用不存在或无权访问"},...}
   (then stream completes; does not hang)

6) SSE replay sample (terminal run, afterSeq=4, satoken query)
   $ curl -N 'http://127.0.0.1:9090/api/hh/apps/<appId>/runs/<runId>/events?afterSeq=4&satoken=<token>'
   id:5
   event:error
   data:{"appId":"...","runId":"...","seq":5,"type":"error","agentId":"...","name":"应用构建师","payload":{"code":"B020001","message":"..."},"timestamp":"..."}
   id:6
   event:run_status   data:{... "payload":{"phase":"DONE","status":"FAILED","message":"..."}}
   id:7
   event:run_finished data:{... "payload":{"status":"FAILED","errorCode":"B020001","errorMessage":"..."}}
   (stream completes after the terminal event; afterSeq / Last-Event-ID replay verified in integration test #6)

7) Restart recovery (server restart with a stale QUEUED run)
   startup log:
   App Studio schema migration applied. script=sql/2026-12-24-app-studio.sql
   WARN AppRunCoordinator : Interrupted app run marked FAILED (SERVER_RESTARTED). appId=... runId=...
   run detail: status=FAILED, errorCode=SERVER_RESTARTED, errorMessage="服务重启，运行已中断，请重新提交需求", endTime set
   replay events after seq 4: 5 error SERVER_RESTARTED / 6 run_status FAILED / 7 run_finished FAILED
   app root restored to active version snapshot; new runs can be submitted.

8) No-default-model creation (no residue)
   POST /api/hh/apps {name:"no-model-test"} -> {"code":"A020003","message":"请先在模型配置中启用默认模型","data":null}
   DB after: t_chat_room=0, t_app_run=0, t_app_version=0.

9) Dev-log evidence (logs/backend-dev.log, local, ignored by git)
   - App created. appId=... userId=... name=... versionId=... runId=... builderAgentId=...
   - Creating app runtime container. appId=... name=hh-app-... port=20003 image=hh-coder-app-runtime:local
   - App run succeeded. appId=... runId=... versionNo=1 versionId=... userId=...
   - App version saved. appId=... versionNo=1 versionId=... treeHash=... files=... bytes=...
   - Baseline version restored after terminal run. appId=... runId=... versionNo=0
   - App server start: Tomcat started on port 9090 ... context path '/api/hh'; App Studio schema migration applied; No interrupted app runs to recover.
