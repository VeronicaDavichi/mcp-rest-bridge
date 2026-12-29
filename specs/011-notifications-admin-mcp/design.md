# Design: 阶段 3：通知中心与管理面 MCP（011-notifications-admin-mcp）

> 父 [001](../001-backend-scope/README.md) · 依赖 [009](../009-auth-tenants-users-apikeys/README.md)、[010](../010-approval-config/README.md)、[003](../003-database-schema/README.md) · 依据：接口稿 §5.11、管理面 MCP 稿全文、DB §8.12/§8.14、决策 #28/A4/D3/D8/C4。

## 目标与范围

阶段 3：**通知 5 接口** + **`POST /admin/mcp`**（形态三、第三套凭据、10 工具）+ **agent token 管理 REST 4 个**（补充缺口：管理面 MCP 稿只说「访问管理 → Agent 令牌」页但无接口）+ **V5 迁移**（`token_type`、`mcp_agent_audit`）。**管理面 REST 63 → 67**（005 已把核心 30→31；本 spec 再 +4），`/admin/mcp` 不计入管理面接口数。

## 一、通知（N1~N8）

| # | 决策 |
| --- | --- |
| N1 | 扇出式一人一行；`NotificationService.publish(event)` 在业务事务 **after-commit** 投递到异步线程池（显式 `tenantId`）；失败只记日志、不重试、不回滚业务；批量 500。 |
| N2 | 收件人：`REQUEST_SUBMITTED` → 同租户 ACTIVE 的 ADMIN/SUPER_ADMIN/ROOT，排除申请人；`REQUEST_APPROVED/REJECTED` → 申请人（即使已停用也写行）；`OBJECT_CREATED/UPDATED/DELETED` → 同租户 ACTIVE 用户，排除操作者（服务删除级联只发 1 条服务事件，不逐工具发）。 |
| N3 | 模板（title ≤200/body ≤500）：`OBJECT_CREATED` `新增{服务\|工具}：{name}`；`OBJECT_UPDATED` `更新…`；`OBJECT_DELETED` `删除…`；`REQUEST_SUBMITTED` `待审批：{targetType} {action}「{name}」`；`REQUEST_APPROVED` `申请已通过：{name}`；`REQUEST_REJECTED` `申请被驳回：{name}`（body 含 comment）；actor/requestId/target 列落库。 |
| N4 | `expire_at = created_at + notify.retention_days`（创建时生效值，**不回溯**）；清理每日 03:00 按 `expire_at`。 |
| N5 | `GET /notifications`：仅当前用户；`includeDismissed` 默认 false；`page/pageSize`；排序 `created_at DESC,id DESC`；项 `{id,type,title,body,targetType,targetId,targetName,actorUserId,actorName,requestId,read,dismissed,createdAt,readAt,dismissedAt}`；`read = read_at != null`。 |
| N6 | `GET /notifications/unread-count` → `{count}`：`read_at IS NULL AND dismissed_at IS NULL`。 |
| N7 | `PATCH /notifications/{id}/read`：仅本人；置 `read_at=now`（已读幂等，不改旧值）；返回 `{id,readAt}`；`PATCH .../dismiss`：置 `dismissed_at=now`（幂等）；返回 `{id,dismissedAt}`；他人/不存在 → `40401`。 |
| N8 | `POST /notifications/dismiss-all`：当前用户 `dismissed_at IS NULL` 的全部置 now（含已读），返回 `{dismissedCount}`；不可恢复。无审计（非敏感）。 |

## 二、Agent token 管理 REST（G1~G6）

| 接口 | 行为 |
| --- | --- |
| `GET /api/v1/access/agent-tokens` | 权限 ADMIN/SUPER_ADMIN/ROOT；`page/pageSize`；项 `{id,name,tokenPrefix,status,expiresAt,lastUsedAt,lastUsedIp,ownerUserId,ownerDisplayName,createdAt,updatedAt}`；只列 `token_type='AGENT'`；排序 `created_at DESC,id DESC`。 |
| `POST /api/v1/access/agent-tokens` | `{name(1..100),description?(≤500),expiresAt?}`；`expiresAt` 缺省 = `now+90 天`，必须 > now，**不支持永久**；owner=当前用户；明文 **`agt_<tenantBase36>_<base62(32B CSPRNG)>`** 仅返回一次；库 SHA-256 + 前缀；返回 `{token, agentToken:{...}}`；审计 `AGENT_TOKEN_CREATE`。 |
| `PATCH /api/v1/access/agent-tokens/{id}/status` | `{status:"ACTIVE"\|"DISABLED"}`；仅 AGENT；幂等；立即生效（每次请求查库）；返回 `{id,status}`；审计。 |
| `DELETE /api/v1/access/agent-tokens/{id}` | 软删；立即失效；`data=null`；审计。 |

- **表复用**：`mcp_client_token`，V5 增 `token_type VARCHAR(10) NOT NULL DEFAULT 'CLIENT'`（`CLIENT|AGENT`）；AGENT 行 `scope_mode='ALL'`（不使用 scope 表）、`user_id`=创建者/owner。
- **009 的 api-key 接口与 006/009 的 MCP api-key 校验必须加 `token_type='CLIENT'` 过滤**；`/admin/mcp` 只认 `token_type='AGENT'`。跨用一律 `40100`。
- agent token 校验（`AgentAuthService`）：`agt_` 前缀 → tenantId → SHA-256 查库 → `token_type='AGENT'`、token ACTIVE、未删、未过期、user ACTIVE、tenant ACTIVE 未过期；返回 `{tenantId,userId,role,tokenId}`；不缓存（≤0s，即时吊销）；`last_used_at/ip` 异步更新。dev 模式：`/admin/mcp` 固定 dev ROOT（同 006 M4）。

## 三、管理面 MCP（AD1~AD16）

| # | 决策 |
| --- | --- |
| AD1 | 端点 `POST /admin/mcp`，**独立 `AdminMcpServlet`**（不复用 `EraRouterServlet`）；`GET/DELETE /admin/mcp` → 405；只做**形态三 stateless**；**只支持 `2026-07-28`**（其余 → `-32022`；设计稿版本协商落地为只认该版，避免无会话老形态）；`Mcp-Session-Id`/`Last-Event-ID` 忽略；必需头（`MCP-Protocol-Version`、`Mcp-Method`、`Mcp-Name` for tools/call）+ `_meta` 命名空间键/信封校验同 006 M12/M14；`Accept` 必须含 json+event-stream（我们返回 JSON）。 |
| AD2 | 能力：`server/discover` 返回 `{supportedVersions:["2026-07-28"], capabilities:{tools:{}}, instructions, ttlMs:60000, cacheScope:"private", resultType:"complete"}`（无顶层 `serverInfo`）；`tools/list` 返回固定 10 工具（`ttlMs:60000,cacheScope:"private",resultType:"complete"`）；不声明 `logging`/`resources`/`prompts`；无 `initialize`/`ping`。 |
| AD3 | 工具集固定 10 个：`service.list/service.get/service.upsert/service.delete/tool.list/tool.upsert/tool.batchUpsert/tool.delete/tool.test/schema.describe`。 |
| AD4 | **业务错误模型**：所有 5 位业务码（`40001/40002/40003/40901/42901`）→ 正常 result + `isError:true`，`content[0].text` 为 JSON 字符串 `{code,message,data?}`；协议错误（未知工具 `-32602`、未知方法 `-32601`、参数非对象 `-32602`、头错误）走 JSON-RPC error；认证失败走 HTTP 401（`-32001`）；HTTP 200 承载业务错误。 |
| AD5 | **硬规则**：① 只能写草稿 —— 新建对象（服务/工具）一律 `enabled=0`；更新**保留原 enabled**（永不置 1）；入参带 `enabled` → 进入 schema 校验拒绝（`40001`）或忽略（定：**拒绝**未知字段，若显式 `enabled` → `40001`「enabled 不可由 agent 修改」）；② **凭据禁区**：`service.get` **不返回 authParams**；`service.upsert` 传 `authParams` → `40003`；`tool.upsert/batchUpsert` 的参数带非空 `value`（固定值）→ `40003`；返回值中固定值不出现（`***` 或省略）；③ 删除限草稿（`enabled=1` → `40003`，`40003` 文案「请先在控制台下架」）；④ SSRF 同 A3。 |
| AD6 | **A1 假设定案**：复用 `mcp_client_token` + `token_type`；**A2**：删除不区分创建者（同租户任一 agent token 可删草稿）；**A3**：`tool.test` 真实外发（5s）；**A4**：写操作默认 last-write-wins，可选 `expectedVersion`（失配 `40901`）；**A5**：本 spec 即实现依据。 |
| AD7 | `service.list`：`{keyword?,page?,pageSize?}`（pageSize 1..100 默认 20）→ `{services:[{id,name,shortName,urlPrefix,description,enabled,toolCount,version}],total,page,pageSize}`（不含 authParams）。 |
| AD8 | `service.get`：`{serviceId}` → `{service:{...同 list 项}, tools:[{id,name,httpMethod,enabled,originPath,mcpPath,version}]}`；**无 authParams**；不存在/跨租户 `40401`（业务码）。 |
| AD9 | `service.upsert`：`{name,shortName,urlPrefix,description?,tagIds?,expectedVersion?}`（**不得含 authParams/enabled**）。按 `name_norm` 找：无 → 新建（`enabled=0`,`version=0`）；有 → 校验 expectedVersion（可选）、整份更新 `shortName/urlPrefix/description/tagIds`（保留 `enabled` 与 authParams），`version+1`；**urlPrefix 校验 http/https、host 可解析、全部 IP 非 A3 黑名单、端口在白名单**（SSRF 同 A3）；返回 `{id,name,enabled,version,created}`。 |
| AD10 | `service.delete`：`{serviceId,expectedVersion?}`；服务下**任一未删工具 `enabled=1`** → `40003`；否则软删服务 + 级联软删其下全部工具（+ authParams、service_tag；同 004）；`expectedVersion` 可选校验；不存在/已删 → 成功 `{deleted:false}`；返回 `{deleted:true,serviceId}`。 |
| AD11 | `tool.list`：`{serviceId?,page?,pageSize?}` → `{tools:[{id,name,description,httpMethod,serviceId,originPath,mcpPath,enabled,version}],total,page,pageSize}`。`tool.upsert`：入参 = 005 `ToolInput` + `expectedVersion?`，**要求 `serviceId`**；按 `name_norm` 找：无 → 新建 `enabled=0`；同服务 → 更新（保留 enabled）`version+1`；他服务 → `40002`（不改挂）；`value` 非空 → `40003`；返回 `{id,name,serviceId,enabled,version,created}`。`tool.batchUpsert`：`{serviceId,tools:[...]}` ≤50（>50 → `40001`）；逐项独立事务；结果 `{created,updated,failed:[{index,name,code,message}]}`；有失败 → isError。 |
| AD12 | `tool.delete`：`{toolId,expectedVersion?}`；仅 `enabled=0`，否则 `40003`；不存在/已删 → `{deleted:false}`；软删；返回 `{deleted:boolean,toolId}`。 |
| AD13 | `tool.test`：`{toolId,arguments?}`；复用 007 构造/校验/鉴权注入/鉴权参数固定值；**超时 5s**；外发前按 A3 复验上游 URL（host 可解析、全 IP 非黑名单、端口白名单、http(s)）；返回 `{statusCode,durationMs,bodyPreview}`（4KB 截断、UTF-8 lossy；4xx/5xx 也是 isError:false）；SSRF/不可达 → isError `{code:40001|50002}`；不生成产物、不写产物；审计 `ADMIN_TOOL_TEST`。 |
| AD14 | `schema.describe`：无参 → text JSON `{tools:[{name,description,inputSchema}...10 项], notes:{...}}`（与 `tools/list` 一致，供 agent 发现字段）。 |
| AD15 | **限流（按 token）**：写类（service.upsert/delete、tool.upsert/batchUpsert/delete）**60/min**；读类（service.list/get、tool.list、schema.describe）**300/min**；`tool.test` **20/min**；Redis 固定窗口 `mcp:agent:rl:{tokenId}:{class}:{epochMinute}`（INCR + EXPIRE 120s）；超限 → tool result `isError:true` + `{code:42901,message:"rate limited",retryAfterMs}`；**C4 冲突定案：限流只用于阶段 3 管理面 MCP**，数据面/前两期不做限流。 |
| AD16 | **审计**：每个已认证 `/admin/mcp` 调用写 1 条 `mcp_agent_audit`（含失败/限流/未知工具）：`token_id`、`tool_name`、`target_type/target_id`、`action`（READ/CREATE/UPDATE/DELETE/TEST）、`result`（OK/REJECTED/ERROR）、`error_code`、`request_digest`（arguments canonical JSON 的 SHA-256，**不存原文**）、`client_info`（≤200）、`created_at`；不存明文/凭据。 |

## 四、V5 迁移（双库）

```text
V5__agent_mcp.sql（mysql/ + postgresql/ 各一份）
  ALTER TABLE mcp_client_token ADD COLUMN token_type VARCHAR(10) NOT NULL DEFAULT 'CLIENT';
  CREATE INDEX idx_token_type ON mcp_client_token (tenant_id, token_type, status);
  CREATE TABLE mcp_agent_audit (
    id BIGINT NOT NULL PRIMARY KEY,
    tenant_id BIGINT NOT NULL,
    token_id BIGINT NOT NULL,
    tool_name VARCHAR(64) NOT NULL,
    target_type VARCHAR(20) NULL,
    target_id BIGINT NULL,
    action VARCHAR(20) NOT NULL,
    result VARCHAR(20) NOT NULL,
    error_code INT NULL,
    request_digest CHAR(64) NULL,
    client_info VARCHAR(200) NULL,
    created_at DATETIME(3)/TIMESTAMPTZ(3) NOT NULL
  );
  idx_agent_audit_tenant_time (tenant_id, created_at)
  idx_agent_audit_token (tenant_id, token_id, created_at)
```

- 文本列 `utf8mb4_0900_bin` / `COLLATE "C"`（003 DB1）；`mcp_agent_audit` 只增不改不删，保留 ≥180 天（运维参数，不进配置页）。表总数 17 → 18；DB 稿 §7/§8 需补登记。
- 009 的 `mcp_client_token` 查询、006/009 的 api-key 校验全部加 `token_type='CLIENT'`；`/admin/mcp` 只接受 `AGT` 行。

## 验收

- 通知：六种 type 的扇出收件人/模板/排除操作者；列表默认排除 dismissed；未读数公式；read/dismiss 幂等与归属；dismiss-all 不可恢复；30 天清理；`GET /notifications` 只本人。
- agent token：只列 AGENT；明文 `agt_` 仅一次；`mcp_` 与 `agt_` 互不通（数据面用 AGT → 40100；admin 用 api-key → 40100）；过期/禁用/删除立即 40100；90 天默认；不支持永久；审计。
- 管理面 MCP：`server/discover`/`tools/list`/`tools/call`；10 工具逐条（字段/权限/错误）；enabled 永不被 agent 置 1；凭据禁区（authParams/固定值 → 40003；读出不含）；删除限草稿+幂等；撞名 40002 不改挂；`expectedVersion` 40901；`tool.test` 5s+SSRF；限流三类阈值+retryAfterMs；V5 表/列；审计逐次、digest 无明文；`Mcp-*` 头校验/版本错 `-32022`；`/admin/mcp` GET/DELETE 405。
- 通知与审批事件联调（010 发事件→行/未读）；两库一致。

## 不做 / 后续

- 管理面 MCP 的形态一/二、会话、OAuth、`resources`/`prompts`、批量删除接口、agent token 配额/IP 白名单、通知站外通道、通知实时推送（仅轮询）、`tool.test` 的 artifact 输出、agent 读 `authParams`、双向同步。
