---
status: complete
created: 2026-12-28
priority: high
tags:
- backend
- foundation
- stage-0
parent: 001-backend-scope
created_at: 2026-12-28T09:55:55.054886400Z
updated_at: 2026-12-28T12:44:13.408373200Z
completed_at: 2026-12-28T12:44:13.408373200Z
transitions:
- status: in-progress
  at: 2026-12-28T11:20:13.575069300Z
- status: complete
  at: 2026-12-28T12:44:13.408373200Z
type: design-first
---
# 后端工程地基：骨架、配置、Web 契约与持久层

> **Status**: complete · **Priority**: high · **Created**: 2026-12-28
> **工作流**: Design-First（先设计，再反推需求）

## Spec Files

- [design.md](./design.md) — F1~F13 决策、工程布局、配置表、Web 契约、持久层、审计/清理/测试固件
- [requirements.md](./requirements.md) — 4 条派生需求（REQ-F1~F4）
- [tasks.md](./tasks.md) — 6 个 Phase、13 个任务

## 一句话

`backend/` 工程骨架 + 横切约定：启动门禁、统一信封/错误、租户/软删/乐观锁拦截器、审计/清理/脱敏。

## 依赖 / 不在本 spec

- 上游：[001-backend-scope](../001-backend-scope/README.md)
- 下游：DDL → [003-database-schema](../003-database-schema/README.md)；业务接口 → [004](../004-rest-services-tags/README.md) / [005](../005-rest-tools/README.md)；MCP → [006](../006-mcp-transports/README.md) / [007](../007-mcp-tool-runtime/README.md)；产物 → [008](../008-artifacts-ssrf/README.md)
- 不在：具体业务接口、DDL、MCP 协议、产物、阶段 1~3、CI/部署（012）
