# Derived Requirements: 部署、CI 卡口与可观测性（012-deploy-ci-observability）

> Related: [design.md](./design.md) · 父 [001](../001-backend-scope/README.md) · 依据：接口稿 §4.1 配套 4~8、兼容性稿 §7/§8、DB §17、设计基线 §5/§6。

## 0. 项目文档摘要（docs/ 全量扫描）

`docs/` 为扁平结构（无子目录），本 spec 采用：

| 文件 | 要点 |
| --- | --- |
| docs/设计基线.md | 红线 R1~R19、D9 反代约束、U1~U4 开发门、U11 后续、O16 限制 |
| docs/前后端交互接口设计.md | §3.1 统一信封/错误码；§4.1 配套 4~8（nginx 反代、health、CI、备份、同源） |
| docs/MCP-Server对外接口设计.md | §3.3/3.4 形态与 era 分流、§4.1 现代头、§5 鉴权、§10 部署/反代 |
| docs/数据库设计.md | §12.1 env-only 清单、§15 清理、§17 验收；不新增表 |
| docs/数据库兼容性评估.md | §7/§8 双库 matrix、迁移成对与兼容差异 |
| docs/设计决策记录.md | D9 反代/D6、O16 限制、A3 SSRF 边界、U11 后续 |
| docs/管理面MCP设计.md | 阶段 3 `/admin/mcp`；本 spec 仅 nginx 保留该路径，不实现管理面 MCP |

## Derived Requirements

### REQ-O1: 部署编排、镜像与 nginx（P1）

**User Story**: 一套编排把后端、nginx、中间件跑起来，反代不破坏 MCP。

**Acceptance Criteria**:
1. GIVEN `backend/Dockerfile` WHEN 构建 THEN 多阶段、JDK 25、非 root、`EXPOSE 8080`、healthcheck `/readyz`；`docker compose -p mcp-rest-bridge -f deploy/docker-compose.middleware.yaml -f deploy/docker-compose.yaml --env-file deploy/.env up -d` 启动 backend+frontend，中间件 healthy，产物卷持久化。
2. GIVEN `deploy/nginx.conf` THEN `proxy_pass http://backend:8080;` 不带 URI、公共头、**不剥 `Mcp-*`**、`/mcp` `/admin/mcp` `/sse` `/messages` 关缓冲+长超时、`/artifacts/` 可达、`/api/`、`/healthz`、`/readyz`、`/` 静态；`/mcp` 的 `initialize` 落形态二、`Mcp-Method` 落形态三（D9 验证）。
3. GIVEN `deploy/.env.example` THEN 含 27+ 个后端键（`MCP_DB_DIALECT/MCP_DB_URL...`、`MCP_JWT_SECRET`、`MCP_ROOT_INIT_PASSWORD` 等）且无真实密钥；旧 `MCP_DB_TYPE/HOST/PORT/NAME` 注释作废；`SPRING_PROFILES_ACTIVE=prod` + `MCP_AUTH_MODE=jwt` 默认。

**Priority**: P1

### REQ-O2: health、日志与可观测（P1）

**User Story**: 编排能探活、排障能按 traceId 串起来、日志不泄密。

**Acceptance Criteria**:
1. GIVEN `/healthz` THEN 200 `{"status":"UP"}` 不查依赖、无鉴权；GIVEN `/readyz` THEN DB+Redis(+Flyway) 正常 200，任一失败 503 + checks；不经信封；AuthFilter 放行。
2. GIVEN 任一请求 THEN 日志含 traceId；启动日志打印生效的非密钥配置；grep 不到密码/凭据/arguments/请求体；响应头 `X-Trace-Id`；`X-MCP-Effective-Version` 在 MCP 响应。
3. GIVEN 可观测范围 THEN 仅 health + 日志 + 审计表；不引入 Prometheus/OTel/Actuator（本期）。

**Priority**: P1

### REQ-O3: CI 卡口与测试策略（P0）

**User Story**: 违规进不了主干；测试分层可执行。

**Acceptance Criteria**:
1. GIVEN `.github/workflows/backend-ci.yml` THEN push/PR 执行：`ci-gates.py` → `mvn verify`（matrix mysql/postgresql，Testcontainers）→ 失败上传报告。
2. GIVEN `backend/scripts/ci-gates.py` THEN 对临时违规样本能失败：迁移不成对、无 `databaseId` 的方言禁词、DDL 外键/CHECK/部分索引/生成列/自增/serial、`TaskDecorator`/`@TableLogic`、`.sh` CR、硬编码密钥；正常代码 exit 0；并跑 `harness/check_spec.py`。
3. GIVEN 测试分层 THEN 各 spec 验收用例映射到 Unit/Integration/Protocol/Security；`harness/verify-e2e.sh`/`verify-visual.sh` 仍 exit 2（不造假）；双库 matrix 全绿；CI 无遗漏的"只本地跑"卡口。

**Priority**: P0

### REQ-O4: 多实例、备份、限制与 `.gitattributes`（P1）

**User Story**: 能安全扩容/恢复，限制写明不踩坑。

**Acceptance Criteria**:
1. GIVEN 多实例 THEN 形二/三无状态任意实例；形一需粘性路由（文档+nginx 示例），`MCP_SESSION_STORE=redis` 只共享元数据不转发 SSE；`SNOWFLAKE_WORKER_ID` 唯一；配置/用户缓存 Redis 广播。
2. GIVEN 备份/恢复 THEN DB 全量+增量、Redis AOF、产物不备份（TTL）、恢复后 Flyway 校验 + `/readyz` 的步骤文档化；密钥轮换/重启影响写明（JWT 轮换使旧 token 失效）。
3. GIVEN `.gitattributes` THEN `* text=auto eol=lf`、`*.ps1 eol=crlf`、二进制 `binary`；`git check-attr` 验证；用户手册含 O16 的 7 条限制。

**Priority**: P1

## Success Criteria

- [x] REQ-O1~REQ-O4 通过；compose 实跑、nginx 反代实测（D9）、health、CI 卡口（含违规样本）、双库 matrix 全绿（Round 19：PR #1 run `52520871428` 绿；违规 PR #2 run `52519902225` 红）
- [x] `.gitattributes` 提交；`./harness/verify-spec.sh` exit 0
