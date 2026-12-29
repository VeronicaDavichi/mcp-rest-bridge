# Derived Requirements: MCP 数据面：三形态、EraRouter、版本协商与鉴权（006-mcp-transports）

> Related: [design.md](./design.md) · 父 [001](../001-backend-scope/README.md) · 依据：MCP 稿 §3~§6/§10、决策记录 §7.2 D1~D9。

## Derived Requirements

### REQ-M1: 端点与 Era 分流（P0）

**User Story**: 不管客户端从哪个协议版本开场，都能落到正确形态。

**Acceptance Criteria**:
1. GIVEN `POST /mcp` + `Mcp-Method`（或 `MCP-Protocol-Version: 2026-07-28`）THEN 走形态三；GIVEN `POST /mcp` + `initialize`（无现代标识）THEN 走形态二；GIVEN `GET /mcp` THEN 405；GIVEN `DELETE /mcp` THEN 无现代标识 204、有现代标识 405；路由日志逐请求打印 `[ROUTER]`。
2. GIVEN 形态一 `GET /sse` THEN 首事件 `endpoint`（data 为相对 URI `/messages?sessionId=...`），`POST /messages` 回 202 且响应只走 SSE；SSE 带 `X-Accel-Buffering: no` 且每 15s 保活。
3. GIVEN 三形态端点路径 THEN 必须以 `/mcp` 或 `/sse` 结尾（context-path 下仍成立）；无 `Mcp-Session-Id` 时形态二/三仍正常服务。

**Priority**: P0

### REQ-M2: 形态一会话与 A1 主体绑定（P0）

**User Story**: 会话不能成为身份，跨主体不能注入别人的流。

**Acceptance Criteria**:
1. GIVEN `GET /sse` WHEN 建会话 THEN 记录 `{tenantId,userId,tokenId}`；`POST /messages?sessionId=X` 主体不一致 → 404（`-32004`）、流零新增、不终止；连续 10 次不一致才终止并 WARN。
2. GIVEN `MCP_SESSION_STORE=redis|db|memory` THEN 会话按选型存取；TTL 30 分钟滑动；`sessionId` ≥128 位熵（24 字节 base64url）；日志脱敏。
3. GIVEN 会话过期/无效 THEN `POST /messages` 404；任何路径不得回退「会话即身份」。

**Priority**: P0

### REQ-M3: 版本协商、头校验与方言上限（P0）

**User Story**: 5 个修订版按各自规则协商，不能被现代头反向打回老客户端。

**Acceptance Criteria**:
1. GIVEN 形态一 THEN 恒 `2024-11-05`；GIVEN 形态二 initialize 请求支持集 `{2025-03-26,2025-06-18,2025-11-25}` → 原样回，否则回 `2025-03-26`；后续缺版本头 → Token 缓存 or `2025-03-26`；非法头 → 400。
2. GIVEN 形态三：`_meta` 缺/错 `io.modelcontextprotocol/protocolVersion` 或 `clientCapabilities` → `-32602`（HTTP 400）；缺/不一致 `MCP-Protocol-Version` 或 `Mcp-Method`/`Mcp-Name` → `-32020`；版本非 `2026-07-28` → `-32022` + `data.supported`；`=?base64?…?=` 编码值可正确解码比较；`Accept` 缺 `application/json`/`text/event-stream` → 400 + `-32600`。
3. GIVEN `mcp.file_interface_enabled` 变化 THEN `effective=min(协商版本, 2025-06-18|2025-03-26)` 热生效；响应带 `X-MCP-Effective-Version`；Token 缓存 TTL 取 `MCP_NEGOTIATED_VERSION_TTL`，Redis 失败回退 DB 表。

**Priority**: P0

### REQ-M4: 鉴权、Origin 与能力/方法（P0）

**User Story**: 阶段 0 可免鉴权跑通；生产只认 api-key；不越权、不撒谎声明能力。

**Acceptance Criteria**:
1. GIVEN `MCP_AUTH_MODE=dev` THEN `/mcp` `/sse` `/messages` 固定默认租户/dev ROOT、不校验凭据；GIVEN `jwt` THEN 只认 api-key（cookie/JWT 忽略），无/无效 401 `-32001`，认证但无权 403 `-32003`。
2. GIVEN `Origin` 存在且与 `Host` 跨源 THEN 403；无 `Origin` 放行；不新增配置键、无 CORS 头。
3. GIVEN 租户工具集为空/非空 WHEN initialize 或 server/discover THEN 无 `tools` 键 / `tools:{listChanged:false}`；`logging` 由 SDK 声明但不推消息；`resources`/`prompts` 等不支持方法 → `-32601`；`ping`/`logging/setLevel` 仅旧形态；`server/discover` 仅形态三。
4. GIVEN 未知方法/非法请求/认证/会话/内部错误 THEN HTTP 状态与 JSON-RPC 码按 M17；通知一律 202；`initialize` 取消被忽略；形一/二 cancellation 登记生效。

**Priority**: P0

## Success Criteria

- [x] REQ-M1~REQ-M4 通过；三形态 × 五版本回归矩阵（原始 HTTP + SDK 客户端形一/二 happy path；形三经 DSH/原始 HTTP）全绿
- [x] M23（其它真实客户端）不伪造"已兼容"；DSH 0.4.0-rc.1 真机验收见 [014](../014-dsh-mcp-compat/README.md)（隔离 profile，已验）
- [x] `./harness/verify-spec.sh` exit 0
