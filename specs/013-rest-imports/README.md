---
status: complete
created: 2026-12-28
priority: high
tags:
- backend
- rest
- import
- stage-0
parent: 001-backend-scope
created_at: 2026-12-28T10:07:59.578504400Z
updated_at: 2026-12-28T13:51:23.712625700Z
completed_at: 2026-12-28T13:51:23.712625700Z
transitions:
- status: in-progress
  at: 2026-12-28T13:32:52.056543800Z
- status: complete
  at: 2026-12-28T13:51:23.712625700Z
type: design-first
---
# 管理面 REST：导入会话（上传/commit/放弃，字段级）

> **Status**: complete · **Priority**: high · **Created**: 2026-12-28
> **工作流**: Design-First（先设计，再反推需求）

## Spec Files

- [design.md](./design.md) — I1~I10 决策：上传/解析/候选提取/commit 幂等/覆盖/放弃
- [requirements.md](./requirements.md) — REQ-I1~I3
- [tasks.md](./tasks.md) — 6 个任务

## 一句话

3 个导入接口的字段级契约：JSON/YAML × Swagger 2.0/OpenAPI 3.0/3.1 按内容探测、候选提取、commit 只收变更集（同服务覆盖/他服务失败）、CAS 幂等、30 分钟 TTL。

## 依赖 / 不在本 spec

- 上游：[003](../003-database-schema/README.md)、[005-rest-tools](../005-rest-tools/README.md)（ToolInput 校验/写入）、[接口稿 §5.4](../../docs/前后端交互接口设计.md)
- 下游：[016-apifox-import-source](../016-apifox-import-source/README.md)（Apifox 项目/模块作为新的导入源，复用本 spec 的会话/commit 流程；导出→导入往返由 005 提供样例）
- 不在：步骤② 实时校验（纯前端）、resources 导入、非 OpenAPI 格式、导入历史查询
