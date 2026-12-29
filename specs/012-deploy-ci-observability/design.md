# Design: 部署、CI 卡口与可观测性（012-deploy-ci-observability）

> 父 [001](../001-backend-scope/README.md) · 依赖 [002](../002-backend-foundation/README.md)~[011](../011-notifications-admin-mcp/README.md) · 依据：接口稿 §4.1 配套 4~8、兼容性稿 §7/§8、DB §17、设计基线 §5/§6、`deploy/` 现有中间件编排。

## 目标与范围

把后端真正跑起来并让"违规进不了主干"：`backend/Dockerfile`、`deploy/docker-compose.yaml`（业务容器）+ `deploy/nginx.conf`、health 端点、`.github/workflows/backend-ci.yml` + `backend/scripts/ci-gates.py`、测试策略、日志/审计可观测、备份/限制说明、`.gitattributes`、本地开发步骤。

## 决策（O1~O16）

| # | 决策 |
| --- | --- |
| O1 | **同源双容器**：`frontend` 容器（nginx 1.27-alpine，静态 + 反代）+ `backend` 容器（`backend/Dockerfile`）；中间件仍用现有 `deploy/docker-compose.middleware.yaml`。**合并启动**：`docker compose -p mcp-rest-bridge -f docker-compose.middleware.yaml -f docker-compose.yaml --env-file .env up -d`（业务 compose 无独立网络；默认网络 = `mcp-rest-bridge_default`）。 |
| O2 | `backend/Dockerfile` 多阶段：`maven:3.9-eclipse-temurin-25` 构建（`mvn -B -ntp -DskipTests package`）→ `eclipse-temurin:25-jre` 运行（装 `curl` 供 healthcheck）；非 root 用户 `mcpbridge`；`WORKDIR /app`；`EXPOSE 8080`；`ENTRYPOINT java $JAVA_OPTS -jar /app/app.jar`；`JAVA_OPTS` 默认 `-XX:MaxRAMPercentage=75 -Duser.timezone=UTC`；`HEALTHCHECK CMD curl -fsS http://127.0.0.1:8080/readyz`。 |
| O3 | 业务 compose：`backend`（build ../backend，`env_file: .env`，挂卷 `artifact-data:/var/lib/mcpbridge/artifacts`，`depends_on` mysql/postgres(按 dialect 二选一不强制，用 `service_healthy` 条件? compose 只能写一个；定义只依赖 `redis` healthy + 让 Flyway 重试/启动失败重启 `restart: unless-stopped`)、`frontend`（nginx + `../../frontend/dist:/usr/share/nginx/html:ro`、`./nginx.conf:/etc/nginx/conf.d/default.conf:ro`、`ports: 80:80`、`depends_on: backend`）。`restart: unless-stopped`。 |
| O4 | **env**：`deploy/.env`（git 忽略）同时含中间件与后端键；扩展 `deploy/.env.example`：追加 `MCP_DB_DIALECT/MCP_DB_URL/MCP_DB_USERNAME/MCP_DB_PASSWORD/MCP_DB_POOL_MAX`、`MCP_REDIS_*`、`MCP_SESSION_STORE=redis`、`SNOWFLAKE_WORKER_ID`、`MCP_AUTH_MODE=jwt`、`MCP_JWT_SECRET`、`MCP_STORAGE_BACKEND=local`、`MCP_STORAGE_LOCAL_ROOT`、`SSRF_ALLOWED_PORTS`、`SERVER_PORT`、`MCP_LOG_LEVEL`、`MCP_NEGOTIATED_VERSION_TTL`、`MCP_ROOT_INIT_PASSWORD`、`SPRING_PROFILES_ACTIVE=prod`；`.env.example` 里旧的 `MCP_DB_TYPE/HOST/PORT/NAME` 注释**作废**，按 002 的 `MCP_DB_URL` 等为准。`MCP_DB_URL` 用服务名 `jdbc:mysql://mysql:3306/mcp_bridge?...connectionTimeZone=UTC...` 或 `jdbc:postgresql://postgres:5432/mcp_bridge`。`TZ=Asia/Shanghai` 只影响容器日志；应用存 UTC。 |
| O5 | `deploy/nginx.conf` 要点：`client_max_body_size 11m`；**`proxy_pass http://backend:8080;` 不带 URI**（不得改写路径）；公共头 `Host $host`、`X-Forwarded-Proto $scheme`、`X-Real-IP`、`X-Forwarded-For`；**不设置/不剥离任何 `Mcp-*` 头**（`Mcp-Method/Mcp-Name/Mcp-Session-Id/MCP-Session-Id/MCP-Protocol-Version` 原样透传，默认即透传，禁止加 `proxy_set_header` 覆盖）；`location = /mcp`、`= /admin/mcp`：`proxy_buffering off; proxy_cache off; proxy_read_timeout 3600s; proxy_send_timeout 3600s; proxy_http_version 1.1; proxy_set_header Connection "";`；`location = /sse`、`= /messages` 同样关缓冲/长超时；`location /artifacts/`：`proxy_read_timeout 300s`（不鉴权，签名在应用）；`location /api/`、`= /healthz`、`= /readyz`：`proxy_read_timeout 60s`；`location /`：`root /usr/share/nginx/html; try_files $uri $uri/ /index.html;`（前端 dist 由前端团队提供，不在本 spec）。TLS 由外层 LB 或额外 server 块终止；**prod 下 cookie Secure ⇒ 必须 https 对外**。 |
| O6 | **health 端点**（新增、不属 67 管理面接口、不套信封、无鉴权）：`GET /healthz` → 200 `{"status":"UP"}`（仅进程存活，不查依赖）；`GET /readyz` → DB `SELECT 1` + Redis `PING` + Flyway 校验通过 → 200 `{"status":"UP","checks":{"db":"UP","redis":"UP"}}`；任一失败 → 503 `{"status":"DOWN","checks":{...}}`；AuthFilter 白名单放行；nginx 反代。 |
| O7 | **CI**：`.github/workflows/backend-ci.yml`（push/PR）：`checkout@v4` → `setup-java@v4`（temurin 25，cache maven）→ `setup-python@v5` → `python backend/scripts/ci-gates.py` → `mvn -B -ntp verify`（matrix `MCP_TEST_DB: [mysql, postgresql]`；Testcontainers 用 runner 自带 Docker）；失败上传 surefire 报告；并发取消旧 run。 |
| O8 | **`backend/scripts/ci-gates.py`** 卡口（失败 exit 1 并逐条打印）：① 迁移脚本 `mysql/V*.sql` 与 `postgresql/V*.sql` 文件名/数量成对；② Mapper XML 禁词：**未带 `databaseId` 的 statement** 命中 `ON DUPLICATE KEY|ON CONFLICT|INSERT IGNORE|REPLACE INTO|DELETE\s+.*\s+LIMIT|GROUP_CONCAT|DATE_FORMAT|string_agg|to_char|ILIKE|JSON_EXTRACT|->>|@>|NULLS\s+(FIRST\|LAST)|RETURNING` 即失败（带 `databaseId` 的方言分支允许）；③ DDL 禁项：`FOREIGN KEY|CHECK\s*\(|CREATE INDEX.*WHERE|GENERATED ALWAYS|AUTO_INCREMENT|SERIAL\b`（`SERIAL` 词边界）命中 0；④ `harness/check_spec.py` exit 0；⑤ `backend/src` 搜 `TaskDecorator`、`@TableLogic` → 0；⑥ `*.sh` 无 CR（`\r`）；⑦ 源码/资源无真实密钥（匹配 `changeme` 只允许在 example；`MCP_JWT_SECRET` 不得出现硬编码）。 |
| O9 | **测试分层**（与各 spec 一致）：Unit（JUnit5+AssertJ+Mockito）；Integration（`@SpringBootTest` + Testcontainers：MySQL 8.0.36 / PG 16，`MCP_TEST_DB` 选择；WireMock 作上游）；Protocol（原始 HTTP：三形态×5 版本 + 管理面 MCP；SDK 客户端只做形一/二 happy path；**DSH 真机见 014**）；Security（A1/A3/R8/权限矩阵/CSRF/锁账号）；E2E 视觉**不在后端范围**：`harness/verify-e2e.sh`/`verify-visual.sh` 保持 exit 2（不造假）；`harness/verify-spec.sh`、`check_spec.py` 纳入 gates；**Apifox 双路见 015**，两者为独立验收、不混入 CI 自动化。 |
| O10 | **日志**：logback 输出 stdout，`%d{ISO8601} %-5level [%X{traceId:-}] %logger{36} - %msg%n`；`MCP_LOG_LEVEL` 控根；traceId 贯穿（002 F11）；不打印请求体/headers/凭据/arguments；异常日志过 `LogSanitizer`；启动日志打印生效的非密钥项（dialect、auth mode、storage backend、方言上限、workerId）与迁移版本。 |
| O11 | 可观测性**本期仅**：health 端点 + 结构化日志 + 审计表（`mcp_operation_log`/`mcp_agent_audit`）+ `X-Trace-Id`/`X-MCP-Effective-Version` 响应头；**不引入 Prometheus/OTel/Actuator**（docs 未要求；Operational NFR 见基线 U11 后续）。 |
| O12 | **多实例**：形二/形三无状态可横扩；**形一 SSE 会话需粘性路由**（nginx `ip_hash` 或上层 LB 会话保持；`POST /messages` 必须落到持有 SSE 流的实例）——`MCP_SESSION_STORE=redis` 只共享元数据与 TTL，不转发 SSE 帧；单实例可用 `memory`；`SNOWFLAKE_WORKER_ID` 每实例唯一；配置/用户/包更新经 Redis 广播；`MCP_SESSION_STORE=db` 表为兜底。 |
| O13 | **备份/运维**：DB 每日全量备份 + 增量（MySQL binlog / PG WAL 归档）；Redis 作缓存/会话（AOF 已开，可丢）；本地产物不备份（TTL 自清，可重新调用生成）；密钥只存 env/secret store，轮换需重启（JWT 轮换会使旧 token 失效）；cleanup 任务见 002；恢复演练：DB 恢复后 Flyway 校验 + `/readyz`。 |
| O14 | **`.gitattributes`**（U1）：`* text=auto eol=lf`、`*.sh text eol=lf`、`*.ps1 text eol=crlf`、`*.psd binary`、`*.png binary`、`*.jpg binary`、`*.jar binary`、`*.woff2 binary`。 |
| O15 | **本地开发**（U2/U3）：`docker compose -f deploy/docker-compose.middleware.yaml --env-file deploy/.env up -d`；`MCP_TEST_DB=mysql|postgresql`；`mvn -B -ntp spring-boot:run`（非 prod profile，`MCP_AUTH_MODE=dev` 或测试用 jwt）；测试用 Testcontainers（需要 Docker）；本机 MySQL 8.0.28 不作验收（必须 8.0.30+ / compose 8.0.36）。 |
| O16 | **用户手册「限制」**（阶段 0，写进 README/手册）：阶段 0 不可对外部署（dev 免鉴权）；能力（capabilities）握手后定格；形一会话绑定旧快照，形二/三新请求用新 bundle（DSH 按 `ttlMs` 缓存 `tools/list`，变更后等待/重连）；不推送变更（`listChanged:false`）；`resources`/`prompts` 本期不实现；内网 agent 拉不到本机/S3 产物时无兜底；上游默认 15s、不自动重试；`mcp.file_interface_enabled` 控制方言上限；限流仅阶段 3 管理面 MCP；数据面不限流。 |

## 验收（清单化）

- **镜像/编排**：`docker build backend` 成功；`docker compose ... up -d` 后 `frontend` 80 可访问、`backend` `/readyz` 200；中间件 healthy；`artifact-data` 卷落盘；容器非 root；重启后数据仍在。
- **nginx**：`curl -i http://host/mcp -H 'Mcp-Method: tools/list' ...` 命中形态三；`initialize` 命中形态二（**验证未剥头/未改路径**）；`GET /sse` 无缓冲（首事件即时）；`/admin/mcp` 达；`/artifacts/{id}?sig=` 直取；`/api/v1/**` 通；`/` 返回前端静态（或占位提示）。
- **health**：`/healthz` 不依赖 DB；停 Redis/DB 后 `/readyz` 503，恢复后 200；无鉴权。
- **CI**：`ci-gates.py` 对含违规的临时样本能失败（自测：成对缺失/禁词/硬编码密钥）；正常主干 exit 0；`mvn verify` 双库 matrix 绿；`check_spec.py` 绿。
- **测试分层**：各 spec 的验收用例可在 CI 中定位（surefire/failsafe 报告）；无 UI 假通过；e2e/visual 仍 exit 2 并记录。
- **多实例**：两实例不同 `SNOWFLAKE_WORKER_ID` 启动；配置广播同步；形一粘性说明与实际测试（同一实例）通过；形二/三任意实例。
- **日志/审计**：日志含 traceId；grep 不到凭据/arguments/密码；启动日志含生效配置（无密钥）；审计保留任务按 `log.retention_days`。
- **运维**：备份脚本/恢复步骤可执行（文档化命令）；密钥轮换步骤；`.gitattributes` 生效（`git check-attr`）。

## 不做 / 后续

- 前端构建与视觉/E2E（前端团队）；Prometheus/OTel/告警；K8s 清单（只保证 workerId/多实例可配）；自动发布流水线（镜像推送 registry）；数据库升级/回滚工具；S3 对象存储的部署；正式 SLO/压测（U11 后续）；审计归档到冷存储；DSH 真机（014）、Apifox 导入源（016）。
