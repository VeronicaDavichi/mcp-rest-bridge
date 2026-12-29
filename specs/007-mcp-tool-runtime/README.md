---
status: complete
created: 2026-12-28
priority: high
tags:
- backend
- mcp
- stage-0
parent: 001-backend-scope
created_at: 2026-12-28T09:56:08.098379600Z
updated_at: 2026-12-28T20:34:09.706435600Z
completed_at: 2026-12-28T20:34:09.706435600Z
transitions:
- status: in-progress
  at: 2026-12-28T15:21:20.834920700Z
- status: complete
  at: 2026-12-28T20:34:09.706435600Z
type: design-first
---

# MCP 工具运行时：注册、inputSchema、调用链、内容映射

> **Status**: complete · **Priority**: high · **Created**: 2026-12-28
> **工作流**: Design-First（先设计，再反推需求）

## Spec Files

- [design.md](./design.md) — RT1~RT18 决策、租户 bundle、inputSchema 规则、调用链、上游请求/内容映射、审计
- [requirements.md](./requirements.md) — REQ-RT1~RT4
- [tasks.md](./tasks.md) — 10 个任务（bundle/可见性/schema/请求/映射/审计）
- [implementation.md](./implementation.md) — 文档摘要、落地口径、Round 15（RT6/RT7/RT8/RT10）、Round 16（RT1 两租户隔离、RT2 bundle 缓存/失效广播/写触发）

## 一句话

`tools/list`/`tools/call` 运行时：租户 bundle 与能力快照、`inputSchema`（三态+派生/AND-OR）、处理器内再鉴权、上游请求构造、按有效版本裁剪内容块、超时 15s、审计与惰性校验。

## 依赖 / 不在本 spec

- 上游：[005](../005-rest-tools/README.md)（参数语义）、[006](../006-mcp-transports/README.md)（传输/版本/鉴权）
- 下游：[008](../008-artifacts-ssrf/README.md)（blob/产物/SSRF）、[009](../009-auth-tenants-users-apikeys/README.md)（api-key scope）、[014](../014-dsh-mcp-compat/README.md)（DSH 真机）
- 不在：传输路由、SSRF 下载、`resources`/`prompts`、`structuredContent`、重试/进度通知
