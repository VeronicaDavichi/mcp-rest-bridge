# Implementation Notes: MCP 数据面（006）

> [README](./README.md) · [design.md](./design.md) · [requirements.md](./requirements.md) · [tasks.md](./tasks.md)
>
> design 已接近 4,500 token 预算，落地口径单独放在本文件（与 009 同法），不改变决策表。

## 0. 项目文档摘要

| 文件 | 采用点 |
| --- | --- |
| docs/MCP-Server对外接口设计.md | §3 三形态与分流、§4 版本协商/头/M24、§5 鉴权与 A1、§6 能力/方法/结果/错误两层、§10.3 era 差异矩阵 |
| docs/设计决策记录.md | G1（dev 免鉴权 / jwt 只认 api-key）、M7/M8/M10/M16/M18/M19/M24、A1 |
| docs/设计基线.md | 错误码/审计/敏感值红线；日志脱敏 `sessionId` |
| docs/前后端交互接口设计.md | 管理面信封不适用于 MCP；`/api/v1` 与 `/mcp` 鉴权分流 |

## SDK 偏离（必须记录）

实测 `io.modelcontextprotocol.sdk:mcp-core:2.1.0`：

- `HttpServletSseServerTransportProvider` 仅支持 `2024-11-05`，会话 ID 由 provider 内部生成并保存在进程内 map，`McpServerSession.Factory` 拿不到可控 ID；与本 spec 的 M9（redis/db/memory 会话存储、24B base64url ID）与 A1 主体绑定无法直接拼合。
- `HttpServletStreamableServerTransportProvider` 仅在 `2025-03-26/2025-06-18/2025-11-25` 之间协商，且**强制会话**：initialize 后下发 `Mcp-Session-Id`，后续请求缺该头回 400——与 M16「不下发、不强制、忽略」冲突。
- SDK 完全不支持 `2026-07-28`、`server/discover`、`resultType`（jar 内无相关常量），与 006 对形态三的定案一致（需自研）。

因此**三形态的 HTTP/协议层改为自研**（协议行为按 `docs/MCP-Server对外接口设计.md` 与 design 的 M1~M18 实现），不使用 SDK 的 provider/server 类。T-M3/T-M5 中「SDK provider」字样按此偏离执行；MCP SDK 依赖仍保留在 pom（002 决策），Round 15 用其官方客户端做形一/二 happy path 测试。

## 已实现（本轮）

- **`/mcp` 路由**：POST 分流（`Mcp-Method` 存在或 `MCP-Protocol-Version: 2026-07-28` → 形态三，否则形态二）；`GET /mcp` 405 + `Allow: POST`；`DELETE /mcp` 无现代标识 204、有现代标识 405；`OPTIONS /mcp` 405（AuthFilter 提前拦截，避免 Spring MVC 自动 200）。
- **形态二（旧 Streamable，无状态）**：不读取/不下发/不校验 `Mcp-Session-Id` 与 `Last-Event-ID`；initialize 版本协商：请求 `2025-03-26/06/11` 原样回，否则回 `2025-03-26`；后续 `MCP-Protocol-Version` 缺失 → 缓存（仅 token 主体）或 `2025-03-26`，非法 → 400；`Accept` 必须同时含 `application/json` 与 `text/event-stream`，否则 400 `-32600`；只接受单条消息（批处理 400）；客户端 JSON-RPC response → 400 `-32600`；notification → 202；`ping`/`logging/setLevel` → `{}`；未知方法 404 `-32601`；工具/参数类 `-32602` 在旧形态 HTTP 200（旧 SDK 语义）。
- **形态三（2026-07-28 现代）**：`_meta`（兼容 `params._meta` 与顶层 `_meta`）必须含 protocolVersion + clientCapabilities，否则 400 `-32602`；`MCP-Protocol-Version` 必须存在且等于 `_meta` 版本、`Mcp-Method` 必须等于 `method`、`tools/call` 的 `Mcp-Name` 必须等于 `params.name`，否则 400 `-32020`；支持 `=?base64?…?=` 解码比较；版本非 `2026-07-28` → 400 `-32022` + `data.supported`；`server/discover` 返回 `supportedVersions/instructions/ttlMs:60000/cacheScope:private/resultType:complete`，无顶层 `protocolVersions`/`serverInfo`；`tools/list` 带 `ttlMs/cacheScope/resultType`；`initialize`/`ping`/`logging/setLevel` 一律 404 `-32601`；通知 202；DELETE 405。
- **版本与方言上限**：`effective = min(协商版本, 方言上限)`；上限取 `mcp.file_interface_enabled`（默认 `true` → `2025-06-18`，否则 `2025-03-26`）；所有 `/mcp` 响应带 `X-MCP-Effective-Version`；形态一将固定 `2024-11-05`。`NegotiatedVersionService` 已实现 Redis（`mcp:negotiated:{tokenId}`，TTL 取 `MCP_NEGOTIATED_VERSION_TTL`）+ `mcp_negotiated_version` 表回退，initialize / 形态二头 / 形态三 `_meta` 都会更新；**缓存与开关热生效的专项测试待补**。
- **工具清单与 `inputSchema`（007 的 RT1/RT3/RT4/RT6/RT7 先行为 006 落地）**：按租户读取 `tool.enabled=1` 且 `service.enabled=1` 的工具，顺序 `name_norm ASC, id ASC`；非法工具名/重复名/无法编译 schema 的工具跳过并 ERROR；固定值不入 schema；动态 required / path 恒 required / AND 服务鉴权 required / OR 不 required；`nonEmpty` → `minLength`/`minItems`；`BLOB_*` → string；`additionalProperties:false`；无 `outputSchema`/`structuredContent`。能力：旧形态含 `logging`，工具集非空才含 `tools:{listChanged:false}`；形态三 `capabilities` 仅 `tools` 或 `{}`。`WHITELIST` token 的 `tools/list`/`tools/call` 可见性过滤已实现（按 serviceId 集合），不可见 → 403 `-32003`。
- **`tools/call`**：协议层校验 `params.name`；不存在/停用 → `-32602`（旧形态 HTTP 200、现代 400）；可见性 403；参数/上游执行交给 `McpToolExecutor` 端口。**007 已替换为真实 `McpToolRuntimeService`**（校验/上游/取消/映射/审计）；工具执行错误以 `isError:true` 结果返回，不再误判为协议错误。

## 形态一 / A1 / 缓存（第二轮补齐）

- **`GET /sse`**：`SseEmitter` 长连接；首事件 `event: endpoint`，data=`<contextPath>/messages?sessionId=<id>`（相对 URI；Round 15 修复，原 `POST ` 前缀被 SDK 2.1.0 拒绝）；响应头 `X-Accel-Buffering: no`、`Cache-Control: no-cache`；`sessionId` = 24 字节 CSPRNG 的 base64url（32 字符）；会话绑定 `{tenantId,userId,tokenId}` 并抓取 **bundle 快照**（形一会话内 tools/list、tools/call 与 capabilities 使用旧快照；新会话/形二/形三用新 bundle）。`SseEmitter(0L)` 不超时，后台每 15s 发 `:keepalive` 注释并回收过期会话。
- **`POST /messages`**：有效请求 → **202 且空 body**、响应经 SSE `event: message`（JSON-RPC 对象单行）；notification → 202 无 SSE；A1 不匹配 → **404 / `-32004`**、不写 SSE、不终止，连续 10 次才终止并关闭流（成功请求重置连续计数）；会话缺失/过期/已终止 → 404；未知方法 → 404 `-32601`；解析/非法请求 → 400；工具类协议结果走 SSE（`isError` 属于 result）。POST 成功时滑动刷新 TTL。
- **会话存储**：`McpSessionStore` 按 `MCP_SESSION_STORE` 选择 `memory` / `redis`（默认；`mcp:session:{id}` JSON + TTL）/ `db`（`mcp_session` 行，`client_info_json` 暂不写）；30 分钟滑动 TTL；`DbMcpSessionStore` 的 userId 不落库（表无列），A1 对 DB 模式比较 tenantId+tokenId（token 唯一归属用户）；memory/redis 还会比较 userId（若记录有）。会话 ID 日志只打印前 4 位 + `***`。
- **A1 说明**：principal 不匹配时若内存记录有 userId 也校验；SSE 连接与 live registry 为进程内（形一本身要求粘性/单实例，M12），durable store 负责 TTL 与主体绑定；断开/超时/写失败通过 `onCompletion/onError` 清理 registry 与 store。
- **取消**：`McpCancellationRegistry`（`tokenId|id`，5 分钟保留）已接入形一/二 `notifications/cancelled`；**在途调用取消**由 007 调用链消费该表（下一轮）。形三忽略取消通知。
- **版本缓存测试**：initialize 预热 `mcp:negotiated:{tokenId}`；缺头命中缓存（不误降级到 `2025-03-26`）；有效头会更新缓存；删除 Redis 键后回退 `mcp_negotiated_version`；DB 行过期后回落默认；`mcp.file_interface_enabled=false/true` 热切换（`ConfigService.invalidate`）立即改变 `X-MCP-Effective-Version`（形二/形三均验证）。
- **可见性（JWT 上下文）**：`WHITELIST` api-key 的 `tools/list` 只含授权服务的工具；形二/形三 `tools/call` 越权均 403 `-32003`；`ALL` key 看到全部；MCP 端点 cookie-only / 无凭据 401 `-32001`、跨源 403 `-32003`。
- **稳定化**：`WorkerLease` 现同时忽略关闭竞态与测试上下文暂停导致的 `LettuceConnectionFactory has been STOPPED` / `is STOPPING`（不记为租约丢失）。根因：Spring Framework 7 测试上下文缓存默认 `ON_CONTEXT_SWITCH` 暂停非活动上下文，停掉其 `LettuceConnectionFactory`；共享 dev 上下文后台租约在暂停期间无法续期，超过 30s TTL 后恢复即丢租约并关闭上下文。测试侧在 `src/test/resources/spring.properties` 设 `spring.test.context.cache.pause=never`，缓存上下文保持活动。

## Round 15 收尾（T-M8 / T-M10）

- 新增 `McpVersionMatrixIntegrationTest`（3 用例）：形二 initialize × 5 版本 + 后续头 × 5 版本；形三 `server/discover` × 5 版本；形一 5 个请求版本均回 `2024-11-05` + 形一方法矩阵（`ping`/`logging/setLevel`/未知方法 404 `-32601`/通知 202 无 SSE/取消 no-op/`tools/list`/`server/discover` 不存在）。
- 新增 `McpCancellationIntegrationTest`（3 用例）：形二在途 `tools/call` 收到 `notifications/cancelled` → 202 空体、无结果、审计 `FAIL`；形一在途取消 → 202 空体、无 SSE 消息、流仍可用；`initialize` 不可取消；预取消的调用不到上游；未知/已完成 id 取消为 202 no-op。
- 新增 `McpSdkClientIntegrationTest`（2 用例）：官方 Java SDK 2.1.0 的 `HttpClientSseClientTransport`（形一）与 `HttpClientStreamableHttpTransport`（形二）完成 initialize → listTools → callTool happy path。
- **SDK 实证修复**：形一 `endpoint` 事件 data 原为 `POST /messages?...`；SDK 2.1.0 `DefaultSseMessageEndpointValidator` 报 `InvalidSseMessageEndpointException`（要求合法 URI）。按 2024-11-05「endpoint 事件给出 URI」改为相对 URI `/messages?sessionId=...`；`docs/MCP-Server对外接口设计.md` §3.1 仍写 `POST ...`，待回写（本会话不改 docs）。
- 实跑证据：[evidence/version-method-matrix.md](./evidence/version-method-matrix.md)（矩阵、方法表、SDK 结果、未覆盖）；原始 [curl-live-matrix.txt](./evidence/curl-live-matrix.txt)、[curl-live-sse.txt](./evidence/curl-live-sse.txt)。
- 未覆盖 / 不声明：M23 的 Dify/Codex/OpenClaw/WorkBuddy 未验证；U10 列出的 MRTR/`subscriptions/listen`/`resources`/`prompts`/`GET /mcp` 推送流/SSE 续传/OAuth/stdio/形三请求域 SSE 不做；形三不经官方 SDK（SDK 2.1.0 无 2026-07-28），由原始 HTTP + DSH 014 覆盖。
- 仍属 007 后续（不影响本 spec 收尾）：bundle 缓存/失效广播（RT2）、形一断开专项测试、`clientInfo`/`Mcp-Session-Id`/`Last-Event-ID` 忽略的更多专项断言。

## 验证

- 新增 `McpProtocolIntegrationTest`（3 个测试，dev 上下文）：形态二 initialize 三版本协商/回退/effective 头/ping/logging/未知方法/通知 202/非法版本头/Accept/JSON/批处理/客户端 response/未知工具/HTTP 方法；形态三 `_meta` 缺键、四类头一致性、base64、`-32022`+supported、server/discover、未知方法、通知、DELETE；`inputSchema`（固定值排除、path required、AND/OR 服务鉴权、nonEmpty、BLOB 型映射之外的 string/array/number/boolean/object）、能力随工具/服务启停变化、WHITELIST 之外的工具排序与 `tools/list` 现代附加字段。
- 第二轮新增：`McpSseIntegrationTest`（真实 HTTP SSE：endpoint 事件、202/SSE message、notification 无消息、A1 404 且零写入、3/9 次不终止且成功重置、第 10 次终止并关闭流、Redis 会话键与 TTL 滑动）；`McpAuthIntegrationTest`（api-key-only 鉴权、WHITELIST 可见性、越权 403、版本缓存/DB 回退/过期回落、方言开关热生效、effective 响应头、tools/call 形二/形三分类）；`McpSessionStoreIntegrationTest`（memory/redis/db 三种存储 CRUD、滑动 TTL、过期清理）。均为 1 个测试。
- 006 共 6 个新测试（协议 3 + SSE 1 + Auth 1 + Store 1）；MySQL 与 PostgreSQL 均通过；加入 007 后两库全量回归均 **158 tests / 52 suites / 0 errors / 0 failures**（MySQL 需上述 `spring.test.context.cache.pause=never`）。
