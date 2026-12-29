# Implementation Notes: 阶段 3：通知中心与管理面 MCP（011）

> [README](./README.md) · [design.md](./design.md) · [requirements.md](./requirements.md) · [tasks.md](./tasks.md)
>
> **状态：T-AD1~T-AD10 全部落地并双库验证**（Round 10：V5/agent token/通知；Round 11：`/admin/mcp` 10 工具/审计/限流）。落地口径与验证记录单列本文件（与 006~010 同法）。

## 0. 文档摘要

| 文件 | 采用点 |
| --- | --- |
| docs/前后端交互接口设计.md | §5.11 通知 5 接口；管理面 MCP 稿（`POST /admin/mcp`、10 工具） |
| docs/数据库设计.md | §8.12 `mcp_user_notification`、§8.14 `mcp_agent_audit`、§12 配置键、§15 清理 |
| docs/设计决策记录.md | A1/A2（`mcp_client_token`+`token_type`）、A4（last-write-wins + expectedVersion）、D3/D8、C4（限流仅管理面 MCP） |

## 落地实现（Round 10）

### A. V5 迁移（T-AD1，用例已通过）

- 新增 `db/migration/mysql/V5__agent_mcp.sql`、`db/migration/postgresql/V5__agent_mcp.sql`：
  - `mcp_client_token` 增 `token_type VARCHAR(10) NOT NULL DEFAULT 'CLIENT'` + `idx_token_type (tenant_id, token_type, status)`；MySQL `utf8mb4_0900_bin` / `AFTER scope_mode`，PG `COLLATE "C"`。
  - 新表 `mcp_agent_audit`（id, tenant_id, token_id, tool_name, target_type, target_id, action, result, error_code, request_digest CHAR(64), client_info VARCHAR(200), created_at）+ `idx_agent_audit_tenant_time`、`idx_agent_audit_token`；MySQL `DATETIME(3)` / PG `TIMESTAMPTZ(3)`；只增不改不删。
- `ClientTokenEntity` 增 `tokenType`；`SchemaMigrationContractTest` 更新为 **18 表 / 5 迁移**、迁移文件清单加 V5；双库升级、列/唯一索引一致、seed 幂等共 5 用例通过。
- 003 的设计把 V5 划归 011，本轮只更新表清单契约测试（`EXPECTED_TABLES`/迁移文件/计数），未改 003 的设计文档；`MySQLFlywayConfigTest`、`PostgresFlywayConfigTest`、`ApplicationSmokeTest` 的迁移数断言 4→5。

### B. token_type 隔离与 agent token（T-AD2，用例已通过）

- `TokenCodec`：原 `generate`（`mcp_`）不变；新增 `generateAgent`（`agt_<tenant36>_<base62(32B)>`）、`isAgentToken`；`tenantIdOf` 接受两种前缀。
- `ApiKeyService`（list 加 `token_type='CLIENT'`、create 写 `CLIENT`、`requireToken` 拒绝非 CLIENT → 40401）与 `ApiKeyAuthenticator`（查询加 `token_type='CLIENT'`）完成隔离；009 的接口/校验不再匹配 AGENT 行。
- `PermissionService.AGENT_TOKEN_MANAGE` = ADMIN/SUPER_ADMIN/ROOT。
- 新增 `AgentTokenService` + `AgentTokenController`（4 接口）：
  - `GET /api/v1/access/agent-tokens`：仅列 AGENT，`created_at DESC,id DESC`，分页 A。
  - `POST /api/v1/access/agent-tokens`：name 1..100 / description ≤500；`expiresAt` 缺省 now+90 天、必须 > now；`neverExpires=true` 或过期/空名 → `40001`；明文 `agt_` 仅返回一次；库仅 SHA-256 + 前缀；`scope_mode=ALL`、`user_id`=创建者；审计 `AGENT_TOKEN_CREATE`。
  - `PATCH /{id}/status`：仅 AGENT、`ACTIVE|DISABLED`、幂等；审计 `AGENT_TOKEN_STATUS`。
  - `DELETE /{id}`：软删、`data=null`；审计 `AGENT_TOKEN_DELETE`；非 AGENT/不存在 → `40401`。
- 新增 `AgentAuthService.authenticate(raw, ip)`：仅 `agt_` → tenantId → SHA-256 查库 → `token_type=AGENT`、ACTIVE、未删、未过期、user ACTIVE 且同租户、tenant ACTIVE 未过期 → `Principal(source=AGENT, tokenId, scopeMode=ALL)`；**每次查库不缓存**；`last_used_at/ip` 经 `mcpAsync` 异步更新（失败不影响鉴权）；失败 `40100`。`/admin/mcp` 的接线在 T-AD5。
- 新测试 `AgentTokenIntegrationTest`（1 用例）：权限/隔离/默认与显式过期/校验/仅存 hash/agent 与 api-key 互斥（列表、交叉操作 40401、`agt_` 调 `/mcp` 401 `-32001`、互相调用认证服务失败）/鉴权成功 + 异步 last_used/禁用、启用、删除即时生效/审计。**MySQL 与 PG 均通过**。

### C. 通知扇出与查询（T-AD3/T-AD4，用例已通过）

- 事件接口不变：`NotificationEvent` / `NotificationPublisher`；**`NotificationService implements NotificationPublisher`** 是唯一发布者。`RecordingNotificationPublisher` 改为**有界同步观察者**（`record/events/clear`，上限 1000，不实现接口）：`NotificationService.publish` 在 after-commit 先同步 `record`，再异步扇出；010 既有测试的 after-commit/无回滚事件断言保持有效。
- `publish`：有活动事务时注册 afterCommit（回滚不产生行）；无事务直接记录+派发；`mcpAsync.execute` + 显式 `TenantContext.runAs(event.tenantId())`；异常仅日志，不重试、不回滚。
- 扇出（N2）：`REQUEST_SUBMITTED` → 同租户 ACTIVE 的 ROOT/SUPER_ADMIN/ADMIN，排除 requester；`REQUEST_APPROVED/REJECTED` → 仅 requester；`OBJECT_*` → 同租户 ACTIVE 用户，排除 actor；服务级联删除只发一条 `OBJECT_DELETED`。按 500 分块，逐行插入，单行失败仅日志。
- 模板（N3）：title ≤200 / body ≤500；`新增|更新|删除{服务|工具}：{name}`；`待审批：{targetType} {action}「{name}」`；`申请已通过：{name}` / `申请被驳回：{name}`；body 为 `操作人：{actor}`、`操作人：{actor}；级联删除 {n} 个工具`、`申请人：{requester}`、`审批人：{actor}[；意见：{comment}]`、`审批人：{actor}；原因：{comment}`。
- `expire_at = created_at + notify.retention_days`（按租户创建时值，不回溯）；`created_at=now`；`actor/requester/requestId/target` 列落库。
- 通知 5 接口（N5~N8）：`GET /api/v1/notifications`（仅本人、默认排除 dismissed、`created_at DESC,id DESC`、分页 A、N5 全字段）；`GET /unread-count`（`read_at IS NULL AND dismissed_at IS NULL`）；`PATCH /{id}/read`、`PATCH /{id}/dismiss`（仅本人、他人/不存在 `40401`、幂等不改旧值）；`POST /dismiss-all`（本人全部未 dismissed 含已读，返回 `dismissedCount`，不可恢复）。读/忽略时间截断到毫秒，与 `DATETIME(3)`/`TIMESTAMPTZ(3)` 幂等回显一致。
- 清理联调：既有 `CleanupScheduler` 每日 03:00 调用 `CleanupService.cleanupExpiredNotifications(now)`，按 `expire_at` 批量删除；保留策略改动只影响新行。
- 新测试 `NotificationIntegrationTest`（4 用例）：
  1. 直接发布六种事件 → 13 行收件人（ADMIN+ 排除申请人、申请人、同租户 ACTIVE 排除操作者）、模板/body、级联计数 2、默认 30 天过期；
  2. 5 接口（仅本人/默认排除/排序/分页/未读数/归属/幂等/`dismiss-all` 含已读）与 `notify.retention_days=5` 只影响新行、过期行清理（未过期不动）；
  3. 真实 010 审批流程（USER 提交、ADMIN 批准/驳回）→ 异步行经 API 校验收件人与 comment。
  4. 事务回滚不产生通知；不可插入的收件人行（`target_name` 超列宽）仅记日志、不打断后续扇出、业务调用方不收到异常；显式 `tenantId` 归属不受发布线程的 ambient tenant 影响。
- 010 的 event 断言（`ChangeRequestIntegrationTest`、`ChangeRequestAuthIntegrationTest`）保持通过；其中 `ChangeRequestIntegrationTest.clean()` 增删 `mcp_user_notification`/`mcp_agent_audit`，`AbstractJwtIntegrationTest.resetAuthData()` 同样清理。

## 落地实现（Round 11：管理面 MCP，T-AD5~T-AD10）

### A. 端点、鉴权与协议（T-AD5）

- 新增独立 `AdminMcpController`（`POST /admin/mcp`；设计稿称 `AdminMcpServlet`，本工程 MCP 传输层与 006 一样是 Spring MVC 自研层，故用独立 controller 而不是复用 006 的 `McpEndpointController`/`McpDispatcher`）；`AuthFilter` 把 `/admin/mcp` 分流到 `AgentAuthService`：JWT 模式只认 `agt_`（只读 Bearer，不读 console cookie；api-key 与 console JWT → 401 `-32001`），dev 模式固定 ROOT；`/mcp` 的 api-key 校验不变（`agt_` 调 `/mcp` 仍 401）。GET/DELETE/OPTIONS 在 `AuthFilter` 即 405 + `Allow: POST`（不需要凭据）。
- 仅形态三、仅 `2026-07-28`：`Accept` 须同时含 json + event-stream；`_meta`（顶层或 params 内）须含 `protocolVersion` 与 `clientCapabilities`；`MCP-Protocol-Version`/`Mcp-Method`/`Mcp-Name`（tools/call）按 006 M12/M14 校验（支持 `=?base64?…?=` 解码）。缺 meta/capabilities → `-32602`；头不匹配 → `-32020`；版本非 `2026-07-28` → `-32022 {supported:["2026-07-28"]}`。无 initialize/ping/logging/resources/prompts（未知方法 `-32601` HTTP 404）；无状态、忽略会话头；无 id 的通知 → 202 空响应。
- `server/discover`：`supportedVersions:["2026-07-28"]`、`capabilities:{tools:{}}`、`instructions`、`ttlMs:60000`、`cacheScope:"private"`、`resultType:"complete"`，无顶层 `serverInfo`；`tools/list` 固定 10 工具 + ttl/cache/resultType；`tools/call` 结果补 `resultType:"complete"`；`schema.describe` 返回 `{tools,notes}`。
- 协议错误：未知工具/`arguments` 非对象/非 tools/call 的 `params` 非对象 → 400 `-32602`；未知方法 → 404 `-32601`；坏 JSON → `-32700`；批处理/非对象/坏 Accept → `-32600`；内部异常 → 500 `-32603`。业务错误一律 HTTP 200 + `result.isError:true`，`content[0].text` 为 `{code,message,data?}` JSON 字符串。

### B. 10 工具与硬规则（T-AD6/AD7/AD8）

- `AdminMcpToolService` + `AdminMcpTools`（静态 10 定义 + `notes`）+ `AdminMcpViews`（记录 DTO，ID 输出为字符串）+ `AdminMcpUrlGuard`（SSRF）。
- **service**：`list`（keyword/page/pageSize，含 toolCount，不含 authParams）、`get`（服务 + 工具引用，不返回 authParams）、`upsert`（按 `name_norm` 建/改；新建 `enabled=false, version=0`；更新保留 enabled/authParams，整份更新 shortName/urlPrefix/description/tagIds；带 `authParams` → **40003**；带 `enabled` → **40001「enabled 不可由 agent 修改」**）、`delete`（任一未删工具 enabled=1 → 40003；否则复用 004 级联软删服务/工具/authParams/tag；不存在/已删 → `{deleted:false}`；expectedVersion 可选）。
- **tool**：`list`、`upsert`（005 `ToolInput` + `expectedVersion`；同名工具属于别的服务 → **40002「工具名 X 已被服务 Y 占用」** 且不改挂；同服务更新保留 enabled；任意请求参数段带非空 `value` → **40003**；新建经 `ToolService.createDraft` 落 `enabled=false`）、`batchUpsert`（1..50；`TransactionTemplate` 逐项独立事务；`{serviceId,tools}`，item 可省 serviceId、若给须一致；结果 `{created,updated,failed:[{index,name,code,message}]}`，failed 非空 → isError）、`delete`（仅 enabled=false，否则 40003；幂等 `deleted:false`）、`test`（见 C）。
- 版本：`expectedVersion` 失配 → **40901** + `data.current`；不传时后写覆盖；`version` 接受为 `expectedVersion` 别名。入参 ID 接受整数/字符串，输出 ID 一律字符串。
- SSRF：`AdminMcpUrlGuard` 生产用 `SsrfGuard.production(SSRF_ALLOWED_PORTS)`；集成测试用静态测试缝 `AdminMcpUrlGuard.useTestGuard(SsrfTestSupport.loopback(port))` 注入回环策略并在 `@AfterEach` 清除（不新增 Spring 上下文——JWT 上下文共用 `SNOWFLAKE_WORKER_ID=2`，第二个上下文会因 Redis worker 租约冲突无法启动）。`service.upsert` 校验 `urlPrefix`，`tool.test` 校验外发前最终 URL。
- `tool.test`（AD13）：复用 007 `validateArguments`/`buildUpstream`（动态参数、路径展开、固定值/动态鉴权注入），新增 `McpToolRuntimeService.testCall`：**5s** 超时、不重定向、前 4KB（UTF-8 lossy）为 `bodyPreview`；HTTP 4xx/5xx 仍 `isError:false`；不建产物、不写 `TOOLS_CALL`；SSRF/参数/构造 → `40001`，连接/超时/读失败 → `50002`；同时写 `mcp_operation_log` 的 `ADMIN_TOOL_TEST`（source=MCP，detail 仅 httpStatus/durationMs，不存请求/响应原文）。`sendUpstream` 对超时/连接失败抛 `UpstreamUnavailableException extends ToolCallException`（数据面行为不变）。
- 审计 `mcp_agent_audit`（`AdminMcpAuditService`，`JdbcTemplate` 只插不改）：每次已认证 `POST /admin/mcp` 一条（含 discover/tools list/通知/协议失败/业务失败/限流/未知工具）：`token_id`（dev=0）、`tool_name`（tools/call 用 params.name，否则方法名）、`target_type/target_id`（SERVICE/TOOL，按参数或结果回填）、`action`（READ/CREATE/UPDATE/DELETE/TEST）、`result`（OK/REJECTED/ERROR）、`error_code`（业务 5 位码；协议错误 null）、`request_digest`（arguments 递归按 key 排序的 canonical JSON 的 SHA-256；无参数 = sha256("{}")）、`client_info`（`_meta.clientInfo` 的 `name/version`，≤200）、`created_at`。失败 upsert 记 UPDATE；batch 仅纯新建时 CREATE，否则 UPDATE；部分失败 result=REJECTED、error_code=首个失败码。
- **限流（T-AD9）**：`AdminMcpRateLimiter` 固定窗口，key `mcp:agent:rl:{tokenId}:{read|write|test}:{epochMinute}`（INCR；首次 EXPIRE 120s）。写（service/tool upsert/delete/batch）60/min、读（list/get/schema.describe）300/min、tool.test 20/min。超限 → `isError:true` 文本 `{code:42901,message:"rate limited",retryAfterMs,data:{retryAfterMs}}` 并审计 REJECTED/42901；`retryAfterMs` 为到下一分钟边界的毫秒数；仅 tools/call 计限；dev 跳过；Redis 异常时告警后放行（fail-open）。

## 验证（Round 10 + Round 11）

- Round 10 专项：`AgentTokenIntegrationTest`（1）、`NotificationIntegrationTest`（4）、`SchemaMigrationContractTest`（5）双库通过；010 三个测试类（12）通过。
- Round 11 新增：`AdminMcpDevIntegrationTest`（2，dev 固定 ROOT）：discover/tools list/schema.describe、405、信封/头/版本/方法矩阵、JSON-RPC 与业务错误分流、逐次审计与 `client_info`。
- Round 11 新增：`AdminMcpIntegrationTest`（5，JWT agent token + 本地回环 HttpServer）：凭据隔离（无/api-key/JWT/`agt_` 对 `/mcp`）；service 草稿/凭据保留/SSRF/删除/级联/expectedVersion；tool 草稿/固定值/撞名/启停保留/批量部分失败/50 上限/版本；`tool.test` 成功（鉴权注入）/4xx-5xx/SSRF/4KB 预览/5s 超时 + `ADMIN_TOOL_TEST`；Redis 三类阈值/按 token 隔离/`retryAfterMs`/限流审计；canonical digest 精确值。
- 全量双库：**200 tests / 63 suites / 0 errors / 0 failures**（MySQL 与 PostgreSQL；见 `backend/target/reports-mysql|reports-pg`）。`check_spec.py`、`verify-spec.sh`、断链检查通过。

## 边界与口径

- 通知扇出为异步尽力而为：业务事务已提交后若线程池拒绝或插入失败，仅记日志，不回滚业务、不重试（N1）。管理面 MCP 的写操作不额外发通知（通知只由 010 审批/对象事件触发）。
- `AGENT_TOKEN_STATUS` 沿用服务审计命名（设计稿只列 `AGENT_TOKEN_CREATE/STATUS/DELETE`）；agent 审计表是 `mcp_agent_audit`，与 `mcp_operation_log` 并存。
- `service.upsert` 的 `description`/`tagIds` 缺省按 null/空替换（整份更新语义）；`authParams` 始终保留。
- 审计 `result` 对部分失败的 batch 记 REJECTED（error_code=首个失败码）；失败 upsert 的 action 默认 UPDATE（无法在失败前判定 CREATE/UPDATE）。
- 协议错误（未知工具/头/版本/未知方法等）的 `mcp_agent_audit.error_code` 为 null（只记录 5 位业务码）；`ADMIN_TOOL_TEST` 只在实际加载到工具后写。
- `tool.test` 超时硬编码 5s（不跟 `mcp.upstream_timeout_ms`）；`bodyPreview` 是前 4096 字节的 lossy UTF-8，不保证完整字符边界。
- `tool.test` 顶层 `arguments` 非对象属于协议错误（`-32602`）；工具/参数等字段级校验失败为业务 `40001`。`batchUpsert` 的 item 结构/固定值/撞名失败进 `failed[]`（不整体回滚）。
- 限流仅用于管理面 MCP（C4）；`read`/`write`/`test` 是内部 bucket 名；Redis 故障时 fail-open。
- `AdminMcpUrlGuard` 的静态测试缝只被集成测试使用（`@BeforeEach` 安装、`@AfterEach` 清除）；生产路径始终用严格 `SsrfGuard`。同 JVM 内只保留一个 JWT Spring 上下文（worker lease 约束）。
- 不做（spec 明列）：管理面 MCP 老形态/会话、OAuth、`resources`/`prompts`、批量删除接口、agent token 配额/IP 白名单、通知站外通道/实时推送、`tool.test` artifact 输出、agent 读 authParams、双向同步。
