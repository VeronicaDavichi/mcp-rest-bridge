# Tasks: 部署、CI 卡口与可观测性（012-deploy-ci-observability）

> Related: [requirements.md](./requirements.md) · [design.md](./design.md) · 父 [001](../001-backend-scope/README.md)

## Implementation Strategy

- 先镜像/编排/nginx 能把系统跑起来，再 health/日志，再 CI 卡口与双库 matrix，最后多实例/备份/手册与 `.gitattributes`。
- 所有卡口先写"能失败的样本测试"再接入 CI；不制造假绿。
- 验证以真实 `docker compose`/curl 为准；D9（剥头/改路径）必须用反例证明被配置排除。

## Phase O1: 镜像与编排

- [x] **T-O1** `backend/Dockerfile`（多阶段、非 root、curl、healthcheck）+ `.dockerignore`
  - Test: `docker build` 成功；镜像内非 root；`/readyz` healthcheck 通过
  - Refs: REQ-O1
- [x] **T-O2** `deploy/docker-compose.yaml`（backend+frontend；卷/依赖/restart）+ 扩展 `deploy/.env.example`（27+ 键、无真实密钥、旧注释作废）
  - Test: 合并 compose 启动；中间件 healthy；产物卷持久；重启数据在
  - Refs: REQ-O1
- [x] **T-O3** `deploy/nginx.conf`（同源反代、不剥 `Mcp-*`、不带 URI、`/sse` 关缓冲、长超时、`/artifacts`、静态）
  - Test: D9 反例（剥头/改路径 → 形态三或形态二失效）被当前配置排除；`initialize`→形二、`Mcp-Method`→形三；`/sse` 首事件即时
  - Refs: REQ-O1

## Phase O2: health 与日志

- [x] **T-O4** `/healthz` + `/readyz`（DB/Redis/Flyway；AuthFilter 放行；无信封）
  - Test: 停 DB/Redis → 503；恢复 200；`/healthz` 不查依赖
  - Refs: REQ-O2
- [x] **T-O5** logback + traceId + 启动生效日志 + `LogSanitizer` 断言
  - Test: 日志含 traceId；无密码/凭据/arguments；响应头齐全
  - Refs: REQ-O2

## Phase O3: CI 与卡口

- [x] **T-O6** `backend/scripts/ci-gates.py`（成对迁移、方言禁词、DDL 禁项、TaskDecorator/@TableLogic、sh CR、硬编码密钥、check_spec）+ 自测违规样本
  - Test: 每类违规样本 exit 1；正常 exit 0；误报 0
  - Refs: REQ-O3
- [ ] **T-O7** `.github/workflows/backend-ci.yml`（Java 25 + matrix MCP_TEST_DB=mysql/postgresql + gates + verify + 报告）
  - 现状（Round 12）：工作流已写、YAML 校验通过；gates/`--self-test`/双库 `mvn verify` 本地等价命令全绿；**GitHub 真实运行与“违规 PR 红”未验证**（不 commit/push，无法触发）。
  - Test: CI 绿；故意违规的 PR 红（分支验证）；双库全绿
  - Refs: REQ-O3

## Phase O4: 多实例/备份/手册

- [x] **T-O8** 多实例验证（两实例不同 workerId；配置广播；形一粘性说明+示例；形二/三任意实例）+ Redis 会话说明
  - Round 13 实测：同 DB/Redis 起两个 backend 容器（`SNOWFLAKE_WORKER_ID=1/2`），均 healthy 且 Redis 租约 `mcp:worker:1`/`mcp:worker:2`；实例 1 PUT `mcp.file_interface_enabled=false` 后实例 2 在 **86ms** 内 `X-MCP-Effective-Version` 由 2025-06-18 变 2025-03-26（远小于 60s TTL；重置 true 14ms 生效）；形二/三在任一实例成功；`ip_hash` 下形一 `GET /sse` + `POST /messages` 完整 initialize；把 `/messages` 路由到另一实例（非粘性反例）→ 404 `-32004` 且无 SSE 响应。文档/粘性示例见 `deploy/README.md` §6。
  - Test: 两实例启动；改配置广播；形一粘性测试
  - Refs: REQ-O4
- [x] **T-O9** 备份/恢复脚本或命令文档 + 密钥轮换 + 用户手册限制（O16 七条）+ `.gitattributes`
  - Round 12：手册（含备份/恢复/轮换/O16 七条）与 `.gitattributes`（`git check-attr` 已验）完成。Round 13：MySQL 恢复演练——建标记服务→`mysqldump --single-transaction` 32,818 字节→删除标记（列表为空）→还原 → 两实例均看到标记服务、`/readyz` 200（db/redis/flyway UP）、`flyway_schema_history` 成功记录 5；PostgreSQL 命令已文档化（未实跑）。
  - Test: 恢复演练 `/readyz` 200；`git check-attr`；限制文档在 README/手册
  - Refs: REQ-O4

## Verification Checklist

- [ ] 所有 tasks 完成；REQ-O1~REQ-O4 通过；compose 实跑/nginx D9/health/CI/双库全绿
- [x] 无假通过；`./harness/verify-spec.sh` exit 0

## Round 12/13 进度（T-O7 待环境；spec 仍 in-progress）

- 已完成并实测：**T-O1~T-O3**（Docker 镜像构建、合并 compose 启动/中间件 healthy/卷持久/重启；nginx D9 正反例 + SSE 首事件 + artifacts/api/static/admin MCP；prod+jwt 启动）、**T-O4/T-O5**（health、日志/根级别/启动摘要）、**T-O6**（ci-gates + 自测样本；主干 exit 0）。
- Round 13：**T-O8**（双实例/广播/粘性）、**T-O9**（MySQL 恢复演练 + gitattributes + 手册）已完成并实测。
- 仅剩：**T-O7**（workflow + YAML/本地等价验证完成；GitHub Actions 真实运行/违规 PR 红未验证——需 commit/push 远端）。
- 全量双库 `mvn verify`：**210 tests / 68 suites / 0 errors / 0 failures**（见 `implementation.md`）。
