# Implementation Notes: 部署、CI 卡口与可观测性（012）

> [README](./README.md) · [design.md](./design.md) · [requirements.md](./requirements.md) · [tasks.md](./tasks.md)
>
> **状态：complete（Round 19，2026-12-29）**。T-O1~T-O6、T-O8、T-O9 已实现并实测（Round 12：镜像/compose/nginx D9/health/日志/ci-gates/手册/gitattributes；Round 13：双实例+配置广播+形一粘性、MySQL 备份恢复演练）；T-O7 已于 Round 19 在 GitHub Actions 真机完成（PR #1 双库全绿、违规 PR #2 gates 红灯，见下）。

## 0. 文档摘要

| 文件 | 采用点 |
| --- | --- |
| docs/前后端交互接口设计.md | §4.1 配套 4~8（nginx 反代/health/CI/备份） |
| docs/数据库兼容性评估.md | §7/§8（双库 matrix、迁移校验） |
| docs/数据库设计.md | §17 验收、§12.1 env 键、§15 清理、§11 备份 |
| docs/设计基线.md · 设计决策记录 | O16 限制、D9 反代、U11 后续 |

## 落地实现（Round 12）

### A. 镜像 / 编排 / nginx（T-O1~T-O3）

- **`backend/Dockerfile` + `.dockerignore`**：`maven:3.9-eclipse-temurin-25` 构建（`mvn -B -ntp -DskipTests package`）→ `eclipse-temurin:25-jre`；安装 `curl`；非 root `mcpbridge`（uid 10001，`HOME=/app`）；`WORKDIR /app`、`EXPOSE 8080`、`VOLUME /var/lib/mcpbridge/artifacts`、`HEALTHCHECK ... curl /readyz`、`JAVA_OPTS=-XX:MaxRAMPercentage=75 -Duser.timezone=UTC`、`ENTRYPOINT sh -c exec java $JAVA_OPTS -jar /app/app.jar`。
- **`deploy/docker-compose.yaml`**：`backend`（build `../backend`、`env_file: .env`、`artifact-data` 卷、`depends_on redis service_healthy`、`restart: unless-stopped`、本机映射 `${BACKEND_PORT:-8080}:8080`）+ `frontend`（`nginx:1.27-alpine`、`./nginx.conf`、`./frontend-dist` 占位静态页、`${FRONTEND_PORT:-80}:80`）。
- **`deploy/.env.example`** 重写：中间件 + 后端共 27 个后端键（21 个生效 + S3 预留 6 个；016 追加 3 个 Apifox 可选键后为 30），`SPRING_PROFILES_ACTIVE=prod` + `MCP_AUTH_MODE=jwt` 默认；口令/密钥均 `changeme*` 占位；删除已作废的 `MCP_DB_TYPE/HOST/PORT/NAME` 段。**修复既有缺陷**：`docker-compose.middleware.yaml` 的 redis healthcheck 使用容器内 `$REDIS_PASSWORD` 但未注入该环境变量（始终 unhealthy）→ 增 `REDIS_PASSWORD`。
- **`deploy/nginx.conf`**：`proxy_pass http://backend:8080;`（无 URI，不改写路径）；公共头 Host/X-Real-IP/X-Forwarded-For/X-Forwarded-Proto；**不设置/不剥离任何 `Mcp-*` 头**；`= /mcp`、`= /admin/mcp`、`= /sse`、`= /messages` 关缓冲/缓存 + 3600s 超时 + `Connection ""`（并重复公共头，避免 location 覆盖继承）；`/artifacts/` 300s；`/api/`、`/healthz`、`/readyz` 60s；`/` 静态回退；`client_max_body_size 11m`。
- **实测（Docker 29.9.3 / compose v5.7.0）**：镜像构建成功；合并启动 `-p mcp-rest-bridge -f docker-compose.middleware.yaml -f docker-compose.yaml --env-file .env up -d mysql redis backend frontend` → mysql/redis/backend healthy、frontend up；backend 迁移到 v5 并日志 `Database migration version: 5`；`/healthz`/`/readyz` 直连与经 nginx 均 200；`docker exec id` → `uid=10001(mcpbridge)`；重启 backend 后服务数据与 `artifact-data` 卷内文件仍在。
- **D9 实测（正例）**：经 nginx `POST /mcp` `initialize` → 形态二 `protocolVersion=2025-06-18`/`serverInfo=mcp-rest-bridge`；modern `tools/list`（`MCP-Protocol-Version: 2026-07-28` + `Mcp-Method`）→ 形态三 `resultType=complete`；`/admin/mcp` `server/discover` → `supportedVersions=["2026-07-28"]`；`GET /sse` 200 `text/event-stream`，首事件 `event:endpoint` **23ms**；`/artifacts/12345?sig=bad` 到达应用（404，非 nginx 404 页）；`/` 占位页 200；`/api/v1/auth/me`、`/api/v1/services` 经 nginx 正常。
- **D9 反例**：临时 nginx 配置剥 `Mcp-Method` → 形态三 400 `-32020`；把 `/mcp` 改写成 `/mcp/` → 404 JSON；证明当前配置避免了这两类静默失效。
- **prod+jwt 启动**：`.env` 切 `MCP_AUTH_MODE=jwt` + `SPRING_PROFILES_ACTIVE=prod` 重建 backend → healthy；`/healthz`/`/readyz` 200；无 token `/api/v1/auth/me` 401 信封、`/mcp` 401 `-32001`；启动日志 `authMode=jwt, prodProfile=true, ..., logLevel=INFO, ssrfAllowedPorts=[80, 443], negotiatedVersionTtl=PT24H`；root 用引导口令登录 200（`mustChangePassword=true`）。测试后 `down -v` 并清理 ignored `.env`。

### B. health 与日志（T-O4/T-O5）

- 新增 `ReadinessService` + `HealthController`：`GET /healthz` → 200 `{"status":"UP"}`（不触依赖）；`GET /readyz` → DB `SELECT 1` + Redis `PING`（须 PONG）+ Flyway `validate()`，全 UP 200 / 任一失败 503，`checks` 仅 UP/DOWN（`db/redis/flyway`），不暴露异常细节；两者在 `/api/v1` 与管理面信封之外，dev/jwt 均无需凭据。
- `logback-spring.xml`：单 stdout appender，`%d{ISO8601} %-5level [%X{traceId:-}] %logger{36} - %msg%n`；`application.yml` 增加 `logging.level.root: ${MCP_LOG_LEVEL:INFO}`（此前 `MCP_LOG_LEVEL` 只校验未生效）。
- `StartupGuard` 启动摘要追加 `logLevel/ssrfAllowedPorts/negotiatedVersionTtl`；`FlywayConfig` 增 `ApplicationRunner` 打印 `Database migration version: 5`（只打版本，无连接信息）。
- 测试：`ReadinessServiceTest`（5：全 UP；全 DOWN 时 health 仍 UP/ready DOWN；DB 单独失败；Redis 失败或非 PONG；Flyway 失败）；`HealthControllerTest`（200/503 与无信封）；`LoggingContractTest`（2：logback pattern + root level env；traceId 进入 MDC 日志事件且请求后清除）；`HealthIntegrationTest`（dev：200、无信封、`X-Trace-Id` 回显）；`HealthJwtIntegrationTest`（jwt 模式无需凭据）。全部 MySQL 通过；PostgreSQL 随全量回归通过。

### C. CI 卡口与工作流（T-O6/T-O7）

- `backend/scripts/ci-gates.py`：① 迁移成对；② Mapper XML 语句无 `databaseId` 时禁方言词（ON DUPLICATE KEY/ON CONFLICT/INSERT IGNORE/REPLACE INTO/DELETE…LIMIT/GROUP_CONCAT/DATE_FORMAT/string_agg/to_char/ILIKE/JSON_EXTRACT/->>/@>/NULLS FIRST|LAST/RETURNING）；③ 迁移 DDL 禁 FK/CHECK/CREATE INDEX…WHERE/GENERATED ALWAYS/AUTO_INCREMENT/SERIAL；④ `backend/src` 禁 `TaskDecorator`/`@TableLogic`；⑤ `*.sh` 无 CR；⑥ 生产源码/资源 + deploy（排除 `*.example` 与 `.md`）无 `changeme`、无硬编码 `MCP_JWT_SECRET`、无私钥块；⑦ `harness/check_spec.py`。
- `--self-test`：对每类违规样本断言被拒绝（含 changeme、数据库 `databaseId` 分支不误报、干净基线 0 违规）；`--root` 可指向其他 checkout。正常主干 exit 0。
- 过程修正：原 `AsyncConfig`/`TenantContext` 注释含字面 `TaskDecorator` 导致卡口失败 → 改为 "task decorator"（无语义变化）；`deploy/docker-compose.yaml` 注释中的 `changeme` 改为“占位口令/密钥”；`deploy/README.md` 等 `*.md` 说明文字不参与 changeme 检查。
- `.github/workflows/backend-ci.yml`：`gates` job（`--self-test` + gates）→ `test` job（matrix `MCP_TEST_DB: [mysql, postgresql]`，setup-java temurin 25 + maven cache，`mvn -B -ntp verify`，失败上传 surefire/failsafe 报告与 `*.log`），`concurrency` 取消旧 run；YAML 以 PyYAML 解析通过。**未在 GitHub 实际触发**（本会话不 commit/push，无法做“CI 绿/违规 PR 红”验证）；本地等价命令：gates + 双库 `mvn verify` 全绿。

### D. 运维手册与 gitattributes（T-O9 部分）

- `deploy/README.md`：部署/本地开发/健康检查/nginx D9/多实例粘性示例/备份恢复与演练步骤/密钥轮换/O16 七条限制/CI 命令。
- `.gitattributes`：`* text=auto eol=lf`、`*.sh eol=lf`、`*.ps1 eol=crlf`、`*.psd/*.png/*.jpg/*.jar/*.woff2 binary`；`git check-attr` 实测生效。
- 实测 `harness/verify-e2e.sh`、`verify-visual.sh` 仍 exit 2（未集成，不造假）。

## Round 13 实测（T-O8/T-O9）

- **双实例**：同 MySQL/Redis 起 `mcpbridge-backend-1/2`（`SNOWFLAKE_WORKER_ID=1/2`，镜像 `mcp-rest-bridge-backend:local`），均 healthy；日志/Redis 租约分别 `mcp:worker:1`、`mcp:worker:2`。
- **配置广播**：实例 1 `PUT /api/v1/configs` 设 GLOBAL `mcp.file_interface_enabled=false` → 实例 2 在 **86ms** 内 `initialize(2025-06-18)` 的 `X-MCP-Effective-Version` 由 2025-06-18 变 2025-03-26（远小于 60s TTL）；实例 1 自身 15ms；GET 实例 2 显示 `globalValue=false/effectiveValue=false`；重置 true 后实例 2 14ms 恢复 2025-06-18。
- **形二/三任意实例**：modern `tools/list` 在两实例均 200 + `resultType=complete`。
- **形一粘性**：`ip_hash` upstream（`mcpbridge-backend-1/2`）下，`GET /sse` → endpoint + `POST /messages` 202 → SSE 收到 initialize result（serverInfo 正确）；反例把 `/sse` 路由到 backend-1、`/messages` 路由到 backend-2（非粘性）→ POST 404 `{"error":{"code":-32004,"message":"Session not found"}}` 且无 SSE 消息。说明 `MCP_SESSION_STORE=redis` 只共享元数据、不转发 SSE，形一必须粘性。
- **MySQL 恢复演练**：经实例 1 建标记服务 → `docker exec ... mysqldump --single-transaction --routines --triggers --events`（32,818 字节，含 `mcp_service` INSERT）→ 删除标记（`/api/v1/services?keyword=restore` 为空）→ 还原 dump → 两实例均查到 `Restore Svc`，两实例 `/readyz` 200（db/redis/flyway 全 UP），`flyway_schema_history` 成功记录 5。PostgreSQL 的 `pg_dump`/WAL 步骤写入手册，未做 PG 演练。
- 测试后已清理：删除 `mcpbridge-backend-1/2`、`d8-sticky`、`d8-nonsticky` 容器，`compose down -v`，删除 ignored `.env` 与手工创建的 `mcp-rest-bridge_artifact-data` 卷。

## 验证（Round 12/13/14）

- 全量双库（`mvn -B -ntp verify`，与 CI 相同）：**235 tests / 78 suites / 0 errors / 0 failures**（MySQL 与 PostgreSQL；Round 16 新增 bundle 缓存/Redis 广播/两租户隔离 10 个用例；基线 225/74；见 `backend/target/reports-mysql|reports-pg`）。
- `python backend/scripts/ci-gates.py --self-test` 与 `python backend/scripts/ci-gates.py` 均通过（Windows 与 WSL 两平台）；`check_spec.py`、`verify-spec.sh`、断链检查通过。Round 14 修复 `--self-test` 在 Windows 上合成 `harness/clean.sh` 被文本模式写成 CRLF 的误报（改 `write_bytes` 保证 clean 基线 LF）。
- Compose/D9/健康/持久化/prod 启动、双实例/广播/粘性、MySQL 恢复演练见上；Docker 测试后已清理容器/卷与 `deploy/.env`。

## Round 19 真机 CI（2026-12-29 20:22–20:35 +08）

- 分支 `feat/012-deploy-ci-observability` 已推送；PR [#1](https://github.com/VeronicaDavichi/mcp-rest-bridge/pull/1)（OPEN，`mergeStateStatus=CLEAN`，本次未自行合并）；`Backend CI` workflow 激活（id `472934272`）。
- 初始提交 `c970373`：push run [52519700725](https://github.com/VeronicaDavichi/mcp-rest-bridge/actions/runs/52519700725) 双库绿；PR run [52519719719](https://github.com/VeronicaDavichi/mcp-rest-bridge/actions/runs/52519719719) 的 mysql job 失败于 `ApplicationSmokeTest.fullContextBootsWithSeededSchemaAndAllFoundationBeans:47`（`expected: 3 but was: 0`）。根因：该断言依赖共享库 `mcp_tag` 的种子行，而多个集成测试的 `@BeforeEach` 会 `DELETE FROM mcp_tag`；Surefire 类顺序变化导致 smoke 落在清空之后。
- 修复提交 `4a729b5`：删除 `ApplicationSmokeTest` 中重复且受共享状态污染的 tag 断言；种子标签内容已由 `SchemaMigrationContractTest` 在独立干净数据库严格断言。修复后 PR run [52520871428](https://github.com/VeronicaDavichi/mcp-rest-bridge/actions/runs/52520871428) 与 push run [52520864693](https://github.com/VeronicaDavichi/mcp-rest-bridge/actions/runs/52520864693) 均全绿（gates + mysql + postgresql）。
- 故意违规 PR [#2](https://github.com/VeronicaDavichi/mcp-rest-bridge/pull/2)（已关闭并删除 `test/012-ci-negative` 分支）：仅新增 mysql-only `V999__ci_negative_sample.sql`；push run [52519822611](https://github.com/VeronicaDavichi/mcp-rest-bridge/actions/runs/52519822611) 与 PR run [52519902225](https://github.com/VeronicaDavichi/mcp-rest-bridge/actions/runs/52519902225) 均在 gates job 失败（`sql-migration-pairing`），测试 matrix 被跳过。
- 本地：`ci-gates.py --self-test` 与 `ci-gates.py` 通过；`check_spec.py` 15/15；`verify-spec.sh` exit 0；`.gitattributes` 已提交。提交前把 014 遗留的 ignored `deploy/.env` 移到 `backend/target/deploy.env.local-backup`；CI clean checkout 无 `.env`，提交物不含 `.env`。
- 证据：[evidence/github-actions-ci.md](./evidence/github-actions-ci.md)。

## 未完成 / 后续

- 无未完成验收项；T-O7 已于 Round 19 完成。PR #1 仍为 OPEN，待人工评审/合并。

## 边界与说明

- Compose 的 `frontend` 使用 `deploy/frontend-dist` 占位页（仓库无前端工程）；正式部署替换为前端 dist。
- `backend` 仅在 compose 中依赖 `redis healthy`；DB 未就绪时靠 Flyway 启动失败 + `restart: unless-stopped` 重试（符合 O3 决定）。实测 MySQL 先起后 backend 一次成功。
- `.env` 中 27 个后端键含 S3 预留键（本期不读）；016 追加 `MCP_APIFOX_*` 3 键；`MCP_TEST_DB` 为 Testcontainers 选择器，不写入部署 `.env.example`。
- Compose 测试用 ignored 的 `deploy/.env` 临时覆盖端口（18080/18081）与 dev 鉴权；`.env.example` 默认仍是 prod+jwt、80/8080。提交物不含 `.env`。
- Round 13 双实例/恢复演练复用 ignored `.env`（dev 鉴权）并手工起容器（18081/18082）；nginx 粘性/反例在 18083/18084；均非提交物，测试后已清理。
- PostgreSQL 备份/恢复与 WAL 归档仅写入 `deploy/README.md` 命令；演练在 MySQL 路径完成。
- `harness/verify-e2e.sh`/`verify-visual.sh` 保持 exit 2；Apifox 导入源归 016（015 已归档）；DSH 真机归 014（见 [014 implementation](../014-dsh-mcp-compat/implementation.md)）。
