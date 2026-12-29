---
status: complete
created: 2026-12-28
priority: high
tags:
- backend
- rest
- stage-0
parent: 001-backend-scope
created_at: 2026-12-28T09:56:04.474620400Z
updated_at: 2026-12-28T13:51:21.801697400Z
completed_at: 2026-12-28T13:51:21.801697400Z
transitions:
- status: in-progress
  at: 2026-12-28T13:12:19.933177300Z
- status: complete
  at: 2026-12-28T13:51:21.801697400Z
type: design-first
---
# 管理面 REST：工具与工具批量（字段级）

> **Status**: complete · **Priority**: high · **Created**: 2026-12-28
> **工作流**: Design-First（先设计，再反推需求）

## Spec Files

- [design.md](./design.md) — T1~T10 决策、ToolInput/Param/Response 字段表、9 个工具接口、导出/curl
- [requirements.md](./requirements.md) — REQ-T1~T3
- [tasks.md](./tasks.md) — 6 个任务

## 一句话

工具完整定义（含新增 `POST /tools`）、`***` 保留、curl 预览、OpenAPI 3.1 导出。**核心接口 30→31、总数 62→63**。导入会话已拆到 [013-rest-imports](../013-rest-imports/README.md)。

## 依赖 / 不在本 spec

- 上游：[002](../002-backend-foundation/README.md)、[003](../003-database-schema/README.md)、[004](../004-rest-services-tags/README.md)
- 下游：[007](../007-mcp-tool-runtime/README.md)（参数→inputSchema/调用）、[008](../008-artifacts-ssrf/README.md)（`url→blob`/产物）、[013](../013-rest-imports/README.md)（导入）
- 不在：导入（→013）、MCP 运行时行为、审批模式、资源/提示词
