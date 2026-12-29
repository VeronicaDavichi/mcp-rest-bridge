# DSH 0.4.0-rc.1 真机验收记录（2026-12-29；含 Round 18 缺参、过期与禁用 key 补验）

> 对应 [014-dsh-mcp-compat](../README.md)。本记录只陈述本轮实际执行的内容；未执行项见 §5。

## 1. 环境与隔离方式

- DSH **0.4.0-rc.1**（Desktop FileVersion、CLI `--version` 均为 0.4.0-rc.1）；随附 `@deepseek-ai/dsh-mcp-client 0.4.0-rc.1`、`@modelcontextprotocol/client 2.2.0`（从 `app.asar/dsh/node_modules` 的 package.json 读取，见 `dsh-version.txt`）。
- 后端：当前工作树 `mcp-rest-bridge 0.1.0-SNAPSHOT`（git HEAD `3c8bc7f` + 未提交实现）；Docker 镜像 `mcp-rest-bridge-backend:local`（JDK 25，MySQL 8.0.36，Redis 7.4）；上游为本地 nginx echo（`http://dsh-echo/echo`，回显 `$args`）。
- **不改用户现有 DSH profile**：使用临时 `DSH_HOME=backend/target/dsh-home-real`，默认 `headless` profile + `--patch` 配置-only 覆盖；桌面 profile `C:\Users\Administrator\.dsh\profiles\desktop` 未改。MCP 条目：
  `serverName: mcpbridge`、`transport: streamable-http`、`url: http://127.0.0.1:18090/mcp`、`failOnStartupError: true`（经脱敏抓包反代转发到 127.0.0.1:8080）。
- 为让 headless 运行，用本地模型网关 `http://127.0.0.1:28282/v1`（`Qwen3.5-9B`，临时 patch `llm-pi-ai` + `agent-default-model`），**不是**桌面 profile 的 deepseek-account 会话，也不改用户配置。`LOCAL_API_KEY` 仅从本机凭据读入进程环境，不落盘、不打印。
- 抓包：本机 127.0.0.1:18090 的 Python 反代，把每笔请求/响应写入 `dsh-capture-*.jsonl`；`Authorization`/`Cookie` 一律写 `<redacted>`。未打开后端请求体日志。测试后已删除临时 DSH_HOME（含凭据副本）、API key 文件、抓包代理与 Docker 栈。

## 2. dev 模式真机（`dsh-capture-dev.jsonl` / `dsh-real-run-dev.jsonl`）

DSH 事件（`dsh-real-run-dev.jsonl`）：`tool_call` → `mcp__mcpbridge__dsh_echo`，`input={"message":"dsh-smoke"}`；`tool_result` → `status:"completed"`、`result="{\"ok\":true,\"args\":\"message=dsh-smoke\"}"`；final 文本引用该结果。

抓包三笔（按时间顺序）：

1. `POST /mcp` `server/discover`：`MCP-Protocol-Version: 2026-07-28`、`Mcp-Method: server/discover`、`Accept: application/json, text/event-stream`、`Content-Type: application/json`；请求 `_meta` = `io.modelcontextprotocol/protocolVersion`、`io.modelcontextprotocol/clientInfo`、`io.modelcontextprotocol/clientCapabilities`；响应 200，`result` 字段 = `supportedVersions, capabilities, instructions, ttlMs, cacheScope, resultType`；`supportedVersions=["2026-07-28"]`、`ttlMs=60000`、`cacheScope=private`、`resultType=complete`；无顶层 `serverInfo`/`protocolVersions`。
2. `tools/list`：同现代头；响应 200，`tools=[dsh_echo]`（**无 `dsh_disabled`**）、`ttlMs/cacheScope/resultType` 齐全。
3. `tools/call`：`Mcp-Method: tools/call`、`Mcp-Name: dsh_echo`、body 同 `params.name=dsh_echo`、`arguments={"message":"dsh-smoke"}`；响应 200，`result` 字段 = `content, isError, resultType`，`isError=false`、`resultType=complete`、`text={"ok":true,"args":"message=dsh-smoke"}`（无 `structuredContent`）。

全程 **无 `initialize`**；第一笔即 `server/discover`。

## 3. jwt 模式与负例

- **正确 api-key**（`dsh-capture-jwt.jsonl` / `dsh-real-run-jwt.jsonl`）：DSH 配置 `headers.Authorization = Bearer ${MCP_BRIDGE_API_KEY}`；抓包三笔 `discover/tools/list/tools/call` 均 200、`auth=<redacted>`；`tool_call mcp__mcpbridge__dsh_echo` `input={"message":"jwt-smoke"}`，结果 `{"ok":true,"args":"message=jwt-smoke"}`。
- **错误 api-key**（`dsh-capture-jwt-wrong.jsonl` / `dsh-real-run-jwt-wrong.err`）：仅一笔 `server/discover` → **401** `-32001`；DSH stderr `SdkHttpError: Version negotiation failed: the server requires authorization (HTTP 401)`（`@modelcontextprotocol/client` + `dsh-mcp-client` 栈）；无工具注册、无 dev/legacy 回退，抓包中无 `initialize`。
- **白名单 key（不含 dsh_echo）**（`dsh-capture-whitelist.jsonl` / `dsh-real-run-whitelist.jsonl`）：`server/discover` 200，`tools/list` 200 且 **tools 为空**；DSH 最终回答「无可用 MCP 工具」。用同一 key 直接 `tools/call dsh_echo` → **403** `-32003 "Forbidden: tool is not in this api-key scope"`（`dsh-whitelist-direct-call.json`）。
- **缺必填参数**（原始 HTTP，`raw-missing-argument.json`）：`tools/call dsh_echo arguments {}` → HTTP 200 `result.isError=true`、`text="缺少必填参数: message"`、`resultType=complete`；echo 上游访问日志 38 行→38 行（零调用）。
- **禁用工具不可见/直调**：`tools/list` 只含 `dsh_echo`/`dsh_echo` 调用成功；`raw-disabled-tool.json`：直调 `dsh_disabled` → `-32602 "Unknown tool: dsh_disabled"`（dev 全量 scope 下工具不在 bundle；白名单 key 直调为 403，见上）。
- **凭据卫生**：抓包与 DSH 事件中 API key 命中 0 次（捕获日志 Authorization 均 `<redacted>`，共 6 处）；后端容器日志中两把 API key 明文命中 0 次、`Authorization` 行 0 次。

## 4. 对照 REQ-DSH

| 项 | 结果 | 依据 |
| --- | --- | --- |
| REQ-DSH1.1 首笔 discover/200/字段/无顶层 serverInfo | 通过 | `dsh-capture-dev.jsonl` 第 1 笔 |
| REQ-DSH1.2 后续现代头/`_meta`/Accept/无 initialize | 通过 | 三笔抓包 headers/`_meta` |
| REQ-DSH1.3 探测失败不降级 | 通过（错误 key） | `dsh-capture-jwt-wrong.jsonl` 仅 401 discover；DSH 报 401 |
| REQ-DSH1.4 仅 Streamable HTTP，无 stdio | 通过 | 配置-only `transport: streamable-http`；未提供 stdio 入口 |
| REQ-DSH2.1 只出现 dsh_echo，不出现 dsh_disabled | 通过 | `tools/list` = `[dsh_echo]` |
| REQ-DSH2.2 实际调用/上游命中/resultType | 通过 | DSH tool_call + echo 文本 + 抓包 call |
| REQ-DSH2.3 缺参 isError/上游零调用 | **通过（协议层 + DSH 真机，见 §6）** | 原始 HTTP 按同报文得 `isError:true` 且 echo 零调用；桌面 DSH agent 直接以 `{}` 调用 `dsh_echo`，DSH 记录 `McpToolError`/`Error: 缺少必填参数: message`，后端审计 FAIL、上游零调用 |
| REQ-DSH3 dev / jwt 正确 / 错误 / 过期 / 禁用 / 白名单 | 通过 | 见 §2/§3/§7/§8 |
| REQ-DSH4 证据/脱敏/不夸大 | 通过 | 本目录文件；§5 明确未验证项 |

## 5. 未执行 / 不声明

- **profile 范围**：Round 14 用隔离 `DSH_HOME` 的 headless profile 完成；Round 18 用户自行把 `mcpbridge` 挂入桌面 profile 并在其中完成真机验证，本 spec 未修改该 profile。
- **测试数据清理边界**：本轮创建的 `dsh-014-expired`/`dsh-014-disabled` 及旧 `r17-*` 测试 key 已 API 软删除，`dsh-mcpbridge-local` 保留；`DSH Echo Svc` / `DSH Or Auth Svc` 与 `dsh_echo`/`dsh_or` 夹具保留供用户当前桌面 DSH 联调。
- 桌面 `deepseek-account` 会话未在本轮 headless 使用（其需要登录态；官方 API key 在本机已失效）；本轮用本地 `local` provider（Qwen3.5-9B）驱动真实 DSH CLI + `dsh-mcp-client` + MCP SDK 2.2.0。
- **Dify / Codex / OpenClaw / WorkBuddy 未验证**；`stdio` 未实现、未验收；`resources`/`prompts` 不在本期。
- 上游 006/007 的其余任务（如 in-flight 取消自动化、bundle 缓存等）不因本记录视为已完成。

## 6. Round 18 补充：桌面 DSH 真机缺参（2026-12-29 19:49 +08）

> 本节补上 Round 14 明确标注未取得的 DSH 侧缺参证据，不使用隔离 DSH，也不依赖 9B 模型（由 DSH agent 直接将参数设为 `{}`）。

- **环境**：DSH **0.4.0-rc.1** 桌面会话；用户自行挂载的 `serverName: mcpbridge`、`transport: streamable-http`、`url: http://localhost:8080/mcp`、jwt 模式（`Authorization` 为 profile 内 literal Bearer，值不归档）。本 spec 未修改桌面 profile。
- **正常链路**：DSH 注册 `mcp__mcpbridge__dsh_echo`；DSH agent 调用 `message="dsh-live-smoke"` → `{"ok":true,"args":"message=dsh-live-smoke"}`；`dsh-echo` 访问日志记录 `GET /echo?message=dsh-live-smoke` 200。
- **缺参链路**：DSH agent 调用 `mcp__mcpbridge__dsh_echo`，`arguments={}`（无 `message`）→ DSH `tool/result` 为 `isError:true`、`error.name=McpToolError`、`error.code=MCP_TOOL_ERROR`、`content=[{"type":"text","text":"Error: 缺少必填参数: message"}]`。
- **后端/上游旁证**：`mcp_operation_log` id `12383390946693120` → `source=MCP`, `action=TOOLS_CALL`, `result=FAIL`, `target_name=dsh_echo`, `detail_json={"isError": true}`（2026-12-29 11:49:34.850 UTC）；`dsh-echo` 日志调用前 36 行→调用后 36 行，**上游零调用**。
- **归档**：[dsh-live-missing-argument.json](./dsh-live-missing-argument.json)（已脱敏，无 token/Authorization）；原始协议形状仍见 [raw-missing-argument.json](./raw-missing-argument.json)。
- **边界**：已取得 DSH 会话级错误事件（模型可见的 `tool/result`），未额外截桌面 GUI 截图；禁用 key 见 §8。

## 7. Round 18 补充：桌面 DSH 真机过期 key（2026-12-29 19:54–19:55 +08）

- 负例 key：`dsh-014-expired`（id `12383415161982976`，`expiresAt=2026-12-29T11:53:09Z`，查库 `is_expired=1`）。用户在桌面 profile 中填入该 key（literal Bearer，值不归档；已比对与过期 key 一致）。
- DSH 0.4.0-rc.1 于 19:54:52 重启后：`mcp-mcpbridge` 插件条目仍 `enabled/active`（`failOnStartupError=false`，DSH 本身未崩）；19:55:08 出现系统消息 `The earlier instructions supplied by MCP server "mcpbridge" no longer apply.`，并收到两个 `tool-removal` 事件（`mcp__mcpbridge__dsh_echo`、`mcp__mcpbridge__dsh_or`）；19:55:21 `list_mcp_resources` 返回 `Error: mcp-client(mcpbridge): server is disconnected`（`McpToolError` / `MCP_SERVER_UNAVAILABLE`）。无 dev 或 legacy 回退迹象。
- 同一过期 key 直连 `POST /mcp`：`server/discover` 与 `tools/list` 均为 **HTTP 401**，body 为 `{"jsonrpc":"2.0","id":null,"error":{"code":-32001,"message":"Unauthorized"}}`；当时 `/readyz` 为 200。
- 旁证：后端日志 0 处 token 明文、0 处 `Authorization`/`Bearer`；上游 `dsh-echo` 无 DSH 归属请求（19:55 快照最后访问仍是 11:47:33Z 的正常 key smoke；19:59 重建持久配置后仅有本机 setup probe）。
- 证据：[dsh-live-expired-key.json](./dsh-live-expired-key.json)。
- 边界：本项桌面 profile 直连 8080，未走脱敏抓包代理；401 原始报文由同一过期 key 直连复测取得，DSH 侧由工具移除/资源断开事件佐证；禁用 key 见 §8。

## 8. Round 18 补充：桌面 DSH 真机禁用 key（2026-12-29 20:02 +08）

- 负例 key：`dsh-014-disabled`（id `12383415151497216`，DB `status=DISABLED`，`expiresAt=2027-03-29T11:52:39.836Z` 未过期）。用户将桌面 profile 的 `Authorization` 换为该 key 并重启 DSH（20:02:02；profile token 与禁用 key 一致，值不归档）。
- 重启后 DSH 未注册 `mcpbridge` 工具或指令；20:02:38 `list_mcp_resources` 返回 `Error: mcp-client(mcpbridge): server is disconnected`（`McpToolError` / `MCP_SERVER_UNAVAILABLE`）；无 dev 或 legacy 回退。
- 同一禁用 key 直连 `POST /mcp`：`server/discover` 与 `tools/list` 均为 **HTTP 401**，body 为 `{"jsonrpc":"2.0","id":null,"error":{"code":-32001,"message":"Unauthorized"}}`；`/readyz` 为 200。
- 旁证：后端日志 0 处 token 明文、0 处 `Authorization`/`Bearer`；上游 `dsh-echo` 仅有 11:59:18Z 的本机 setup probe，DSH 归属请求 0。
- 证据：[dsh-live-disabled-key.json](./dsh-live-disabled-key.json)。
- 清理：测试后通过 API 软删除 `dsh-014-expired`、`dsh-014-disabled` 与旧 `r17-good`/`r17-expired`/`r17-disabled`，仅保留 `dsh-mcpbridge-local`；删除 `backend/target/dsh-r17-keys.json`。`dsh-echo` 与 `dsh_echo`/`dsh_or` 夹具保留供用户当前桌面 DSH 使用。
- 边界：桌面 profile 直连 8080，未走抓包代理；401 原始报文由同一禁用 key 直连复测取得，DSH 侧由重启后资源断开/无工具注册佐证。
