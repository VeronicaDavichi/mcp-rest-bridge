---
status: complete
created: 2026-12-28
priority: high
tags:
- mcp
- dsh
- compatibility
- verification
parent: 001-backend-scope
created_at: 2026-12-28T11:02:48.271128200Z
updated_at: 2026-12-29T12:09:03.604955700Z
completed_at: 2026-12-29T12:09:03.604955700Z
transitions:
- status: in-progress
  at: 2026-12-28T19:44:19.284480200Z
- status: complete
  at: 2026-12-29T12:09:03.604955700Z
type: design-first
---
# DSH 0.4.0-rc.1 兼容性与真机验收

> **Status**: complete · **Priority**: high · **Created**: 2026-12-28
> **工作流**: Design-First · **第一真实客户端**：DSH（用户定案，先于 Dify/Codex/OpenClaw/WorkBuddy）

## Spec Files

- [design.md](./design.md) — D1~D12：DSH 探测/现代报文、挂载配置、冒烟工具、验收证据与失败诊断
- [requirements.md](./requirements.md) — REQ-DSH1~REQ-DSH4
- [tasks.md](./tasks.md) — 5 个任务：协议夹具 → 挂载 → 真机互通 → 鉴权/负例 → 证据归档
- [implementation.md](./implementation.md) — Round 14 真机验收、夹具 + Round 18 桌面 DSH 缺参 isError、过期/禁用 key 与清理边界

## 一句话

把 DSH 0.4.0-rc.1（`dsh-mcp-client` 0.4.0-rc.1 / MCP SDK client 2.2.0）作为第一个真实客户端：**只通过 Streamable HTTP `/mcp` 连接，不做 stdio**；必须由 `server/discover` 协商到 **2026-07-28**，能发现并调用工具。

## 依赖 / 不在本 spec

- 上游：[006](../006-mcp-transports/README.md)（三形态/EraRouter/现代报文，Round 15 已完成）、[007](../007-mcp-tool-runtime/README.md)（工具运行时，Round 16 已完成）、[008](../008-artifacts-ssrf/README.md)（产物）；上游均已完成，**014 已于 2026-12-29 完成验收（含过期/禁用 key 真机；联调夹具保留说明见 implementation）**。
- 下游：[001](../001-backend-scope/README.md) 的真实客户端口径、[012](../012-deploy-ci-observability/README.md) 的验收引用。
- 不在：改 DSH profile 或写 DSH 插件、`stdio`（不提供/不使用）、OAuth、其它真实客户端、Apifox（→[015 归档](../015-apifox-verification/README.md) / [016 导入源](../016-apifox-import-source/README.md)）、管理面 MCP（不属于 DSH 数据面验收）。
