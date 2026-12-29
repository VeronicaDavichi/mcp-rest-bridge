---
status: complete
created: 2026-12-28
priority: medium
tags:
- backend
- approval
- config
- stage-2
parent: 001-backend-scope
created_at: 2026-12-28T09:56:14.576534900Z
updated_at: 2026-12-28T16:54:55.179798500Z
completed_at: 2026-12-28T16:54:55.179798500Z
transitions:
- status: complete
  at: 2026-12-28T16:54:55.179798500Z
type: design-first
---
# 阶段 2：变更审批（草稿式）与分层配置

> **Status**: planned · **Priority**: medium · **Created**: 2026-12-28
> **工作流**: Design-First（先设计，再反推需求）

## Spec Files

- [design.md](./design.md) — A1~A14 决策、草稿 schema、R1~R7、11 配置键表、生效链、通知事件
- [requirements.md](./requirements.md) — REQ-A1~A3
- [tasks.md](./tasks.md) — 7 个任务
- [implementation.md](./implementation.md) — 文档摘要、落地口径、011 交接与验证记录

## 一句话

阶段 2 的 9 接口：草稿式审批（R1~R7、`dedup_key`、CAS、六种 target×action）+ 11 个 page-managed 配置键（白名单/范围/租户覆盖/热生效）。

## 依赖 / 不在本 spec

- 上游：[004](../004-rest-services-tags/README.md)、[005](../005-rest-tools/README.md)、[009](../009-auth-tenants-users-apikeys/README.md)
- 下游：[011](../011-notifications-admin-mcp/README.md)（通知扇出）；[008](../008-artifacts-ssrf/README.md)（`artifact.*`）
- 不在：草稿箱服务端存储、审批后撤回、多级审批、用户级配置
