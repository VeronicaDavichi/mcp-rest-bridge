# 部署、运维与限制手册（012）

> 对应 spec：[012-deploy-ci-observability](../specs/012-deploy-ci-observability/README.md)。
> 仓库只提交示例（`*.example`）；`.env` 永不入仓。**所有 `changeme` 必须替换**。

## 1. 组件与文件

| 文件 | 作用 |
| --- | --- |
| `backend/Dockerfile` | 多阶段构建：`maven:3.9-eclipse-temurin-25` → `eclipse-temurin:25-jre`；非 root 用户 `mcpbridge`（uid 10001）；`EXPOSE 8080`；`HEALTHCHECK` 走 `/readyz` |
| `deploy/docker-compose.middleware.yaml` | MySQL 8.0.36 / PostgreSQL 14 / Redis 7.4（AOF）/ MinIO（二期预留）；卷持久化；healthcheck |
| `deploy/docker-compose.yaml` | 业务容器：`backend`（本机构建镜像 + 产物卷 `artifact-data`）+ `frontend`（nginx 1.27-alpine，静态 + 同源反代） |
| `deploy/nginx.conf` | 同源入口；`proxy_pass http://backend:8080;` 不改写路径；不设置/不剥离任何 `Mcp-*` 头；MCP/SSE 关缓冲 + 长超时 |
| `deploy/.env.example` | 中间件 + 后端全部环境变量示例（30 个后端键；占位值，无真实密钥） |
| `deploy/frontend-dist/index.html` | 前端构建产物占位页；前端团队产出替换该挂载目录 |
| `backend/scripts/ci-gates.py` | CI 卡口（迁移成对 / 方言禁词 / DDL 禁项 / TaskDecorator·@TableLogic / sh CR / 硬编码密钥 / check_spec），含 `--self-test` 违规样本 |
| `.github/workflows/backend-ci.yml` | push/PR：gates 自测 + gates → `mvn verify`（mysql/postgresql matrix，Testcontainers）→ 失败上传 surefire 报告 |
| `.gitattributes` | 统一 LF；`*.sh` LF、`*.ps1` CRLF、二进制标记（`git check-attr` 可验） |

## 2. 快速启动（Docker Compose）

前置：Docker 24+（含 compose v2）；可访问 Docker Hub 或已配置镜像加速。

```bash
cd deploy
cp .env.example .env
# 编辑 .env：至少改掉全部 changeme（数据库/Redis 口令、MCP_JWT_SECRET、ROOT 初始口令）
docker compose -p mcp-rest-bridge -f docker-compose.middleware.yaml \
  -f docker-compose.yaml --env-file .env up -d --build
docker compose -p mcp-rest-bridge ps
```

- 默认 MySQL 路：`MCP_DB_DIALECT=mysql`、`MCP_DB_URL=jdbc:mysql://mysql:3306/mcp_bridge?connectionTimeZone=UTC`。
- 切 PostgreSQL：改 `MCP_DB_DIALECT=postgresql`、`MCP_DB_URL=jdbc:postgresql://postgres:5432/mcp_bridge`，`MCP_DB_USERNAME/PASSWORD` 用 `POSTGRES_*` 值。
- `backend` 只等待 `redis` healthy；若 DB 尚在初始化，`restart: unless-stopped` 会重试启动（Flyway 失败即退出）。
- 入口：`http://<host>/`（nginx 80）；探活：`/healthz`、`/readyz`；管理面：`/api/v1/**`；MCP：`/mcp`、`/sse`、`/messages`；管理面 MCP：`/admin/mcp`。
- **生产必须 https 对外**（prod cookie `Secure`）；TLS 由外层 LB 或在 nginx 增加 server 块终止，本配置只监听 80。
- 本仓库没有前端工程；`frontend` 挂载 `./frontend-dist` 占位页，正式部署替换为前端 dist。

## 3. 本地开发（不用容器跑后端）

```bash
cd deploy
cp .env.example .env   # 按需改；本机访问时把主机名 mysql/redis 换成 127.0.0.1
docker compose -p mcp-rest-bridge -f docker-compose.middleware.yaml --env-file .env up -d
cd ../backend
# 用 env 或 IDE 传入 MCP_DB_* 等；开发可用 MCP_AUTH_MODE=dev、去掉 prod profile
mvn -B -ntp spring-boot:run
```

测试（Testcontainers，需要 Docker）：`MCP_TEST_DB=mysql mvn -B -ntp test`；`MCP_TEST_DB=postgresql mvn -B -ntp test`。
本机安装的 MySQL 8.0.28 不作验收（要求 8.0.30+ / compose 8.0.36）。

## 4. 健康检查

- `GET /healthz`：进程存活；**不查依赖**；200 `{"status":"UP"}`。
- `GET /readyz`：DB `SELECT 1` + Redis `PING` + Flyway `validate()`；全部 UP → 200 `{"status":"UP","checks":{"db":"UP","redis":"UP","flyway":"UP"}}`；任一 DOWN/异常 → 503 `{"status":"DOWN","checks":{...}}`。
- 两者都在 `/api/v1` 与管理面信封之外、**无鉴权**（dev 与 jwt 模式均放行），只暴露 UP/DOWN，不返回异常细节。
- Docker healthcheck 使用 `/readyz`；K8s/负载均衡可分别用 `/healthz` 作 liveness、`/readyz` 作 readiness。

## 5. nginx 反代与 D9

- `proxy_pass http://backend:8080;` **不带 URI**，不改写路径；`Mcp-*` 头不设置、不覆盖 → 原样透传。
- `= /mcp`、`= /admin/mcp`、`= /sse`、`= /messages`：`proxy_buffering off`、`proxy_cache off`、`proxy_read_timeout/proxy_send_timeout 3600s`、`proxy_http_version 1.1`、`proxy_set_header Connection ""`；同时重复公共头（因 location 里定义 `proxy_set_header Connection` 会覆盖继承）。
- D9 反例：若剥掉 `Mcp-Method` 或把 `/mcp` 改写为 `/mcp/`，形态三分流会静默失效（初始化落入形态二或无匹配）——当前配置不这样做，实测见 012 验收记录。
- `/artifacts/` 300s 超时（签名由应用校验）；`/api/`、`/healthz`、`/readyz` 60s；`/` 静态回退 `index.html`。

## 6. 多实例

- 形态二/三（`/mcp` stateless）可任意实例横扩；每实例必须不同的 `SNOWFLAKE_WORKER_ID`（0..31；Redis worker lease 冲突会拒绝启动）。
- 形态一（`/sse` + `POST /messages`）**必须粘性路由**：`/messages` 与对应 SSE 流必须落到同一实例。`MCP_SESSION_STORE=redis` 只共享会话元数据/TTL，**不转发 SSE 帧**。用外层 LB 会话保持，或 nginx `upstream` + `ip_hash`：

```nginx
upstream backend_mcp {
    ip_hash;
    server backend-1:8080;
    server backend-2:8080;
}
server {
    location = /sse       { proxy_pass http://backend_mcp; proxy_buffering off; proxy_read_timeout 3600s; }
    location = /messages  { proxy_pass http://backend_mcp; proxy_buffering off; proxy_read_timeout 3600s; }
}
```

- 配置/用户状态/包失效通过 Redis 广播；单实例可用 `MCP_SESSION_STORE=memory`，DB 兜底为 `db`。
- 健康检查/就绪检查对每个实例分别执行。

## 7. 备份与恢复

**范围**：DB 全量（+ 建议开启 binlog/WAL 归档做增量）；Redis 可作为缓存/会话丢失（AOF 已开，必要时备份）；**本地产物不备份**（TTL 自清，可重新调用生成）；密钥只在 `.env`/secret store，不进备份。

MySQL 全量（容器 `mcpbridge-mysql`）：
```bash
docker exec mcpbridge-mysql sh -c 'exec mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" \
  --single-transaction --routines --triggers --events mcp_bridge' > mysql-full.sql
# 增量：在 compose 的 mysqld 命令中加入 --log-bin=/var/lib/mysql/binlog --server-id=1，
# 定时备份 binlog 文件；恢复时先还原全量，再 mysqlbinlog 重放日志。
```

PostgreSQL（容器 `mcpbridge-postgres`）：
```bash
docker exec mcpbridge-postgres pg_dump -U mcp -Fc mcp_bridge > pg-full.dump
# 恢复：docker exec -i mcpbridge-postgres pg_restore -U mcp -d mcp_bridge --clean --if-exists < pg-full.dump
# 增量：在 postgres 配置 archive_mode=on + archive_command（或 pgBackRest/WAL-G）归档 WAL。
```

Redis（AOF 已开）：可保留 `/data/appendonlydir` 卷快照；或 `docker exec mcpbridge-redis redis-cli --no-auth-warning -a "$REDIS_PASSWORD" BGSAVE` 后备份 RDB。

**恢复演练步骤**：
1. 启动中间件容器（先不启动 backend）；用上述备份还原 DB（必要时 `pg_restore` / `mysql < dump`）。
2. 启动 backend，让 Flyway 校验迁移历史；有缺失/校验和错误时启动会失败，需恢复匹配版本的备份。
3. 访问 `/readyz` 期望 200（db/redis/flyway UP）；`/healthz` 200。
4. 抽查登录/服务列表/工具列表；本地重新生成产物（不依赖备份）。

> Round 13 已按上述步骤演练 MySQL 路径（建标记服务 → `mysqldump` → 删除标记 → 还原 → 两实例重查 + `/readyz` 200，Flyway 成功记录 5）；PostgreSQL 命令尚未实跑。

## 8. 密钥与轮换

- `.env` 只存于部署主机（权限 600）或 secret store；禁止提交或写入镜像。
- `MCP_JWT_SECRET` ≥32 字符；轮换后所有旧 console JWT 立即失效（用户需重新登录），需**重启全部实例**（各实例读取同一 env）。`MCP_ROOT_INIT_PASSWORD` 只在首次创建 ROOT 时使用，之后由用户修改，不在每次启动覆盖。
- Apifox 导入源默认读取 `https://api.apifox.com`；`MCP_APIFOX_ACCESS_TOKEN` 可留空，调用方通过 `X-Apifox-Access-Token` 传入。`MCP_APIFOX_API_BASE_URL` 仅管理员配置（私有化地址），不接受请求级覆盖；`MCP_APIFOX_TIMEOUT_MS` 控制出站超时。token 不写入数据库/审计/日志。
- DB/Redis 口令轮换：改中间件容器与 `.env` 两侧后滚动重启；Redis 口令同时用于缓存/广播与 worker lease。
- 会话/连接会因重启短暂中断；形二/三无状态可重试，形一需客户端重连并重新 `initialize`。

## 9. 已知限制（O16 七条）

1. 早期阶段的 `MCP_AUTH_MODE=dev` 是固定 ROOT、免鉴权的开发模式，**不可对外部署**；对外必须 `MCP_AUTH_MODE=jwt` + `SPRING_PROFILES_ACTIVE=prod` + HTTPS。
2. 传统 `initialize` 握手后 capabilities 定格；工具可见性仍按租户/令牌实时判定。
3. 形态一会话绑定建立时的工具快照；形态二/三每次请求使用新 bundle。客户端（如 DSH）按 `ttlMs` 缓存 `tools/list`，配置变化后需等待 TTL 或重连。
4. 不推送变更（`listChanged:false`）；客户端轮询/重连获取更新。
5. `resources`/`prompts` 本期不实现；内网 agent 拉不到本机/S3 产物时无兜底（无 `resources/read`）。
6. 上游默认超时 15s、不自动重试；`mcp.file_interface_enabled` 控制方言上限（DB 配置）。
7. 限流仅用于阶段 3 管理面 MCP（`/admin/mcp`，按 agent token）；数据面 `/mcp` 不限流。

## 10. CI 与卡口

```bash
python backend/scripts/ci-gates.py --self-test   # 证明每类违规样本会被拒绝
python backend/scripts/ci-gates.py               # 主干卡口
cd backend && MCP_TEST_DB=mysql mvn -B -ntp verify
cd backend && MCP_TEST_DB=postgresql mvn -B -ntp verify
```

GitHub Actions 工作流见 `.github/workflows/backend-ci.yml`：gates job → 双库 matrix `mvn verify`，失败上传 surefire 报告。
CI 只跑自动化测试；Apifox 导入源（016，原 015 已归档）与 DSH 真机（014）是独立验收，不混入自动化；`harness/verify-e2e.sh`/`verify-visual.sh` 仍为未实现（exit 2），不伪造通过。
