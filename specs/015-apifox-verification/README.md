---
status: archived
created: 2026-12-28
priority: high
tags:
- apifox
- verification
- api-sync
- u11
parent: 001-backend-scope
created_at: 2026-12-28T11:02:54.518240500Z
updated_at: 2026-12-29T14:22:46.605781400Z
transitions:
- status: archived
  at: 2026-12-29T14:22:46.605781400Z
type: design-first
---
# Apifox 双路真机验证：apifox-mcp 与 apifox-cli

> **Status**: archived · **Priority**: high · **Created**: 2026-12-28
> **工作流**: Design-First · **环境由用户提供**；真机执行前保持 planned，**当前未写入 Apifox**

> ⚠️ **已归档（2026-12-29）**：用户澄清 Apifox 集成的原意为「从 Apifox 指定项目/模块读取接口并作为工具导入」，不是把本系统接口反向导入 Apifox 做验证。该需求已由 [016-apifox-import-source](../016-apifox-import-source/README.md) 承接；本 spec 未实施，归档保留历史。

## Spec Files

- [design.md](./design.md) — A1~A12：67 接口/用例清单、两路流程、执行/对比/证据、环境前置
- [requirements.md](./requirements.md) — REQ-A1~REQ-A5
- [tasks.md](./tasks.md) — 5 个任务：环境与清单 → apifox-mcp → apifox-cli → 对比/执行 → 收尾

## 一句话

用户提供 Apifox 测试环境后，**apifox-mcp（旧路）与 apifox-cli（新路）两路都要真机验证**：各导入 67 个管理面 REST 接口与阶段 0 冒烟用例，读回、对比并（环境允许时）执行留证。当前只做计划，**不调用 Apifox、不改 DSH profile**。

## 依赖 / 不在本 spec

- 上游：[004](../004-rest-services-tags/README.md)、[005](../005-rest-tools/README.md)、[009](../009-auth-tenants-users-apikeys/README.md)、[010](../010-approval-config/README.md)、[011](../011-notifications-admin-mcp/README.md)（67 接口契约）、[012](../012-deploy-ci-observability/README.md)（运行环境）。
- 下游：[001](../001-backend-scope/README.md) 的 U11 Apifox 项；验证结果由用户决定是否回写 `docs/`。
- 不在：业务接口修改、MCP 方法导入（DSH 验收见 [014](../014-dsh-mcp-compat/README.md)）、生产项目写入、CI 发布流水线。
