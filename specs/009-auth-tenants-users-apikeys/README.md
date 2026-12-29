---
status: complete
created: 2026-12-28
priority: medium
tags:
- backend
- auth
- stage-1
parent: 001-backend-scope
created_at: 2026-12-28T09:56:11.793957100Z
updated_at: 2026-12-28T14:30:19.702853100Z
completed_at: 2026-12-28T14:30:19.702853100Z
transitions:
- status: in-progress
  at: 2026-12-28T13:56:54.839955900Z
- status: complete
  at: 2026-12-28T14:30:19.702853100Z
type: design-first
---
# 阶段 1：认证、租户、用户与 api-key

> **Status**: complete · **Priority**: medium · **Created**: 2026-12-28
> **工作流**: Design-First（先设计，再反推需求）

## Spec Files

- [design.md](./design.md) — U1~U17 决策、权限矩阵、18 接口字段契约、验收要点
- [requirements.md](./requirements.md) — REQ-U1~U5
- [tasks.md](./tasks.md) — 10 个任务（认证基础/权限/租户/用户/api-key/联调）
- [implementation.md](./implementation.md) — 文档摘要、落地口径与自动化验证明细

## 一句话

阶段 1 的 18 个接口（登录 4、租户 4、用户 5、api-key 5）与 `AuthFilter`（jwt 分支）/`AuthContext`/`PermissionService`/`RootBootstrapper`：JWT + HttpOnly cookie、锁定与强改密、权限矩阵、api-key 生命周期与 scope、60s 用户状态缓存。

## 依赖 / 不在本 spec

- 上游：[002](../002-backend-foundation/README.md)（启动门禁/审计/缓存/异步池）、[003](../003-database-schema/README.md)（租户/用户/token 表）
- 下游：[006](../006-mcp-transports/README.md)（`ApiKeyAuthenticator` 与 `/mcp` 鉴权）、[007](../007-mcp-tool-runtime/README.md)（token scope）、[010](../010-approval-config/README.md)（配置写入与 `APPROVAL`）、[011](../011-notifications-admin-mcp/README.md)（agent token）
- 不在：SSO 实现、JWT 黑名单/Refresh、OAuth、登录 IP 限流、配置管理接口（010）、MCP 协议/工具行为（006/007）
