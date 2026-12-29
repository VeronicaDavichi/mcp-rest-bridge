# Design: DSH 0.4.0-rc.1 兼容性与真机验收（014-dsh-mcp-compat）

> 父 [001](../001-backend-scope/README.md) · 依赖 [006](../006-mcp-transports/README.md)、[007](../007-mcp-tool-runtime/README.md)、[008](../008-artifacts-ssrf/README.md) · 事实来源：本机 DSH 安装与 `@modelcontextprotocol/client@2.2.0` 源码（2026-12-28 只读调研）。
> 依据：`@deepseek-ai/dsh-mcp-client@0.4.0-rc.1` 的 README/`src`、`@modelcontextprotocol/client@2.2.0` 的 probe/headers/wire schema、dsh-doc skill。

## 目标与范围

把 DSH 作为**第一个必须打通**的真实客户端。验收对象是 DSH ↔ `/mcp`：现代 2026-07-28 协商、工具发现、调用、结果呈现、错误与鉴权。`/admin/mcp` 与 Apifox 不在本 spec；其它客户端后置。

## 事实基线（只读调研，2026-12-28）

| 项 | 事实 |
| --- | --- |
| 版本 | DSH **0.4.0-rc.1**；`@deepseek-ai/dsh-mcp-client` 0.4.0-rc.1；随附 `@modelcontextprotocol/client` / `core` **2.2.0** |
| 传输 | DSH 客户端支持 `stdio` 与 **`streamable-http`**（没有旧 SSE 客户端选项）；**本项目只做 `streamable-http`，不做 `stdio`**；HTTP 配置字段：`serverName`、`url`、`headers`、`toolCallTimeoutMs`（默认 60,000）、`startupTimeoutMs`、`failOnStartupError`、`reconnect` 等 |
| 协商 | SDK **先发 `server/discover`**（带现代 `_meta` 信封）；成功即全程固定 `2026-07-28`；探测失败才回退 legacy `initialize` |
| 工具命名 | `mcp__<serverName>__<rawName>`；`serverName` 须匹配 `[A-Za-z0-9_-]{1,32}`；非法字符归一为 `_`，超 64 字符或发生改写时追加 12 位哈希；**线上调用始终用 raw name** |
| 当前 profile | 已挂 `mcp-chrome-devtools`、`mcp-playwright`、`mcp-memory`、`mcp-leanspec`、`mcp-github`、`mcp-filesystem`、`mcp-apifox`、`mcp-dingtalk`、`mcp-qq`；**尚无 `mcpbridge`**。本 spec 不修改 profile |

## 决策（D1~D12）

| # | 决策 |
| --- | --- |
| D1 | **验收主路径 = 现代协议**。DSH 连 `/mcp` 时第一笔必须是 `server/discover` 且成功，随后 `tools/list`、`tools/call` 都按 `2026-07-28`。DSH 回退 `initialize` 后能连通**不算**现代协议验收通过；必须用报文证据区分。 |
| D2 | **传输/端点**：**只做 `streamable-http`，不做 `stdio`**——不提供 stdio 启动器/包装命令/桥接器，DSH 验收不使用 stdio 模式。DSH 配置 `transport: "streamable-http"`、`url: "http://<host>:8080/mcp"`（经 nginx 则 `/mcp`，路径不得改写）。**不得**让 DSH 走 `/sse`；`/mcp` 必须同时保留形二与形三（D1 主路径是形三）。 |
| D3 | **探测与信封**：`POST /mcp`，`method:"server/discover"`；`params._meta` 必含 `io.modelcontextprotocol/protocolVersion:"2026-07-28"`、`io.modelcontextprotocol/clientCapabilities:{}`；可带 `io.modelcontextprotocol/clientInfo`。所有现代 request 都须带该 `_meta` 信封；未知扩展键忽略。缺/错 `_meta` 的必填键 → `-32602`（HTTP 400），不是回退 legacy。 |
| D4 | **请求头**：`MCP-Protocol-Version: 2026-07-28`（= `_meta` 版本）；`Mcp-Method` = body.method；`Mcp-Name` 仅对需要的方法（我们只有 `tools/call`，值 = raw 工具名）；`Accept` 须同时含 `application/json` 与 `text/event-stream`；`Content-Type: application/json`。DSH 对不安全字符用 `=?base64?{UTF-8 base64}?=` 编码 `Mcp-Name`，服务端按 006 M14 解码比较。`Mcp-Param-*` 与未知头**忽略**（我们未声明 `x-mcp-header`）。 |
| D5 | **discover 结果**：`{supportedVersions:["2026-07-28"], capabilities:{tools:{listChanged:false}}\|{}, instructions, ttlMs:60000, cacheScope:"private", resultType:"complete"}`；工具集空时 `capabilities:{}`；**无顶层 `serverInfo`**、**无 `protocolVersions`**；可选 `_meta["io.modelcontextprotocol/serverInfo"]`。`instructions` 用 M6 固定句（DSH 上限 32,768 UTF-8 字节，本句远低于）。 |
| D6 | **结果形状**：所有现代 result 必含 `resultType:"complete"`（DSH SDK 缺它直接判 `missing required resultType`）；`tools/list` 必含 `ttlMs`、`cacheScope`、`tools`，无 `nextCursor`（全量、不分页）；`tools/call` = `{content, isError?, resultType:"complete"}`。**不输出 `structuredContent`、不声明 `outputSchema`**（007 RT15）；DSH 按 `text`/`image`/`resource_link` 投影，audio/嵌入资源按其客户端规则降级为诊断文本，不算服务端协议失败。 |
| D7 | **工具与 schema**：`serverName` 用 `mcpbridge`（示例），工具对外名 `mcp__mcpbridge__<rawName>`。冒烟工具名用纯小写 `[a-z0-9_]{1,40}`（避免 `.` 被 DSH 归一为 `_` 后与日志/说明不一致；线上仍用 raw name）。`inputSchema` 只用 007 RT6 的基础 JSON Schema（`type/properties/required/additionalProperties/minLength/minItems/description`）；不加 `x-mcp-header`。DSH 对被声明的 `outputSchema` 用 Ajv 校验 `structuredContent`，我们两者都不声明（RT15）；`inputSchema` 透传给模型，基础 JSON Schema 即可。 |
| D8 | **鉴权**：阶段 0 主验 `MCP_AUTH_MODE=dev`（无需 `Authorization`，固定租户/dev ROOT，006 M4）；009 落地后补 `jwt`：DSH 配置 `headers.Authorization: Bearer <api-key>`，服务端只认 api-key、忽略 cookie/JWT。DSH 该条目不用 OAuth、不用 cookie；token 只从环境/凭据注入，**不进仓库、spec、日志或证据**。 |
| D9 | **冒烟数据**：专用测试租户；上游用本地 echo/mock（不指向真实业务）。最少 1 个 `GET` 工具 `dsh_echo`：动态 query 参数 `message`（required），上游回显 JSON；1 个禁用工具 `dsh_disabled` 用于可见性负例；可选 1 个 `image/*` 工具验证 DSH 图片投影。数据验证后清理。 |
| D10 | **证据**：① 验证环境脱敏抓包/反代/专用夹具：首笔 `server/discover` 的 method、HTTP 200、现代 `_meta` 键、响应 `supportedVersions/ttlMs/cacheScope/resultType`；后续 `tools/list`、`tools/call` 的 `Mcp-Method`/`Mcp-Name`；`Authorization` 仅记 `<redacted>`。② DSH 侧工具可见 + 调用记录/UI 截图或日志。③ 上游 mock 命中与入参。④ 版本/提交/时间。**不得为取证打开生产请求体日志**（012 O10 不变）。 |
| D11 | **失败诊断**：只有 `initialize` 无 `server/discover` → 探测失败，按本行清单排错并判未通过；`protocolVersions`/`serverInfo` 顶层、缺 `resultType`/`ttlMs`/`cacheScope`、`Mcp-Method`/`Mcp-Name` 不一致、`Accept` 缺项、强制会话头、把 `tools/call` 业务错误当 JSON-RPC error，均按 006/007 修正。 |
| D12 | **边界/非声明**：DSH profile 的安装与改配置是**真机执行时**步骤，必须先经用户批准；本次只读调研不改。未执行真机前，001/012 只能写「DSH 兼容已设计，未验证」；Dify/Codex/OpenClaw/WorkBuddy 仍无实证。 |

## 挂载配置（示意，实际由用户在验证时批准）

配置-only bundle 的 `cordis.patch.yml` 条目（`id` 为例；token 用环境变量，不写明文；`dev` 模式可省略 `headers`）：

```yaml
- insert:
    - id: mcp-mcpbridge
      name: '@deepseek-ai/dsh-mcp-client'
      config:
        serverName: mcpbridge
        transport: streamable-http
        url: http://127.0.0.1:8080/mcp
        headers:
          Authorization: !!js '`Bearer ${process.env.MCP_BRIDGE_API_KEY}`'
        failOnStartupError: true
        toolCallTimeoutMs: 60000
```

- `jwt` 用 `Authorization`；`dev` 留空。不要同时配 OAuth 与 `Authorization`。
- 配置变更/重载由 DSH 管理；验证前确认 `serverName` 未占用、目标 URL 可达、后端 `/readyz` 为 UP。

## 验收流程

1. **协议夹具先绿**：原始 HTTP 复现 DSH 的 discover/list/call 报文（含命名空间 `_meta`、现代头、`Accept`），并断言 D5/D6 字段；负例覆盖缺 `resultType`、错 `Mcp-Method`、缺 `Accept` 项、legacy-only 探测。
2. **挂载**（用户批准）：DSH 加上述配置，重启/重载；确认没有落到 `initialize` 兜底。
3. **真机互通（dev）**：DSH 出现 `mcp__mcpbridge__dsh_echo`；调用带 `message:"dsh-smoke"`；上游命中、DSH 结果可见；确认不存在 `mcp__mcpbridge__dsh_disabled`。
4. **负例/鉴权**：缺 `message` → DSH 可见 `isError`，上游不调用；`jwt` 用正确 api-key 可通、错误 api-key 启动失败/无工具（401，不退 dev/legacy）；白名单 token 只看到授权工具。
5. **取证/收尾**：按 D10 归档；更新 001/012 与真机记录；清理测试工具/数据。若 DSH 未实际运行，本 spec 保持 planned 并写「未验证」。

## 通过判据（全部满足才算 DSH 可通）

- [x] 服务端抓到 DSH 首笔 `server/discover`（非 `initialize`）且 200，`supportedVersions` 含 `2026-07-28`，`ttlMs/cacheScope/resultType` 齐全，无顶层 `serverInfo`/`protocolVersions`。
- [x] 后续 `tools/list`/`tools/call` 为现代请求，`MCP-Protocol-Version`/`Mcp-Method`/`Mcp-Name` 与 body 一致，`Accept` 两项齐全。
- [x] DSH 实际列出并成功调用 `mcp__mcpbridge__dsh_echo`；上游收到预期请求；结果在 DSH 可见。
- [x] 缺参 → `isError` 且上游零调用；禁用/不可见工具不出现、直调不成功；鉴权模式符合 D8。
- [x] 证据无凭据；其它客户端未被声称为已验证。

## 不做 / 后续

- 改 DSH 本体/写 DSH 插件、`stdio`（不提供、不验收）、OAuth、`resources`/`prompts`、`subscriptions/listen`/工具变更推送（DSH 按 `ttlMs` 缓存 `tools/list`，变更后等待缓存过期/重连；`listChanged:false`）、把 legacy 回退当验收、Dify/Codex/OpenClaw/WorkBuddy、Apifox 导入源（→016）、管理面 MCP。
