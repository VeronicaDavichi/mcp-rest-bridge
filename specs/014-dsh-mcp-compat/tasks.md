# Tasks: DSH 兼容性与真机验收（014-dsh-mcp-compat）

> Related: [requirements.md](./requirements.md) · [design.md](./design.md) · 父 [001](../001-backend-scope/README.md) · 依赖 [006](../006-mcp-transports/README.md)、[007](../007-mcp-tool-runtime/README.md)

## Implementation Strategy

- 先做**协议夹具**：把 DSH SDK 的真实探测/请求形状固化成可重复的原始 HTTP 测试；再经用户批准挂载 DSH 做真机。
- 主验收是**现代 2026-07-28**；legacy 回退只作故障诊断，不能算通过。
- 所有真机测试用专用租户/本地 mock；证据脱敏；不修改 DSH profile 直到 T-DSH2。

## Phase D1: 协议夹具

- [x] **T-DSH1** 现代报文夹具：`server/discover`（DSH 形状）→ `tools/list` → `tools/call`；断言 `supportedVersions/ttlMs/cacheScope/resultType`、命名空间 `_meta`、现代头、`Accept`；负例（缺 `resultType`、错 `Mcp-Method`、缺 Accept 项、`protocolVersions`/顶层 `serverInfo` 不出现），并确认旧 `initialize` 路径仍可用但不是主路径
  - Test: 原始 HTTP + 006/007 断言；模拟 DSH 的 `Mcp-Name` 编码；错误映射 -32020/-32602/-32022
  - Refs: REQ-DSH1, D1~D6
  - 已完成：`DshProtocolFixtureTest`（2 用例，MySQL/PG）；真实 DSH 抓包与夹具互证（[implementation.md](./implementation.md)）

## Phase D2: DSH 挂载与真机互通

- [x] **T-DSH2** 经用户批准，以配置-only bundle 挂载 `mcpbridge`（`serverName`、`streamable-http`、`/mcp`、`dev` 无头或 jwt `Authorization`）；确认 profile/URL 可用、未复用既有 serverName、无明文 token 入库
  - Test: 重启/重载后无启动错误；不修改现有 mcp-apifox 等条目；不新增 stdio 入口/脚本
  - Refs: REQ-DSH1, D2/D8, D12
  - 已完成（隔离范围）：临时 `DSH_HOME` 的 headless profile + 配置-only `--patch`；`serverName: mcpbridge`、`transport: streamable-http`、`/mcp`；未改用户桌面 profile/既有条目；jwt 凭据用 env 注入、不入库；无 stdio
- [x] **T-DSH3** dev 真机冒烟：`dsh_echo` 可见、调用成功、上游命中；`dsh_disabled` 不出现；缺参 `isError`；抓取现代 discover/list/call 报文并归档
  - Test: DSH 会话中实际调用；服务端脱敏抓包；证据含版本/时间/提交
  - Refs: REQ-DSH1, REQ-DSH2, REQ-DSH4, D9/D10
  - 已完成（Round 14 + Round 18）：Round 14 的可见性/真实调用/上游命中/无 `dsh_disabled`/抓包归档通过（`dsh-capture-dev.jsonl`、`dsh-real-run-dev.jsonl`）；Round 18 在桌面 DSH 0.4.0-rc.1（真实 `dsh-mcp-client`、jwt + 用户 key）由 DSH agent 直接调用 `mcp__mcpbridge__dsh_echo`，参数 `{}` → DSH `tool/result` 为 `isError=true`、`McpToolError`/`MCP_TOOL_ERROR`、文本 `Error: 缺少必填参数: message`；后端审计 `TOOLS_CALL FAIL dsh_echo {"isError": true}`，上游 `dsh-echo` 日志 36→36 行（零调用）。证据：`evidence/dsh-live-missing-argument.json`、`raw-missing-argument.json`

## Phase D3: 鉴权/负例与收尾

- [x] **T-DSH4** jwt 模式：正确 api-key 可通、错误/过期/禁用 key 401 且 DSH 失败不降级；白名单越权 403/不列出；清理测试数据
  - Test: 三组 key；服务端日志无 Authorization 明文；dev 回归仍通
  - Refs: REQ-DSH3, D8/D11
- 已完成（Round 14 + Round 18）：正确 key 通、错误 key 401 且 DSH 失败不降级、白名单 0 工具且直调 403、日志无明文；**过期 key**（19:54 重启后工具被移除、指令失效、资源 `MCP_SERVER_UNAVAILABLE`）与**禁用 key**（20:02 重启后资源 `MCP_SERVER_UNAVAILABLE`）均在桌面 DSH 真机验证，同一 key 直连 `/mcp` 的 `server/discover`/`tools/list` 均 401 `-32001`，无 dev/legacy 回退。证据：`evidence/dsh-live-expired-key.json`、`evidence/dsh-live-disabled-key.json`。清理：`dsh-014-expired`/`dsh-014-disabled` 与旧 `r17-*` 测试 key 已 API 删除，`dsh-mcpbridge-local` 保留；`dsh_echo`/`dsh_or` 联调夹具保留供用户当前桌面 DSH 使用
- [x] **T-DSH5** 证据归档与状态更新：写 `docs` 外的验证记录（或用户指定位置），更新 001/012 的 DSH 状态；明确其它客户端未验证；`check_spec`/verify 绿
  - Test: 证据清单逐项；`./harness/verify-spec.sh` exit 0；无 `protocolVersions`/`_meta.protocolVersion` 残留
  - Refs: REQ-DSH4, D10/D12
  - 已完成：`evidence/verification.md` + 13 个证据文件；001/012 已更新；`check_spec`/`verify-spec`/断链/尺寸/ci-gates 结果见 001 README

## Verification Checklist

- [x] T-DSH1~T-DSH5 完成；DSH 0.4.0-rc.1 现代协商证据齐全（T-DSH1~D5 全部已勾）
- [x] 未执行项不写「已验证」；`./harness/verify-spec.sh` exit 0
