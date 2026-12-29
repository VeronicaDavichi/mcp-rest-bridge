---
status: complete
created: 2026-12-28
priority: high
tags:
- backend
- scope
- phase-0
created_at: 2026-12-28T09:38:33.482152100Z
updated_at: 2026-12-29T15:22:40.319001700Z
completed_at: 2026-12-29T15:22:40.319001700Z
transitions:
- status: complete
  at: 2026-12-29T15:22:40.319001700Z
type: design-first
---


# 后端可实施范围与分期（Backend Scope）— 总览

> **Status**: complete · **Priority**: high · **Created**: 2026-12-28 · **收口**: 2026-12-29
> **工作流**: Design-First · **本文件是总览/索引**：字段级契约、DDL、算法、边界条件与实现验收已下沉到子 spec；001 只做地图与收口。

## 一句话

把 `docs/`（v0.1 冻结）翻译成**可交付后端的细粒度 spec 集**：**001 只做地图**；每个工作包一个子 spec，写清字段、错误码、状态机、算法与验收。收口时 **002~014、016 全部 complete**；015 因用户澄清 Apifox 集成原意为「从 Apifox 项目/模块读接口并作为工具导入」而归档，由 016 承接。

## 本 Spec 文件

- [design.md](./design.md) — 能力地图、收口架构与遗留边界
- [requirements.md](./requirements.md) — 总览 REQ 与收口验收（细粒度验收见子 spec）
- [tasks.md](./tasks.md) — 总览级里程碑（细化任务见子 spec）

## 子 Spec 地图（001 + 15 个子 spec）

| # | 子 Spec | 内容 | 阶段 | 状态 |
| --- | --- | --- | --- | --- |
| 002 | [backend-foundation](../002-backend-foundation/README.md) | 工程骨架、env/启动门禁、信封/错误、MyBatis-Plus、审计/清理/缓存/日志、测试固件 | 0 | complete |
| 003 | [database-schema](../003-database-schema/README.md) | 18 表双库 DDL（类型/排序/索引/补列）、V1~V5、种子 | 0/3 | complete |
| 004 | [rest-services-tags](../004-rest-services-tags/README.md) | 首页 2 + 服务 8 + 批量 4 + 标签 5 | 0 | complete |
| 005 | [rest-tools](../005-rest-tools/README.md) | 工具 7 + 批量 2、curl 预览、OpenAPI 3.1 导出 | 0 | complete |
| 006 | [mcp-transports](../006-mcp-transports/README.md) | 三形态、EraRouter、版本协商/缓存、鉴权（G1）、会话、方法与错误矩阵 | 0 | complete |
| 007 | [mcp-tool-runtime](../007-mcp-tool-runtime/README.md) | 租户 bundle/快照、`inputSchema`、处理器内再鉴权、上游请求、内容块裁剪、审计 | 0 | complete |
| 008 | [artifacts-ssrf](../008-artifacts-ssrf/README.md) | `url→blob` SSRF、`base64→blob`、本机产物、HMAC 签名 URL、Range 下载、清理 | 0 | complete |
| 009 | [auth-tenants-users-apikeys](../009-auth-tenants-users-apikeys/README.md) | 阶段 1 的 18 接口、AuthFilter jwt、JWT/cookie/CSRF、权限矩阵、Root 引导、60s 缓存 | 1 | complete |
| 010 | [approval-config](../010-approval-config/README.md) | 审批 7 + 配置 2；草稿式 R1~R7、`dedup_key`/CAS、11 配置键/生效链/热生效 | 2 | complete |
| 011 | [notifications-admin-mcp](../011-notifications-admin-mcp/README.md) | 通知 5 + `/admin/mcp`（10 工具/agent token/审计/限流）+ agent token 4 接口 + V5 | 3 | complete |
| 012 | [deploy-ci-observability](../012-deploy-ci-observability/README.md) | Dockerfile/compose/nginx（D9）/health、CI 双库 matrix + 卡口、备份、限制；Actions 真机通过 | 0+ | complete |
| 013 | [rest-imports](../013-rest-imports/README.md) | 导入会话 3：上传解析、候选、commit 变更集/幂等/覆盖、放弃；30 分钟 TTL | 0 | complete |
| 014 | [dsh-mcp-compat](../014-dsh-mcp-compat/README.md) | 第一真实客户端 DSH 0.4.0-rc.1：现代 2026-07-28 真机、鉴权/负例与证据 | 0+ | complete |
| 015 | [apifox-verification](../015-apifox-verification/README.md) | **已归档（2026-12-29）**：原「本系统接口反导入 Apifox 验证」方向与用户原意不符，未实施；原意由 016 承接 | U11 | archived |
| 016 | [apifox-import-source](../016-apifox-import-source/README.md) | **Apifox 项目/模块导入源**：开放 API + 访问令牌读取指定项目/模块接口，复用导入会话并导入为工具 | U11 | complete |

## 收口口径（最终状态）

- **管理面 REST = 67**（核心 31 + 阶段 1 的 18 + 阶段 2 的 9 + 阶段 3 的 9）；`/admin/mcp` 另计，数据面 MCP 三形态×五版本；`/healthz` `/readyz` 不套信封、不计入。`POST /api/v1/services/{serviceId}/imports/apifox` 为 016 新增的 Apifox 导入源端点（独立于 67 个管理面清单）。
- **数据/配置**：18 表；Flyway **V1~V5** 双方言（MySQL 8.0.36 / PostgreSQL 16.16）；env-only **30 键**（016 增 `MCP_APIFOX_*` 3 键）与 `mcp_config` 11 键分层；Redis 广播/会话/协商缓存；本机产物存储。
- **真实集成**：DSH 0.4.0-rc.1 真机（014）；Apifox 导入源（016）以保留项目 `9191073` 模块 `9120425` 实测 **67 候选 / 67 导入**（只读 Apifox，凭据不落库/不入审计）；015 归档后不再宣称「反导入 Apifox 双路验证」。
- **验证**：当前工作区双库全量 **251 tests / 0 failures**（MySQL 与 PostgreSQL）；`harness/verify-spec.sh`、`backend/scripts/ci-gates.py`（含 `--self-test`）、`verify-one.sh 001-backend-scope` 通过；012 的 GitHub Actions PR 双库绿与违规 PR 红灯已真机留证。
- **命名/结构**：Java 包根 `com.veronicadavichi.mcprestbridge`；`modules/*` 与 `infra`、`artifacts` 均按 `controller / service / entity / mapper / dto` 等分层；MyBatis XML 与 `@MapperScan` 同步。

## 已定案门禁（G1~G6，保留索引）

| 原缺口 | 定案 | 落点 |
| --- | --- | --- |
| G1 阶段 0 MCP 凭据 | `dev` 模式 MCP 免鉴权（固定租户/dev ROOT，不可对外）；`jwt` 只认 api-key | 006 M4、009 |
| G2 删服务的工具级联 | 管理面删除 = 级联软删工具/鉴权参数/关联；管理面 MCP 的 `service.delete` 另按「全部工具 enabled=0」 | 004、011 AD10 |
| G3 `detail_json` 缺列 | 003 补 `mcp_operation_log.detail_json`（脱敏白名单） | 003 DB8、002 |
| G4 字段级契约 | 004/005/013 补 31 核心；009/010/011 补阶段 1~3 的 36 个新接口 | 004/005/009/010/011/013 |
| G5 阶段 3 表/列/限流 | V5 增 `token_type`/`mcp_agent_audit`；限流仅用于阶段 3 管理面 MCP | 011 AD15/V5 |
| G6 Q2/Q3 | 双库同级（B）+ Flyway | 002 F3、003 |

其它已定案：A7/A9、A11、A16、A17、A19、M8、M10、M18、U10、Q2/Q3；详见各子 spec 决策表与 [design.md](./design.md)。

## 遗留与不声明（非阻塞，不改变 001/子 spec 验收）

- **U11 后续**：NFR/SLO、压测、Prometheus/OTel、镜像发布流水线仍待，不属本 spec 集验收；012 已交付 health/CI/测试分层/备份/限制。
- **docs 历史稿**：`docs/` 中部分旧计数/描述（30/62 接口、env 27、V1~V4、旧 Apifox 同步方向等）未全面回写；`stack-decision.md` 的旧待办表（`backend.test`/目录名等）亦属历史记录，实际结论见 002/003/012。以后端子 spec、implementation 与代码为准。
- **真实客户端范围**：仅 DSH 0.4.0-rc.1 已验；Dify/Codex/OpenClaw/WorkBuddy 等后置、不宣称已验证。
- **明确不做/二期**：`resources`/`prompts`、长连接上游、S3、OAuth/SSO、`stdio`、用户组、站外通知/推送、MRTR；前端/UI 不在本仓库；Apifox 导入源的前端来源选择器由前端按 `docs/前后端交互接口设计.md §5.4.4` 接入。
- **已记录实现偏差**：006 因 SDK provider 不可用改为协议层自研（已记录）；008 不提供 `resources/read` 兜底；005 导出固定值脱敏 `***`、013 导入还原为动态参数（安全优先）；014 桌面 DSH 真机已另行验证。

## 阅读顺序

1. 本 README → [002](../002-backend-foundation/README.md)~[008](../008-artifacts-ssrf/README.md)（阶段 0）→ [013](../013-rest-imports/README.md)（导入）→ [016](../016-apifox-import-source/README.md)（Apifox 导入源）→ [009](../009-auth-tenants-users-apikeys/README.md)~[011](../011-notifications-admin-mcp/README.md)（阶段 1~3）→ [012](../012-deploy-ci-observability/README.md)（部署/CI）→ [014](../014-dsh-mcp-compat/README.md)（DSH 真机）。
2. 契约真源：`docs/设计基线.md` → 接口稿 / MCP 稿 / 数据库稿 / [stack-decision.md](../../stack-decision.md)；实现口径与证据见各子 spec 的 `implementation.md`。

> 子 spec 尺寸预算：design ≤4,500 tokens（硬 5,000）、requirements/tasks ≤2,000、README ≤800，单文件 ≤400 行；001 仅作总览索引。
