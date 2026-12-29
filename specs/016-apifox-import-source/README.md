---
status: complete
created: 2026-12-29
priority: high
tags:
- apifox
- import
- integration
depends_on:
- 013-rest-imports
- 009-auth-tenants-users-apikeys
parent: 001-backend-scope
created_at: 2026-12-29T14:07:35.593560500Z
updated_at: 2026-12-29T14:41:49.065674500Z
completed_at: 2026-12-29T14:41:49.065674500Z
transitions:
- status: in-progress
  at: 2026-12-29T14:08:16.352488100Z
- status: complete
  at: 2026-12-29T14:41:49.065674500Z
---
# Apifox 项目/模块导入源：读取接口作为工具导入

> **Status**: complete · **Priority**: high · **Created**: 2026-12-29
> **工作流**: Design-First（先设计，再反推需求）

## Spec Files

- [design.md](./design.md) — AP1~AP9：Apifox 开放 API、读取模块、导入会话、配置、安全与错误映射
- [requirements.md](./requirements.md) — REQ-AF1~REQ-AF5：选择项目/模块、读取并生成候选、commit、安全/配置
- [tasks.md](./tasks.md) — 配置与客户端 → 发现接口 → 导入会话 → 测试/真机/收尾
- [implementation.md](./implementation.md) — 实现与验证记录（实现完成后填写）

## 一句话

用户用 Apifox 访问令牌选择 Apifox 项目与模块，后端通过 Apifox 开放 API 读取该模块的 HTTP 接口并导出为 OpenAPI，**复用现有导入会话（预览候选/commit/放弃）把接口导入为 mcp-rest-bridge 工具**；不向 Apifox 写入、不改其接口。

## 依赖 / 不在本 spec

- 上游：[013-rest-imports](../013-rest-imports/README.md)（导入会话/候选/commit/放弃）、[005-rest-tools](../005-rest-tools/README.md)（ToolInput 校验与写入）、[009-auth-tenants-users-apikeys](../009-auth-tenants-users-apikeys/README.md)（认证/权限）、[010-approval-config](../010-approval-config/README.md)（`import.max_file_mb`）、[012-deploy-ci-observability](../012-deploy-ci-observability/README.md)（部署 env）。
- 不在：写回/同步 Apifox；在 Apifox 创建接口或测试用例；gRPC/非 OpenAPI 源；前端 UI 实现（仓库当前无前端源码）；Apifox token 持久化/多用户授权管理；把本系统接口反向导入 Apifox 做验证。

## 验收摘要

- Apifox 开放 API 真实读取（保留验证项目 `mcp-rest-bridge-verify`）：能列出项目、模块并读取模块接口；模块 A 67 条可生成候选。
- 新接口通过 API 鉴权与 `RESOURCE_WRITE`；无权限/缺 token/上游 4xx/5xx/超时/超限映射符合 design.md，token 不入库、不入审计、不回显。
- 新导入与 013 的预览/commit/放弃、冲突/覆盖、幂等、审计一致；`./harness/verify-spec.sh` 与相关单测/集成测试通过；双库（MySQL/PostgreSQL）验证。
