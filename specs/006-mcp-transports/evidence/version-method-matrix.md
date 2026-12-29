# 006 T-M8 / T-M10 版本与方法矩阵证据（2026-12-29）

> 对应 [006-mcp-transports](../README.md) · [implementation.md](../implementation.md)。原始 curl 记录：[curl-live-matrix.txt](./curl-live-matrix.txt)、SSE 原文：[curl-live-sse.txt](./curl-live-sse.txt)。

## 1. 环境

- 时间：2026-12-29 03:55–04:00 Asia/Shanghai（UTC 2026-12-28 19:55–20:00）。
- 后端：当前工作树（含本轮的 SSE endpoint 修复）；`docker compose build backend` 重建 `mcp-rest-bridge-backend:local` 后启动 MySQL 8.0.36 + Redis 7.4 + 后端，`dev` 鉴权（固定默认租户/ROOT），`/healthz` 200、`/readyz` UP。
- 工具：`curl 7.81.0`（WSL）；脚本用 curl 发请求、Python 解析响应并打印观测值；另用 SDK 客户端集成测试（`McpSdkClientIntegrationTest`）验证官方 SDK 2.1.0 happy path。
- 测试后已清理容器、卷与 ignored `deploy/.env`（见 implementation）。原文中的临时 SSE `sessionId` 已替换为 `<sessionId>`（dev 会话，随栈销毁；无 API key/cookie）。

## 2. 三形态 × 五版本

| 请求版本 | 形一（`GET /sse` + `/messages`） | 形二 initialize | 形二后续 `MCP-Protocol-Version` 头 | 形三 `server/discover` |
| --- | --- | --- | --- | --- |
| 2024-11-05 | 2024-11-05 | 回退 2025-03-26 | 400 `-32602`（不支持） | 400 `-32022`，`data.supported=[2026-07-28]` |
| 2025-03-26 | 2024-11-05 | 2025-03-26 | 200，effective 2025-03-26 | 400 `-32022` |
| 2025-06-18 | 2024-11-05 | 2025-06-18 | 200，effective 2025-06-18 | 400 `-32022` |
| 2025-11-25 | 2024-11-05 | 2025-11-25 | 200，effective 2025-06-18（方言上限） | 400 `-32022` |
| 2026-07-28 | 2024-11-05 | 回退 2025-03-26 | 路由到形态三；缺 `_meta` → 400 `-32602` | 200，`supportedVersions=[2026-07-28]`、`resultType=complete` |

说明与结论：

- 形一恒 `2024-11-05`（`initialize` 请求写任何版本都回该版本），无现代头要求；符合 REQ-M3.1。
- 形二只支持 `{2025-03-26,2025-06-18,2025-11-25}`；其余 initialize 请求回退 `2025-03-26`；后续头非法 → 400；effective = `min(协商, 2025-06-18)`（`file_interface_enabled=true` 默认）。
- 形三只支持 `2026-07-28`；其余版本在信封/头一致后由版本检查返回 `-32022` + `data.supported`；不降级。
- `MCP-Protocol-Version: 2026-07-28` 本身就是形三路由标识（006 M2），因此它出现在形二请求上时按形三处理（缺 `_meta` → `-32602`），不是形二协商结果。

## 3. 方法矩阵（本轮 curl 逐格）

| 方法 | 形一 2024-11-05 | 形二 2025-03/06/11 | 形三 2026-07-28 |
| --- | --- | --- | --- |
| `initialize` | 202 + SSE result（`protocolVersion=2024-11-05`） | 200 + result | 404 `-32601` |
| `server/discover` | 404 `-32601` | 404 `-32601` | 200（`supportedVersions/ttlMs/cacheScope/resultType`） |
| `ping` | 202 + SSE `result:{}` | 200 `result:{}` | 404 `-32601` |
| `logging/setLevel` | 202 + SSE `result:{}`（不推消息） | 200 `result:{}`（不推消息） | 404 `-32601` |
| `tools/list` | 202 + SSE result | 200 result | 200 result（+`ttlMs/cacheScope/resultType`） |
| `resources/list` 等未知 request | 404 `-32601`（直接 HTTP 错误，不写 SSE） | 404 `-32601` | 404 `-32601` |
| `notifications/initialized`、未知通知 | 202，无 SSE 事件 | 202，无 body | 202，无 body |
| `notifications/cancelled`（无在途 id） | 202，无 SSE 事件 | 202，无 body | 忽略（202） |

- 取消在途调用、`initialize` 不可取消、形一/形二取消语义：见 `McpCancellationIntegrationTest`（3 用例，MySQL/PG）。
- 取消在途（形一/形二）实测：上游阻塞时收到 `notifications/cancelled` → 原 `tools/call` 请求以 202 空体结束、不写 SSE/不返回结果、审计 `FAIL`；预取消的调用不到上游；`initialize` 即使先被登记取消仍正常返回。

## 4. SDK 客户端 happy path（官方 Java SDK 2.1.0）

新增 `McpSdkClientIntegrationTest`（2 用例，MySQL/PG）：

- 形一：`HttpClientSseClientTransport` → `/sse`；initialize = `2024-11-05`，`listTools` 拿到 `sdkEcho`，`callTool` 得 text `{"ok":true}`。
- 形二：`HttpClientStreamableHttpTransport` → `/mcp`（`openConnectionOnStartup=false`）；initialize 协商为 SDK 支持的 2025-03-26/06-18/11-25 之一，`listTools`/`callTool` 同上。
- 形三：SDK 2.1.0 无 2026-07-28 支持；由原始 HTTP 矩阵 + DSH 0.4.0-rc.1 真机（014）覆盖。

## 5. 本轮发现与修复

1. **形一 endpoint 事件 data 原为 `POST /messages?sessionId=<id>`**（docs §3.1 的表述）。官方 SDK 2.1.0 的 `DefaultSseMessageEndpointValidator` 要求合法 URI，报 `InvalidSseMessageEndpointException: messageEndpoint is not a valid URI ... POST /messages?...`，形一 SDK 客户端无法连接。已改为相对 URI `<contextPath>/messages?sessionId=<id>`（MCP 2024-11-05 要求 endpoint 事件给出 URI），并更新 `McpSseIntegrationTest` 与新增测试。`docs/MCP-Server对外接口设计.md` §3.1 仍写 `POST /messages?...`（本会话不改 docs），需回写。形二/形三与 DSH（仅形三）不受影响。
2. 形二请求上的 `MCP-Protocol-Version: 2026-07-28` 会按 M2 进入形三；报告中的 `-32602 _meta is required` 是该分流的预期结果。

## 6. 未覆盖 / 不声明

- **M23 人工项**：Dify / Codex / OpenClaw / WorkBuddy 未验证，不写「已兼容」；DSH 0.4.0-rc.1 真机证据见 [014](../../014-dsh-mcp-compat/evidence/verification.md)，仅覆盖 `streamable-http` + 现代协议。
- **U10 已知未覆盖**：MRTR、`subscriptions/listen`、`resources`/`prompts`、服务端主动请求、`GET /mcp` 推送流、SSE 续传、OAuth、stdio、形三请求域 SSE（与 design 的「不做/后续」一致）。
- curl 证据在 dev 鉴权下执行；jwt 的 401/403/白名单与 DSH 真机证据见 014 与 `McpAuthIntegrationTest`。
- 矩阵测试为 dev 固定租户、空工具集；带工具/白名单的形二/形三 `tools/list`/`tools/call` 见 `McpToolRuntimeIntegrationTest`、`McpAuthIntegrationTest`、`ArtifactIntegrationTest` 与 014。
