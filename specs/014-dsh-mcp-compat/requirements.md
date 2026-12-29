# Derived Requirements: DSH 兼容性与真机验收（014-dsh-mcp-compat）

> Related: [design.md](./design.md) · 父 [001](../001-backend-scope/README.md) · 依赖 [006](../006-mcp-transports/requirements.md)、[007](../007-mcp-tool-runtime/requirements.md)

## 0. 项目文档摘要（docs/ 全量扫描）

`docs/` 为扁平结构（无子目录），本 spec 采用：

| 文件 | 要点 |
| --- | --- |
| docs/设计基线.md | 红线 R1/R4/R8/R17/R18/R19；D 类承载缺口；真实客户端验收口径 |
| docs/MCP-Server对外接口设计.md | §3.3/3.4 现代形态与 era 路由；§4.1 `server/discover` 与头-体一致；§5 api-key 作用域、列表≠鉴权；§6.2 `resultType/ttlMs/cacheScope`；§6.3 协议错误 vs 工具 `isError`；§10.5 客户端兼容性 |
| docs/前后端交互接口设计.md | §3.1 统一信封/错误码；§4.1 护栏（dev/jwt、`/mcp` 只认 api-key、忽略 Cookie/JWT）；§5.13 api-key 创建、默认 90 天、禁用即时 `40100`、白名单 |
| docs/数据库设计.md | §8.3 `mcp_client_token`（status/expires_at/scope）；§8.4 可见范围；§12.4「缺省即最严」 |
| docs/设计决策记录.md | A2 dev 护栏、A6 token 格式、D8 过期默认、#18/#20；真实客户端兼容性论证 |
| docs/数据库兼容性评估.md | 本 spec 不改 schema/迁移；双库夹具由 012 的 CI 覆盖 |
| docs/管理面MCP设计.md | 阶段 3 的 `/admin/mcp`，不在本 spec 范围（014 只验数据面 `/mcp`） |

## Derived Requirements

### REQ-DSH1: 现代协议协商（P0）

**User Story**: DSH 连接后按 2026-07-28 工作，而不是悄悄回退旧协议。

**Acceptance Criteria**:
1. GIVEN DSH 0.4.0-rc.1 以 Streamable HTTP 连 `/mcp` WHEN 建立连接 THEN 首笔为 `server/discover`（带命名空间 `_meta`），HTTP 200，`supportedVersions` 含 `2026-07-28`，结果含 `ttlMs/cacheScope/resultType`；无顶层 `serverInfo`/`protocolVersions`。
2. GIVEN discover 成功 WHEN 后续请求 THEN `MCP-Protocol-Version`、`Mcp-Method`、`tools/call` 的 `Mcp-Name` 与 body 一致，`Accept` 同时含 JSON/SE；全程无 `initialize` 兜底。
3. GIVEN 探测失败或只出现 legacy `initialize` THEN 验收判失败；回退连通不算现代协议通过。
4. GIVEN 交付范围 THEN 只提供 Streamable HTTP `/mcp`；**不实现、不验收 stdio**（无 stdio 启动器/包装命令/桥接器）。

**Priority**: P0

### REQ-DSH2: 工具发现、调用与结果（P0）

**User Story**: 模型能在 DSH 中看到并真正调用我们发布的工具。

**Acceptance Criteria**:
1. GIVEN 租户有启用的 `dsh_echo`（GET + 动态 required `message`）与禁用的 `dsh_disabled` WHEN DSH 同步 THEN 只出现 `mcp__mcpbridge__dsh_echo`；`tools/list` 现代结果字段齐全。
2. GIVEN DSH 调用 `dsh_echo` 且 `message="dsh-smoke"` THEN 上游收到预期查询参数，DSH 结果可见且为正常 `content`；`tools/call` 结果含 `resultType:"complete"`，不要求 `structuredContent`。
3. GIVEN 缺 `message` THEN 返回 `isError:true`（HTTP 200 的正常 result），DSH 可见错误、上游零调用；服务端不崩溃、不回落 JSON-RPC 业务错误。

**Priority**: P0

### REQ-DSH3: 鉴权与可见性（P1）

**User Story**: dev 能快速验收；jwt 模式下 DSH 也不能绕过鉴权。

**Acceptance Criteria**:
1. GIVEN `MCP_AUTH_MODE=dev` WHEN DSH 无 `Authorization` 连接 THEN 可通；固定租户/dev ROOT 生效。
2. GIVEN `jwt` 与正确 api-key WHEN DSH 带 Bearer 连接 THEN 可通；错误/过期/禁用 key → 401、DSH 侧失败，不降级为 dev 或 legacy 兜底。
3. GIVEN 白名单 token 不含 `dsh_echo` WHEN DSH 同步/直调 THEN 列表不出现、直调 403；测试工具与数据验证后清理。

**Priority**: P1

### REQ-DSH4: 证据与不实声明（P0）

**User Story**: 验收结论可复核，且不夸大覆盖范围。

**Acceptance Criteria**:
1. GIVEN 真机执行 WHEN 归档 THEN 含脱敏的 `server/discover`/`tools/list`/`tools/call` 报文、DSH 工具调用记录、上游命中、DSH/SDK/后端版本与时间；`Authorization` 已脱敏。
2. GIVEN 未实际执行或只跑 legacy WHEN 汇报 THEN 明确「DSH 未验证/仅 legacy」，不得写「DSH 已验证」；Dify/Codex/OpenClaw/WorkBuddy 不得被声称为已验证。

**Priority**: P0

## Success Criteria

- [x] REQ-DSH1~REQ-DSH4 通过；DSH 0.4.0-rc.1 实际连通且现代协商证据齐全（REQ-DSH1/DSH2/DSH4 与 REQ-DSH3.2 的过期/禁用 key 均真机实测；负例与旧测试 key 已清理；`DSH Echo Svc`/`DSH Or Auth Svc` 联调夹具保留供用户当前桌面 DSH）
- [x] 执行后更新 001/012 并附证据；未执行项未写「已验证」；`./harness/verify-spec.sh` exit 0
