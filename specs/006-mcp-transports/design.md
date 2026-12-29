# Design: MCP 数据面：三形态、EraRouter、版本协商与鉴权（006-mcp-transports）

> 父 [001](../001-backend-scope/README.md) · 依赖 [002](../002-backend-foundation/README.md)、[005](../005-rest-tools/README.md) · 依据：MCP 稿 §3~§6/§10、决策记录 §7.2 D1~D9、stack-decision §6.8。

## 目标与范围

MCP 数据面的**传输/路由/协商/鉴权/会话/方法可用性/错误**。工具注册、`inputSchema`、`tools/call` 链路、内容块映射在 [007](../007-mcp-tool-runtime/README.md)；产物在 [008](../008-artifacts-ssrf/README.md)。

## 决策（M1~M18）

| # | 决策 |
| --- | --- |
| M1 | 端点：`GET /sse`、`POST /messages`（形态一，SDK）；`POST /mcp` + `GET|DELETE /mcp`（`EraRouterServlet`）；`GET /artifacts/**` 在 008。**路径必须以 `/mcp`/`/sse` 结尾**（Dify 硬约束）。 |
| M2 | `EraRouterServlet` 分流 `POST /mcp`：**`Mcp-Method` 头存在 → 形态三**；否则 **`MCP-Protocol-Version` 值恰为 `2026-07-28` → 形态三**；否则 → 形态二。 |
| M3 | `EraRouterServlet` 也处理 `GET /mcp` → **405**；`DELETE /mcp`：带现代标识（M2 同判据）→ **405**，否则 → **204**；`OPTIONS` 等其他方法 → 405。Respond `Allow` 头。 |
| M4 | **G1 定案（阶段 0 免鉴权覆盖 MCP）**：`MCP_AUTH_MODE=dev` → `/api/v1/**`、`/mcp`、`/sse`、`/messages` 全部固定租户 `id=1` + dev ROOT，**不校验** JWT/api-key（`Authorization` 忽略）；`MCP_AUTH_MODE=jwt` → `/api/v1/**` 只认 JWT（cookie 优先/Bearer），`/mcp` `/sse` `/messages` **只认 api-key**（忽略 cookie/JWT，401/403）；`/artifacts/**` 永远只认签名。`dev`+`prod` 由 002 拒启。 |
| M5 | 形态一 = SDK `HttpServletSseServerTransportProvider`（按租户 bundle，见 007）；形态二 = SDK `HttpServletStreamableServerTransportProvider`（**per-tenant**，不注册容器，手动 `init()` 后由 Router `service()` 调用，D6）；形态三 = **全自研 `ModernMcpHandler`**。 |
| M6 | `serverInfo = {name:"mcp-rest-bridge", version:"0.1.0"}`：旧形态 `initialize` 顶层返回；形态三不设顶层 `serverInfo`，可选置 `_meta["io.modelcontextprotocol/serverInfo"]`。`instructions` 固定一句（首 512 字符自包含）：「MCP REST Bridge. Call the listed tools to invoke configured REST APIs. Tool visibility depends on your API key scope. Tool lists are live; capabilities are fixed after initialize.」 |
| M7 | 能力按租户已启用工具集（tool.enabled=1 && service.enabled=1）构造：空 → **无 `tools` 键**；非空 → `tools:{listChanged:false}`；`logging` 由 SDK 声明（接受）、不推消息；不声明 `resources`/`prompts`。握手后定格（形一绑定会话 bundle；形二/三每次握手取当前）。 |
| M8 | 形态二/三**不下发、不强制会话**（M16）；客户端 `Mcp-Session-Id`/`MCP-Session-Id`/`Last-Event-ID` 一律忽略（大小写不敏感）。形态一才有会话；URL 中 `sessionId` 日志脱敏。 |
| M9 | 仅形态一有会话存储：`MCP_SESSION_STORE=redis(默认)\|db\|memory`；TTL 30min 滑动（刷新 `lastSeenAt/expiresAt`）；`sessionId`=24B CSPRNG base64url（32 字符）。 |
| M10 | **A1**：`GET /sse` 记录 `{tenantId,userId,tokenId}`；`POST /messages?sessionId=X` 校验主体完全一致；不一致 → **404**（`-32004`），不写流、不终止会话，连续 10 次不一致才终止 + WARN；任何路径不得回退「会话即身份」。 |
| M11 | 旧形态版本协商：形一恒 `2024-11-05`；形二支持 `{2025-03-26,2025-06-18,2025-11-25}`，initialize 命中原样回，否则回 `2025-03-26`；后续 `MCP-Protocol-Version` 缺省 → Token 缓存值（M15）否则 `2025-03-26`；不在支持集 → HTTP 400。 |
| M12 | 形态三只支持 `2026-07-28`；每个现代 request 的 `_meta` 必含 `io.modelcontextprotocol/protocolVersion` 与 `io.modelcontextprotocol/clientCapabilities`（缺/错 → `-32602`，HTTP 400）；`MCP-Protocol-Version` 须存在且等于 meta 版本（缺/不一致 → `-32020`）；值不是 `2026-07-28` → `-32022`（`data:{supported:["2026-07-28"]}`）。 |
| M13 | 有效版本 `effective = min(协商版本, 方言上限)`；上限：`mcp.file_interface_enabled=true → 2025-06-18`，`false → 2025-03-26`（租户可覆盖，010 ConfigService 热生效）；**仅用于内容块/能力降级**（007）；响应带 `X-MCP-Effective-Version`（排障，不参与协商）。 |
| M14 | 形态三必需头（request；notification 可无 `Mcp-Name`）：`MCP-Protocol-Version` = `_meta["io.modelcontextprotocol/protocolVersion"]`；`Mcp-Method` = body.method；`Mcp-Name` = `params.name`（`tools/call`；其他已实现方法无）。头值含非 ASCII/控制字符/首尾空白 → 必须 `=?base64?{b64}?=` 编码后比较（标准 base64/UTF-8）；不一致/缺失 → `-32020`。`Accept` 须同时含 `application/json` 与 `text/event-stream`（POST），否则 400 + `-32600`。`Mcp-Param-*` 与未知扩展头忽略（未声明 `x-mcp-header`）；`io.modelcontextprotocol/clientInfo` 仅记录。 |
| M15 | 协商版本轻缓存：键 `mcp:negotiated:{tokenId}`（dev 不缓存）；TTL=`MCP_NEGOTIATED_VERSION_TTL`（默认 24h）；写 Redis，不可用回退 `mcp_negotiated_version` 表；每次鉴权成功确定版本时更新（initialize / form2 头 / form3 `_meta`）；只用于兼容，不参与鉴权。 |
| M16 | 形态三**阶段 0 仅一期**：传输层 + `server/discover` + 必需头 + `tools/list`/`tools/call`；**MRTR 二期不做**（不返回 `input_required`）；所有现代 result 必含 `resultType:"complete"`（DSH SDK 缺则判 invalid）；`tools/list` 带 `ttlMs`（60000）与 `cacheScope:"private"`。响应一律 `application/json`（单对象），不做请求域 SSE。 |
| M17 | 错误与 HTTP：JSON-RPC 错误 `{jsonrpc:"2.0",id:null|id,error:{code,message,data?}}`；自定义 `-32001` Unauthorized(401)、`-32003` Forbidden(403)、`-32004` Session not found(404)；`-32601` 未知方法(404)、`-32602` 参数、`-32603` 内部(500)、`-32700` 解析(400)、`-32600` 非法请求(400)、`-32020/-32021/-32022`(400)。**协议层错误的 HTTP**：解析/非法请求/头相关/现代信封缺键的 `-32602`=400；未知方法=404；认证=401；无权=403；会话=404；内部=500；其余 JSON-RPC 错误=200（旧形态 SDK 语义）。工具执行错误永远 200 + result.isError。 |
| M18 | 取消：形一/形二接受 `notifications/cancelled`（`params.requestId`）→ 登记 `tokenId\|requestId` 本地取消表（in-flight 置取消标记，能中断则中断）；找不到/已完成 no-op；`initialize` 不可取消。形三按规范关流即取消，但本期 JSON 同步无法感知断流 → **不保证取消**（MAY ignore）。 |

## 方法与版本矩阵

| 方法 | 形态一 2024-11-05 | 形态二 2025-03/06/11 | 形态三 2026-07-28 |
| --- | --- | --- | --- |
| `initialize` / `notifications/initialized` | ✅（回 `2024-11-05`） | ✅（M11） | ❌ `-32601` |
| `server/discover` | ❌ `-32601` | ❌ `-32601` | ✅（M16） |
| `tools/list` / `tools/call` | ✅ | ✅ | ✅ |
| `ping` | ✅ `{}` | ✅ `{}` | ❌ `-32601` |
| `logging/setLevel` | ✅ 空结果、不推消息 | ✅ 空结果、不推消息 | ❌ `-32601` |
| `resources/*`、`prompts/*`、`completion/complete`、`subscriptions/listen` | ❌ `-32601` | ❌ `-32601` | ❌ `-32601` |
| `notifications/cancelled` | ✅ 202 | ✅ 202 | ❌ 未知通知 → 202 忽略 |
| 未知 request | 404 + `-32601` | 404 + `-32601` | 404 + `-32601` |
| 未知 notification | 202 忽略 | 202 忽略 | 202 忽略 |

- 旧形态：`initialize` 必须最先；未 initialize 即请求 → 形一走会话校验（无会话 404）；形二无状态可随时请求（无握手门槛，M16）。`notifications/initialized` 前不得发服务端请求（我们不发）。
- 形态一：`GET /sse` 建连首事件必须是 `endpoint`，data 为**相对 URI** `<contextPath>/messages?sessionId=<id>`（2024-11-05 要求 URI；SDK 2.1.0 拒绝 `POST ` 前缀）；POST `/messages` 仅回 202，响应经 SSE `message` 事件；超时/取消/进度通知按 SDK 能力。SSE 头 `Content-Type: text/event-stream`、`Cache-Control: no-cache`、`X-Accel-Buffering: no`；每 15s 发 `:` 注释保活。
- 形态二：`POST /mcp` 的 POST 响应 `application/json`（SDK）；notification → 202；`GET /mcp` 405；`DELETE /mcp` 204。**不接受批处理**（2025-06-18 起收窄；我们一律单条）；body 为 JSON-RPC response → 400。
- 形态三：单条 request/notification；request 响应 `application/json` 单对象（含 `resultType:"complete"`；可选 `_meta["io.modelcontextprotocol/serverInfo"]`，无顶层 `serverInfo`）；notification → 202；带 `id` 的未知方法 → 404。`server/discover` 结果：`{supportedVersions:["2026-07-28"], capabilities:{tools:{listChanged:false}}|{}, instructions, ttlMs:60000, cacheScope:"private", resultType:"complete"}`（工具集空时 `capabilities:{}`；无顶层 `protocolVersions`/`serverInfo`）。
- **`Mcp-Session-Id`、`Last-Event-ID`、`MCP-Protocol-Version` 对形态一不存在**；不得要求 2024-11-05 客户端带任何现代头（反之会 400 所有老客户端）。

## 鉴权、Origin 与部署约束

- 鉴权过滤链：`AuthFilter`（002）按路径 + `MCP_AUTH_MODE` 分流（M4）。`jwt` 模式：`/mcp` `/sse` `/messages` 取 `Authorization: Bearer mcp_<tenantBase36>_<base62>` → 按前缀定位租户 → SHA-256 查 `mcp_client_token` → 校 token/用户/租户均 `ACTIVE`、未删未过期（009）；失败 → 401 `-32001`。`dev` 模式 → 固定默认租户/dev ROOT；`Authorization` 忽略。`/api/v1/**` 按 009。
- **Origin**：三形态 + `/mcp` 所有方法：若 `Origin` 头存在，其 `scheme://host[:port]` 必须与请求 `Host` 同源，否则 403（`-32003`；`GET /sse` 同）。无 `Origin`（CLI/服务端客户端）放行。不新增配置键、不出 CORS 响应头。
- nginx 约束（D9，012 落配置）：`proxy_pass http://backend:8080;` **不带路径**；透传 `Mcp-Method`/`Mcp-Name`/`Mcp-Session-Id`/`MCP-Protocol-Version`；`/sse` `proxy_buffering off`、`proxy_read_timeout` ≥ 3600s；`/mcp` 只认 api-key（忽略 cookie）；`/artifacts` 可公网直达。
- 已认证但工具/服务不可见：HTTP 403 + `-32003`（`tools/call` 在 007 的处理器内再校验；`tools/list` 过滤不报错）。

## 验收（可二值判定）

- 路由：`POST /mcp` initialize（无 `Mcp-Method`）→ 形态二；`POST /mcp` + `Mcp-Method: tools/list` → 形态三；`MCP-Protocol-Version: 2026-07-28` 且无 `Mcp-Method` → 形态三并 `-32020`；`GET /mcp` 405；`DELETE /mcp`（无现代标识）204、（有标识）405；`POST /messages` 无会话 404。
- 形态一：首事件 endpoint；POST 202 且响应在 SSE；**A1**：用 token B 向 token A 的 session POST → 404，A 流无新增；连续 10 次才终止。
- 版本：形二 initialize 各请求版本、非支持版本回 2025-03-26；缺版本头按缓存/2025-03-26；非法头 400；形三缺/错头 `-32020`、版本不支持 `-32022`（带 supported）。
- 鉴权：dev 无凭据可调 `/mcp`；jwt 下 cookie-only → 401；api-key 进 `/api/v1` → 401（009 测）；`Origin` 跨源 → 403。
- 方法矩阵逐格（表）；`server/discover` 含 `supportedVersions/ttlMs/cacheScope/resultType` 且无 `protocolVersions`/顶层 `serverInfo`；能力空/非空按租户；`logging/setLevel` 不推消息；`ping`；未知方法 404/-32601。
- 错误码与 HTTP 状态按 M17 逐项断言。
- 回归矩阵（M15）：5 版本 × 3 形态，原始 HTTP + SDK 客户端；**DSH 0.4.0-rc.1 真机见 [014](../014-dsh-mcp-compat/README.md)**；Dify/Codex/OpenClaw/WorkBuddy 无实证（M23 后续），未验证不得宣称。

## 不做 / 后续

- MRTR、`subscriptions/listen`、`resources`/`prompts`、服务端主动请求（sampling/elicitation/roots）、`GET /mcp` 推送流、SSE 续传（`Last-Event-ID`）、OAuth、`stdio`、限流/配额、其它真实客户端兼容性（M23；DSH 见 014）、形态三请求域 SSE。
