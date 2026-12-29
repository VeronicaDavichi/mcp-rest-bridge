---
status: complete
created: 2026-12-28
priority: medium
tags:
- backend
- deploy
- ci
parent: 001-backend-scope
created_at: 2026-12-28T09:56:22.214896300Z
updated_at: 2026-12-29T12:36:22.698338500Z
completed_at: 2026-12-29T12:36:22.698338500Z
transitions:
- status: in-progress
  at: 2026-12-28T19:16:18.530575600Z
- status: complete
  at: 2026-12-29T12:36:22.698338500Z
type: design-first
---
# 部署、CI 卡口与可观测性

> **Status**: complete · **Priority**: medium · **Created**: 2026-12-28
> **工作流**: Design-First（先设计，再反推需求）

## Spec Files

- [design.md](./design.md) — O1~O16 决策：Dockerfile、compose、nginx（D9）、health、CI 卡口、测试分层、多实例、备份、限制
- [requirements.md](./requirements.md) — REQ-O1~O4
- [tasks.md](./tasks.md) — 9 个任务
- [implementation.md](./implementation.md) — Round 12/13 已交付（Docker/compose/nginx D9、health/日志、ci-gates、双实例/广播/粘性、MySQL 恢复演练）；Round 19 GitHub Actions 真机 CI（PR #1 双库全绿、违规 PR #2 gates 红）；[evidence/github-actions-ci.md](./evidence/github-actions-ci.md)

## 一句话

把后端跑起来并让违规进不了主干：同源双容器编排（nginx 不剥 `Mcp-*`/不改路径）、`/healthz` `/readyz`、CI 双库 matrix + `ci-gates.py`、测试分层、多实例/备份/用户手册限制、`.gitattributes`。

## 依赖 / 不在本 spec

- 上游：全部子 spec（[002](../002-backend-foundation/README.md)~[011](../011-notifications-admin-mcp/README.md)）
- 不在：前端构建与视觉/E2E、Prometheus/OTel、K8s 清单、镜像发布流水线、压测/SLO
