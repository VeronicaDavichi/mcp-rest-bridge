---
status: complete
created: 2026-12-28
priority: high
tags:
- backend
- rest
- stage-0
parent: 001-backend-scope
created_at: 2026-12-28T09:55:59.660179500Z
updated_at: 2026-12-28T13:11:37.118214300Z
completed_at: 2026-12-28T13:11:37.118214300Z
transitions:
- status: in-progress
  at: 2026-12-28T12:47:34.244614500Z
- status: complete
  at: 2026-12-28T13:11:37.118214300Z
type: design-first
---
# 管理面 REST：首页、服务、服务批量、标签（字段级）

> **Status**: complete · **Priority**: high · **Created**: 2026-12-28
> **工作流**: Design-First（先设计，再反推需求）

## Spec Files

- [design.md](./design.md) — R1~R10 通用约定、ServiceInput/AuthParamInput 字段表、19 接口逐条、批量、标签合并算法
- [requirements.md](./requirements.md) — REQ-S1~S4
- [tasks.md](./tasks.md) — 8 个任务（首页/服务/批量/标签/审计）

## 一句话

19 个接口（首页 2、服务 8、服务批量 4、标签 5）的字段级契约；含 `***` 写回、version 携带方式、批量部分成功 20001、统一改名合并、test-connection 外发。

## 依赖 / 不在本 spec

- 上游：[002](../002-backend-foundation/README.md)（信封/拦截器/审计）、[003](../003-database-schema/README.md)
- 下游：[005](../005-rest-tools/README.md)（工具/导入）、[007](../007-mcp-tool-runtime/README.md)（服务鉴权参数在调用时的注入）
- 不在：工具/导入接口、审批模式（010）、权限（009）、`/mcp/servers` 占位
