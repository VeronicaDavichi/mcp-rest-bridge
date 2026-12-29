# Implementation: DSH 兼容性与真机验收（014-dsh-mcp-compat）

> 状态：**complete**（Round 14 + Round 18，2026-12-29）。对应 [README](./README.md) · [requirements](./requirements.md) · [tasks](./tasks.md) · 证据 [evidence/verification.md](./evidence/verification.md)。

## 结论

用 **DSH 0.4.0-rc.1** 真实客户端（随附 `@deepseek-ai/dsh-mcp-client 0.4.0-rc.1`、`@modelcontextprotocol/client 2.2.0`）经 Streamable HTTP 连后端 `/mcp`，在**隔离的 `DSH_HOME` + headless profile + 配置-only `--patch`** 下完成 dev 与 jwt 真机互通：

- 首笔即 `server/discover`（现代报文），**全程无 `initialize`**；协商到 `2026-07-28`，`tools/list` 只出现 `dsh_echo`，真实模型调用成功、上游 echo 命中。
- jwt 模式正确 api-key 成功；错误 key 首笔 discover 即 401 且 DSH 启动失败、不降级；白名单 key 下 `tools/list` 为空、直调 `dsh_echo` 403。
- 缺参 `isError:true`（上游零调用）先在协议层验证；Round 18 已在用户桌面 DSH 会话中由 DSH agent 直接以 `{}` 调用 `mcp__mcpbridge__dsh_echo`，取得 `McpToolError` / `Error: 缺少必填参数: message`。禁用工具 `-32602` 仍为协议层证据。
- 过期/禁用 key（Round 18b/c）：桌面 DSH 重启后均无法注册 `mcpbridge`；过期 key 移除已有工具并提示指令失效，禁用 key 重启后资源查询仍 disconnected；同一 key 直连 `/mcp` 均 401 `-32001`，无 dev/legacy 回退。
- 未修改用户现有桌面 profile / 凭据；临时 DSH home、凭据副本、API key 文件、抓包代理与实验容器均已清理。**未执行/未验证项见文末**，不宣称 Dify/Codex/OpenClaw/WorkBuddy 或 stdio 已验证。

## 环境与隔离

| 项 | 值 |
| --- | --- |
| 时间 | 2026-12-29 03:20–03:35 Asia/Shanghai（UTC 2026-12-28 19:20–19:35） |
| DSH | Desktop FileVersion 与 CLI `--version` 均 `0.4.0-rc.1`；`dsh-mcp-client 0.4.0-rc.1`、`@modelcontextprotocol/client 2.2.0`（见 `evidence/dsh-version.txt`） |
| 后端 | 工作树 `mcp-rest-bridge 0.1.0-SNAPSHOT`（HEAD `3c8bc7f` + 未提交实现）；Docker 镜像 JDK 25，dev 后切 prod+jwt；MySQL 8.0.36 / Redis 7.4 |
| 上游 | 本地 nginx 容器 `dsh-echo`：GET `/echo` 回显 `$args`（`{"ok":true,"args":"..."}`） |
| 抓包 | Windows 本机 Python 反代 `127.0.0.1:18090` → `127.0.0.1:8080`；`Authorization`/`Cookie` 一律写 `<redacted>`；未开启后端请求体日志 |
| DSH 配置 | 临时 `DSH_HOME=backend/target/dsh-home-real`，`--profile headless` + `--patch`；MCP 条目为 `serverName: mcpbridge`、`transport: streamable-http`、`url: http://127.0.0.1:18090/mcp`、`failOnStartupError: true`；jwt 用 `Authorization: Bearer ${MCP_BRIDGE_API_KEY}`（进程 env 注入） |
| 模型 | 本机模型网关 `http://127.0.0.1:28282/v1` 的 `Qwen3.5-9B`（临时 `llm-pi-ai` + `agent-default-model` patch）；未用桌面 `deepseek-account` 会话，未改用户配置；`LOCAL_API_KEY` 只入进程 env，不落盘不打印 |
| 用户 profile | `C:\Users\Administrator\.dsh\profiles\desktop` 未修改；无新增/修改 `mcp-apifox` 等既有条目 |

## 真机结果（证据见 `evidence/`）

| 场景 | 结果 | 证据 |
| --- | --- | --- |
| dev 正向 | discover 200 → `tools/list` 200 `[dsh_echo]`（无 `dsh_disabled`）→ `tools/call` 200 `isError=false`、`resultType=complete`、text `{"ok":true,"args":"message=dsh-smoke"}`；DSH `tool_call mcp__mcpbridge__dsh_echo` / `tool_result completed`；全程无 `initialize` | `dsh-capture-dev.jsonl`、`dsh-real-run-dev.jsonl` |
| discover 字段 | `MCP-Protocol-Version: 2026-07-28`、`Mcp-Method: server/discover`、`Accept` 含 JSON+SE；请求 `_meta` 含 `io.modelcontextprotocol/protocolVersion|clientInfo|clientCapabilities`；响应 `supportedVersions=[2026-07-28]`、`ttlMs=60000`、`cacheScope=private`、`resultType=complete`、capabilities；无顶层 `serverInfo`/`protocolVersions` | `dsh-capture-dev.jsonl` 第 1 笔 |
| jwt 正确 key | 三笔均 200；抓包 `auth=<redacted>`；`tool_call` message `jwt-smoke`，结果 `{"ok":true,"args":"message=jwt-smoke"}` | `dsh-capture-jwt.jsonl`、`dsh-real-run-jwt.jsonl` |
| jwt 错误 key | 仅 `server/discover` → **401 `-32001`**；DSH stderr `SdkHttpError: Version negotiation failed: the server requires authorization (HTTP 401)`；无工具、无回退、无 `initialize` | `dsh-capture-jwt-wrong.jsonl`、`dsh-real-run-jwt-wrong.err` |
| 白名单 key | discover 200、`tools/list` 200 且 0 工具；DSH 答无可用 MCP 工具；同 key 直调 `dsh_echo` → **403 `-32003`** `Forbidden: tool is not in this api-key scope` | `dsh-capture-whitelist.jsonl`、`dsh-real-run-whitelist.jsonl`、`dsh-whitelist-direct-call.json` |
| 缺必填参数 | 原始 HTTP `tools/call arguments {}` → HTTP 200 `isError:true`、text `缺少必填参数: message`、`resultType=complete`；echo 访问日志 38→38 行（零调用） | `raw-missing-argument.json` |
| 禁用工具 | 直调 `dsh_disabled` → `-32602 Unknown tool: dsh_disabled` | `raw-disabled-tool.json` |
| 凭据卫生 | 抓包/DSH 事件中 API key 明文命中 0；Authorization 均 `<redacted>`（6 处）；后端容器日志中 key 命中 0、`Authorization` 行 0 | 本轮检查记录于 `verification.md` §3 |

## 协议夹具（T-DSH1）

新增 `backend/src/test/java/com/veronicadavichi/mcprestbridge/it/DshProtocolFixtureTest.java`（dev 上下文，2 用例，JDK `HttpServer` daemon 线程 echo 上游）：

1. DSH 形状现代请求 `server/discover` → `tools/list` → `tools/call`：命名空间 `_meta`、现代头、`Accept`、base64 `Mcp-Name`；仅 `dsh_echo` 可见；缺参 `isError:true` 且上游计数不变；禁用工具 `-32602`；无 `structuredContent`；无 `initialize`。
2. 负例：缺 `_meta` → `-32602`；错 `Mcp-Method` → `-32020`；`Accept` 缺项 → `-32600`；版本不支持 → `-32022` 且 `data.supported`；legacy `initialize` 仍可用（非主路径）。

## 验证

- 全量双库 `mvn -B -ntp verify`：**212 tests / 69 suites / 0 errors / 0 failures**（MySQL 与 PostgreSQL；DSH 夹具单类 MySQL 0.314s、PG 0.213s；`backend/target/reports-mysql|reports-pg`）。新增 2 用例来自本 spec，其余基线 210/68。
- 单类 MySQL/PG 运行时，PG 在仅跑单个类时曾出现 Surefire 退出等待 30s（`System.exit` 后非守护清理线程）；全量运行未见该报错且两库均绿。夹具 HTTP 上游已使用 daemon 线程。
- 文档：`check_spec.py`、`harness/verify-spec.sh`、断链检查、`backend/scripts/ci-gates.py` 见 Round 14 收尾记录。
- 实验栈已清理：`dsh-echo` 容器、compose 栈与卷、`deploy/.env`、临时 `DSH_HOME`（含凭据副本）、`dsh-keys.json`、抓包代理均已移除。

## Round 18 补充：桌面 DSH 真机缺参、过期与禁用 key（2026-12-29 19:47–20:03 +08）

- 用户手动把 `mcpbridge` 配置加入其桌面 DSH profile（`serverName=mcpbridge`、`streamable-http`、`url=http://localhost:8080/mcp`、jwt 模式；`Authorization` 为 profile 内的 literal Bearer，值不归档）；本 spec 未修改该 profile。隔离 headless 证据仍保留，但本轮未使用隔离方式。
- 正常链路：桌面 DSH 注册 `mcp__mcpbridge__dsh_echo`；由 DSH agent 直接调用 `message="dsh-live-smoke"` → `{"ok":true,"args":"message=dsh-live-smoke"}`；上游 `dsh-echo` 访问日志记录 `GET /echo?message=dsh-live-smoke` 200（`Java-http-client/25.0.5.1`）。
- 缺参链路：由 DSH agent 直接用空参数 `{}` 调用 `mcp__mcpbridge__dsh_echo`（不经过 9B 模型）→ DSH `tool/result` 记录 `isError=true`、`error.name=McpToolError`、`error.code=MCP_TOOL_ERROR`、文本 `Error: 缺少必填参数: message`；后端 `mcp_operation_log` id `12383390946693120` 为 `TOOLS_CALL / FAIL / dsh_echo / {"isError": true}`；`dsh-echo` 日志调用前后均为 36 行（上游零调用）。
- 证据：[evidence/dsh-live-missing-argument.json](./evidence/dsh-live-missing-argument.json)（无 token/Authorization）+ [evidence/raw-missing-argument.json](./evidence/raw-missing-argument.json)。

### 过期 key（2026-12-29 19:54–19:55 +08）

- 负例 key：`dsh-014-expired`（id `12383415161982976`，`expiresAt=2026-12-29T11:53:09Z`，查库 `is_expired=1`）。用户在桌面 profile 中填入该 key（literal Bearer，值不归档；已比对与过期 key 一致）。
- DSH 0.4.0-rc.1 于 19:54:52 重启；`mcp-mcpbridge` 插件条目仍 `enabled/active`（`failOnStartupError=false`，DSH 本身未崩）。19:55:08 出现系统消息 `The earlier instructions supplied by MCP server "mcpbridge" no longer apply.`，并收到两个 `tool-removal` 事件（`mcp__mcpbridge__dsh_echo`、`mcp__mcpbridge__dsh_or`）；19:55:21 `list_mcp_resources` 返回 `Error: mcp-client(mcpbridge): server is disconnected`（`McpToolError` / `MCP_SERVER_UNAVAILABLE`）。无 dev 或 legacy 回退。
- 同一过期 key 直连 `POST /mcp`：`server/discover` 与 `tools/list` 均为 **HTTP 401**，body 为 `{"jsonrpc":"2.0","id":null,"error":{"code":-32001,"message":"Unauthorized"}}`；当时 `/readyz` 为 200。
- 旁证：后端日志 0 处 token 明文、0 处 `Authorization`/`Bearer`；上游 `dsh-echo` 无 DSH 归属请求（19:55 快照最后访问仍是 11:47:33Z 的正常 key smoke；19:59 重建持久配置后仅有本机 setup probe）。
- 证据：[evidence/dsh-live-expired-key.json](./evidence/dsh-live-expired-key.json)。
- 边界：桌面 profile 直连 8080，未走抓包代理；401 原始报文由同一过期 key 直连复测，DSH 侧由工具移除/资源断开事件佐证。

### 禁用 key（2026-12-29 20:02 +08）

- 负例 key：`dsh-014-disabled`（id `12383415151497216`，DB `status=DISABLED`，未过期）。用户将桌面 profile Authorization 换为该 key 并重启 DSH（20:02:02）。
- 重启后 DSH 未注册 mcpbridge 工具或指令；20:02:38 `list_mcp_resources` 返回 `Error: mcp-client(mcpbridge): server is disconnected`（`McpToolError` / `MCP_SERVER_UNAVAILABLE`）；无 dev/legacy 回退。
- 同一禁用 key 直连 `/mcp`：`server/discover` 与 `tools/list` 均 **HTTP 401** `-32001 Unauthorized`；`/readyz` 200；后端日志 0 处 token/`Authorization`/`Bearer`；`dsh-echo` 仅有 11:59:18Z 本机 setup probe，DSH 归属请求 0。
- 证据：[evidence/dsh-live-disabled-key.json](./evidence/dsh-live-disabled-key.json)。
- 清理：`dsh-014-expired`、`dsh-014-disabled` 与旧 `r17-good`/`r17-expired`/`r17-disabled` 已通过 API 删除；`dsh-mcpbridge-local` 保持 ACTIVE；删除 `backend/target/dsh-r17-keys.json`。`dsh-echo` 上游与 `dsh_echo`/`dsh_or` 联调夹具保留供用户当前桌面 DSH 使用。
- 边界：桌面 profile 直连 8080，未走抓包代理；未额外截取桌面 GUI 截图。

## 边界 / 不声明（014 已完成验收）

- **T-DSH4 已勾（Round 18b/c）**：错误/过期/禁用 key 均返回 401 且 DSH 失败不降级；白名单与正确 key 见 Round 14；负例与旧测试 key 已清理。
- **联调夹具保留**：`dsh-echo` 容器与 `DSH Echo Svc` / `DSH Or Auth Svc`、`dsh_echo`/`dsh_or` 保留供用户当前桌面 DSH 联调（非遗留凭据）；若要严格清空 D9 冒烟夹具需另行确认，因为清空后当前 DSH 将变为 0 工具。
- **T-DSH2 profile 边界**：Round 18 用户已自行把 `mcpbridge` 挂入桌面 profile 并完成真机互通（含错误/过期/禁用 key 负例切换）；本 spec 未修改用户 profile，仍保留隔离 headless 证据。
- 其它真实客户端（Dify/Codex/OpenClaw/WorkBuddy）未验证；`stdio` 不实现、不验收；`resources`/`prompts` 不在本期。
- 上游 [006](../006-mcp-transports/README.md)（Round 15）与 [007](../007-mcp-tool-runtime/README.md)（Round 16）均已完成；014 全部验收完成，状态 **complete**。
- 证据中 `dsh-real-run-jwt-wrong.jsonl` 含 DSH 重试/事件流，体积较大（16.6KB）；只保留必要文件，未归档本地模型凭据或原始 `Authorization`。
