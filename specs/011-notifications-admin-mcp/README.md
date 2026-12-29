---
status: complete
created: 2026-12-28
priority: low
tags:
- backend
- notification
- admin-mcp
- stage-3
parent: 001-backend-scope
created_at: 2026-12-28T09:56:17.382250100Z
updated_at: 2026-12-28T18:09:52.699058200Z
completed_at: 2026-12-28T18:09:52.699058200Z
transitions:
- status: in-progress
  at: 2026-12-28T17:17:11.641179800Z
- status: complete
  at: 2026-12-28T18:09:52.699058200Z
type: design-first
---
# 阶段 3：通知中心与管理面 MCP

> **Status**: planned · **Priority**: low · **Created**: 2026-12-28
> **工作流**: Design-First（先设计，再反推需求）

## Spec Files

- [design.md](./design.md) — N1~N8、G1~G6、AD1~AD16 决策、通知模板、10 工具契约、V5 DDL、限流
- [requirements.md](./requirements.md) — REQ-N1/N2、REQ-AD1/AD2
- [tasks.md](./tasks.md) — 10 个任务
- [implementation.md](./implementation.md) — 文档摘要、落地口径与验证记录（Round 10：V5/agent token/通知；Round 11：`/admin/mcp` 10 工具/审计/限流）

## 一句话

阶段 3：通知 5 接口 + `POST /admin/mcp`（只认 `agt_`、10 工具、只能写草稿、凭据禁区、SSRF、审计、限流）+ agent token 管理 REST 4 接口 + V5 迁移（`token_type`、`mcp_agent_audit`）。**管理面 REST 63 → 67**。

## 依赖 / 不在本 spec

- 上游：[009](../009-auth-tenants-users-apikeys/README.md)、[010](../010-approval-config/README.md)、[003](../003-database-schema/README.md)（V5）
- 下游：无
- 不在：管理面 MCP 老形态/会话、OAuth、站外通知、通知推送、agent 读凭据、双向同步；**DSH 验收只走数据面（006/014），不连 `/admin/mcp`**
