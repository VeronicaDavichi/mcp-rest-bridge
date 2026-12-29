---
status: complete
created: 2026-12-28
priority: high
tags:
- backend
- mcp
- stage-0
parent: 001-backend-scope
created_at: 2026-12-28T09:56:06.281682Z
updated_at: 2026-12-28T20:19:08.745676Z
completed_at: 2026-12-28T20:19:08.745676Z
transitions:
- status: in-progress
  at: 2026-12-28T14:43:55.751643Z
- status: complete
  at: 2026-12-28T20:19:08.745676Z
type: design-first
---

# MCP 数据面：三形态、EraRouter、版本协商与鉴权

> **Status**: complete · **Priority**: high · **Created**: 2026-12-28
> **工作流**: Design-First（先设计，再反推需求）

## Spec Files

- [design.md](./design.md) — M1~M18 决策、端点/路由、鉴权与 Origin、版本协商/缓存、方法矩阵、错误/HTTP 映射
- [requirements.md](./requirements.md) — REQ-M1~M4
- [tasks.md](./tasks.md) — 10 个任务（路由/形一/形二/形三/矩阵）
- [implementation.md](./implementation.md) — 文档摘要、SDK 偏离、Round 15 收尾（矩阵/取消/SDK 客户端/endpoint URI 修复）、验证记录
- [evidence/version-method-matrix.md](./evidence/version-method-matrix.md) — 三形态×五版本矩阵、curl 实录、SDK 客户端结果、M23/U10 未覆盖清单

## 一句话

三形态端点与 `EraRouterServlet` 分流、`auth.mode` 下的 MCP 鉴权（G1 定案：dev 免鉴权、jwt 只认 api-key）、版本协商与 `effective=min(协商,方言上限)`、形态一 A1 会话绑定、方法/错误矩阵。

## 依赖 / 不在本 spec

- 上游：[002](../002-backend-foundation/README.md)、[005](../005-rest-tools/README.md)；api-key 校验接口由 [009](../009-auth-tenants-users-apikeys/README.md) 提供
- 下游：[007](../007-mcp-tool-runtime/README.md)（工具注册/调用）、[008](../008-artifacts-ssrf/README.md)（产物）、[012](../012-deploy-ci-observability/README.md)（nginx 约束）、[014](../014-dsh-mcp-compat/README.md)（DSH 0.4.0-rc.1 真机验收）
- 不在：工具运行时细节、`resources`/`prompts`、MRTR、推送、SSE 续传、OAuth
