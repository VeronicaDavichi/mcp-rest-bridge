# Derived Requirements: 阶段 3：通知中心与管理面 MCP（011-notifications-admin-mcp）

> Related: [design.md](./design.md) · 父 [001](../001-backend-scope/README.md) · 依据：接口稿 §5.11、管理面 MCP 稿、DB §8.12/§8.14、决策 #28/C4。

## Derived Requirements

### REQ-N1: 通知扇出与查询（P2）

**User Story**: 变更/审批发生后相关用户收到站内提示，可读可忽略。

**Acceptance Criteria**:
1. GIVEN 六种 type 事件 WHEN after-commit 异步扇出 THEN 收件人按 N2（REQUEST_SUBMITTED→ADMIN+/排除申请人；APPROVED/REJECTED→申请人；OBJECT_*→同租户 ACTIVE 除操作者）；服务删除级联只发 1 条；`expire_at=created_at+notify.retention_days`；失败不回滚业务。
2. GIVEN `GET /notifications` THEN 仅本人、默认排除 dismissed、分页 A、排序 `created_at DESC,id DESC`、字段完整；`unread-count` = `read_at IS NULL AND dismissed_at IS NULL`；read/dismiss 幂等且仅本人（他人 `40401`）；`dismiss-all` 返回 `dismissedCount` 且不可恢复。
3. GIVEN 30 天保留/清理 THEN 过期行被清、未过期不动；`notify.retention_days` 改动只影响新通知。

**Priority**: P2

### REQ-N2: Agent token 管理与隔离（P2）

**User Story**: 管理员为 AI agent 生成独立凭据，和数据面 api-key 互不通用。

**Acceptance Criteria**:
1. GIVEN `POST /access/agent-tokens` THEN 返回 `agt_<tenantBase36>_<base62>` 明文仅一次；库仅 SHA-256+前缀；`expiresAt` 缺省 now+90 天、必须 > now、不可永久；仅 `token_type='AGENT'`；仅 ADMIN/SUPER_ADMIN/ROOT。
2. GIVEN 列表/状态/删除 THEN 只列 AGENT；禁用/删除立即生效（不缓存）；审计 `AGENT_TOKEN_CREATE/STATUS/DELETE`。
3. GIVEN 凭据互用 THEN `agt_` 调 `/mcp` → `40100`；`mcp_` 调 `/admin/mcp` → `40100`；009 的 api-key 接口/校验必须只匹配 `token_type='CLIENT'`。

**Priority**: P2

### REQ-AD1: 管理面 MCP 端点与 10 工具（P2）

**User Story**: coding agent 能把接口注册为草稿并试调用。

**Acceptance Criteria**:
1. GIVEN `POST /admin/mcp` THEN 独立 servlet、只认 `2026-07-28`（其余 `-32022`）、`server/discover`（`supportedVersions/ttlMs/cacheScope/resultType`，无顶层 `serverInfo`）/`tools/list`（10 个、`ttlMs/cacheScope/resultType`）/`tools/call`（`resultType`）；`GET/DELETE` → 405；`Mcp-*`/`_meta` 信封校验同 006；无 initialize/ping/logging/resources/prompts；dev 模式固定主体、jwt 只认 agent_token。
2. GIVEN 工具调用 THEN `service.list/get/upsert/delete`、`tool.list/upsert/batchUpsert/delete/test`、`schema.describe` 字段/输出/错误按 AD7~AD14；`batchUpsert` >50 → `40001`；`expectedVersion` 失配 → `40901`；业务码进 result.isError 的 JSON 文本，协议错误走 JSON-RPC。
3. GIVEN `tool.test` THEN 5s 超时、真实外发、按 A3 校验目标（解析+全 IP 黑名单+端口）、返回 `{statusCode,durationMs,bodyPreview}`；不生成产物。

**Priority**: P2

### REQ-AD2: 硬规则、审计、限流与 V5（P2）

**User Story**: agent 只能写草稿、碰不到凭据、可审计、可限流。

**Acceptance Criteria**:
1. GIVEN agent 新建服务/工具 THEN `enabled=0`；更新保留原 enabled；入参 `enabled` → `40001`；`service.upsert` 传 authParams → `40003`；工具参数非空 `value` → `40003`；读出不含 authParams/固定值；`enabled=1` 的删除 → `40003`；删除幂等 `deleted:false`；撞名 `40002` 不改挂。
2. GIVEN `service.upsert` 的 urlPrefix 或 `tool.test` 的目标 THEN SSRF 同 A3（http/https、可解析、全部 IP 非黑名单、端口白名单）→ 违反 `40001`/`50002`。
3. GIVEN 每次已认证调用 THEN `mcp_agent_audit` 一条（含失败/限流；`request_digest`=arguments canonical SHA-256，无明文；client_info）；V5 建 `token_type` 列 + `mcp_agent_audit` 表（双库）；审计只增不删。
4. GIVEN 限流（写 60/min、读 300/min、test 20/min，按 token，Redis 固定窗口）THEN 超限 result.isError `{code:42901,retryAfterMs}`；C4 冲突按 AD15（仅阶段 3 管理面 MCP）。

**Priority**: P2

## Success Criteria

- [ ] REQ-N1/N2/AD1/AD2 通过；10 工具字段级测试 + 硬规则反例 + 限流 + V5 双库
- [ ] 通知与 010 事件联调；`./harness/verify-spec.sh` exit 0
