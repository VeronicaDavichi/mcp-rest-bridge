---
status: complete
created: 2026-12-28
priority: high
tags:
- backend
- database
- stage-0
parent: 001-backend-scope
created_at: 2026-12-28T09:55:57.858754300Z
updated_at: 2026-12-28T12:01:46.062775500Z
completed_at: 2026-12-28T12:01:46.062775500Z
transitions:
- status: in-progress
  at: 2026-12-28T11:57:00.101360700Z
- status: complete
  at: 2026-12-28T12:01:46.062775500Z
type: design-first
---
# 数据库 Schema 与 Flyway 迁移（双库）

> **Status**: complete · **Priority**: high · **Created**: 2026-12-28
> **工作流**: Design-First（先设计，再反推需求）

## Spec Files

- [design.md](./design.md) — DB1~DB13 决策、类型映射、逐表补充、V1~V4 组织、验证
- [requirements.md](./requirements.md) — REQ-DB1~DB4
- [tasks.md](./tasks.md) — V1~V4 编写与双库比对任务

## 一句话

17 张表落成 MySQL/PG 两套 Flyway DDL + 种子；补 `mcp_operation_log.detail_json`、`mcp_negotiated_version.tenant_id`；不改 docs 表语义。

## 依赖 / 不在本 spec

- 上游：[001](../001-backend-scope/README.md)、[002](../002-backend-foundation/README.md)
- 下游：[004](../004-rest-services-tags/README.md)~[011](../011-notifications-admin-mcp/README.md)；V5（阶段 3）由 011 定义
- 不在：实体类、Mapper（各业务 spec）；物理隔离；日志分区；阶段 3 表
