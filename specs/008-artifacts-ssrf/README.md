---
status: complete
created: 2026-12-28
priority: high
tags:
- backend
- artifacts
- ssrf
- stage-0
parent: 001-backend-scope
created_at: 2026-12-28T09:56:09.978053Z
updated_at: 2026-12-28T16:20:50.243295900Z
completed_at: 2026-12-28T16:20:50.243295900Z
transitions:
- status: in-progress
  at: 2026-12-28T16:20:28.345370600Z
- status: complete
  at: 2026-12-28T16:20:50.243295900Z
type: design-first
---
# 产物与二进制通道：本机存储、签名下载、SSRF 防护

> **Status**: planned · **Priority**: high · **Created**: 2026-12-28
> **工作流**: Design-First（先设计，再反推需求）

## Spec Files

- [design.md](./design.md) — B1~B16 决策、SSRF 处理顺序与黑名单、签名算法、下载/Range、清理
- [requirements.md](./requirements.md) — REQ-B1~B4
- [tasks.md](./tasks.md) — 8 个任务
- [implementation.md](./implementation.md) — 文档摘要、落地口径、已知边界与验证记录

## 一句话

`url→blob` 的 SSRF 全套（8 要求 + 8 验收）、`base64→blob`、`mcp_artifact` 本机存储、HMAC 签名 URL、Range 下载、按 `storage_type` 清理。

## 依赖 / 不在本 spec

- 上游：[002](../002-backend-foundation/README.md)、[003](../003-database-schema/README.md)、[007](../007-mcp-tool-runtime/README.md)
- 下游：[012](../012-deploy-ci-observability/README.md)（`/artifacts` nginx 路由）
- 不在：S3 实现、`resources/read` 兜底、重定向开关、多段 Range、配额
