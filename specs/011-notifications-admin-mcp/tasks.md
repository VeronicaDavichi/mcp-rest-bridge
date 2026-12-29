# Tasks: 阶段 3：通知中心与管理面 MCP（011-notifications-admin-mcp）

> Related: [requirements.md](./requirements.md) · [design.md](./design.md) · 父 [001](../001-backend-scope/README.md)

## Implementation Strategy

- 先 V5 迁移 + `token_type` 过滤（009/006 同步）→ 通知 → agent token REST → `/admin/mcp` 10 工具 → 限流/审计/回归。
- 管理面 MCP 与数据面完全隔离（独立 servlet、独立凭据、独立审计）；业务错误走 isError 文本 JSON。
- 验证：MockMvc/原始 HTTP；`expectedVersion`/并发/硬规则/限流；Testcontainers 双库；WireMock 作 `tool.test` 上游。

## Phase AD1: 迁移与凭据

- [x] **T-AD1** `V5__agent_mcp.sql` 双库（`token_type` + `mcp_agent_audit`）+ 003 表清单更新
  - Test: 两库升级成功；表 18；索引；`token_type` 默认 CLIENT
  - Refs: REQ-AD2
- [x] **T-AD2** agent token REST 4 接口 + `AgentAuthService` + `token_type` 过滤（009/006 同步改）
  - Test: `agt_`/`mcp_` 互不通；90 天默认/不可永久；禁用/删除立即 40100；审计
  - Refs: REQ-N2

## Phase AD2: 通知

- [x] **T-AD3** `NotificationService.publish`（after-commit 异步、扇出、模板、exclude actor、服务级联 1 条）+ 收件人规则
  - Test: 六种事件收件人/模板；失败不影响业务；显式 tenantId
  - Refs: REQ-N1
- [x] **T-AD4** 通知 5 接口（列表默认排除/未读/read/dismiss/dismiss-all）+ 清理联调
  - Test: 仅本人；幂等；未读公式；dismiss-all；30 天清理
  - Refs: REQ-N1

## Phase AD3: 管理面 MCP 骨架

- [x] **T-AD5** `AdminMcpServlet`：`server/discover`、`tools/list`（10 静态 schema）、`tools/call` 分发；头校验/仅 2026-07-28；405
  - Test: 信封缺键 `-32602`、头错 `-32020`/版本 `-32022`；discover 含 `supportedVersions/ttlMs/cacheScope/resultType` 且无顶层 `serverInfo`；tools/list 10 个；无 initialize/ping；GET/DELETE 405；dev/jwt 鉴权
  - Refs: REQ-AD1
- [x] **T-AD6** 错误模型（isError 文本 JSON vs JSON-RPC）+ `schema.describe` + 审计 `mcp_agent_audit`（digest/client_info）
  - Test: 业务码→isError；未知工具→-32602；每次调用一条审计；无明文
  - Refs: REQ-AD1, REQ-AD2

## Phase AD4: 10 工具

- [x] **T-AD7** service 四工具（list/get/upsert/delete）+ SSRF 校验 + 硬规则 ①②③
  - Test: 字段/权限；authParams 禁入读出；enabled 永为 0/保留；仅全 disabled 可删；幂等；expectedVersion
  - Refs: REQ-AD1, REQ-AD2
- [x] **T-AD8** tool 六工具（list/upsert/batchUpsert/delete/test/…）+ 凭据禁区 + 撞名不改挂 + 5s/SSRF
  - Test: 同服务更新保留 enabled；他服务 40002；固定 value 40003；batch 50/部分失败；test 404/超时/SSRF
  - Refs: REQ-AD1, REQ-AD2

## Phase AD5: 限流与回归

- [x] **T-AD9** 按 token 限流（写 60/读 300/test 20，Redis 窗口，retryAfterMs）+ 42901 isError
  - Test: 阈值/窗口/按 token 隔离；C4 说明
  - Refs: REQ-AD2
- [x] **T-AD10** 10 工具字段级 + 硬规则 + 通知/审批联调 + 双库回归
  - Test: 全量用例；`./harness/verify-spec.sh` exit 0
  - Refs: REQ-N1, REQ-N2, REQ-AD1, REQ-AD2

## Verification Checklist

- [x] 通知 5 + agent token 4 + `/admin/mcp` + V5 完成；REQ-N1/N2/AD1/AD2 通过
- [x] 硬规则/审计/限流/双库全绿；`./harness/verify-spec.sh` exit 0

## 进度记录

- Round 10：**T-AD1~T-AD4**（V5、`token_type` 隔离、agent token REST 4 接口 + `AgentAuthService`、通知扇出/模板/保留/清理、通知 5 接口、010 事件联调）。
- Round 11：**T-AD5~T-AD10**（独立 `/admin/mcp` 端点与协议/头校验、10 工具与硬规则、SSRF、`tool.test` 5s/4KB、`mcp_agent_audit`、Redis 三类限流）；双库全量 **200 tests / 63 suites**（详见 `implementation.md`）。
