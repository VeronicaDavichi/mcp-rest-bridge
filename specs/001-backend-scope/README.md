---
status: planned
created: 2026-12-28
priority: high
tags:
- backend
- scope
- phase-0
created_at: 2026-12-28T09:38:33.482152100Z
updated_at: 2026-12-28T09:38:33.482152100Z
type: design-first
---

# 后端可实施范围与分期（Backend Scope）— 总览

> **Status**: planned · **Priority**: high · **Created**: 2026-12-28
> **工作流**: Design-First · **本文件是总览/索引**：字段级契约、DDL、算法、边界条件与实现决策已下沉到子 spec（不再拍板）。

## 一句话

把 `docs/`（v0.1 冻结）翻译成**可交付后端的细粒度 spec 集**：**001 只做地图**；每个工作包一个子 spec，写清字段、错误码、状态机、算法与验收。**当前开发目标 = 阶段 0**。

## 本 Spec 文件

- [design.md](./design.md) — 架构、能力地图、关键约束、子 spec 定案后的门禁
- [requirements.md](./requirements.md) — 初版总览 REQ（细粒度验收见子 spec）
- [tasks.md](./tasks.md) — 总览级里程碑（细化任务见子 spec）

## 子 Spec 地图（001 + 14 个子 spec）

| # | 子 Spec | 内容 | 阶段 |
| --- | --- | --- | --- |
| 002 | [backend-foundation](../002-backend-foundation/README.md) | 工程骨架、env/启动门禁、Web 信封/错误、MyBatis-Plus 拦截器、审计/清理/缓存/日志、测试固件 | 0 |
| 003 | [database-schema](../003-database-schema/README.md) | 17 表双库 DDL（类型/排序规则/索引/补列）、V1~V4、种子（V5 由 011） | 0 |
| 004 | [rest-services-tags](../004-rest-services-tags/README.md) | 首页 2 + 服务 8 + 服务批量 4 + 标签 5（字段级、`***`、批量、合并算法、test-connection） | 0 |
| 005 | [rest-tools](../005-rest-tools/README.md) | 工具 7（含**新增 `POST /tools`**）+ 批量 2、curl 预览、OpenAPI 3.1 导出 | 0 |
| 006 | [mcp-transports](../006-mcp-transports/README.md) | 三形态端点、EraRouter、版本协商/缓存、鉴权（G1 定案）、A1 会话、方法/错误矩阵 | 0 |
| 007 | [mcp-tool-runtime](../007-mcp-tool-runtime/README.md) | 租户 bundle/能力快照、`inputSchema`、处理器内再鉴权、上游请求、内容块版本裁剪、审计 | 0 |
| 008 | [artifacts-ssrf](../008-artifacts-ssrf/README.md) | `url→blob` SSRF 全套、`base64→blob`、本机产物、HMAC 签名 URL、Range 下载、清理 | 0 |
| 009 | [auth-tenants-users-apikeys](../009-auth-tenants-users-apikeys/README.md) | 阶段 1 的 18 接口、AuthFilter jwt、JWT/cookie/CSRF、权限矩阵、Root 引导、60s 缓存 | 1 |
| 010 | [approval-config](../010-approval-config/README.md) | 审批 7 + 配置 2；草稿式 R1~R7、`dedup_key`/CAS、11 配置键/生效链/热生效 | 2 |
| 011 | [notifications-admin-mcp](../011-notifications-admin-mcp/README.md) | 通知 5 + `/admin/mcp`（10 工具/agent_token/审计/限流）+ agent token 4 接口 + V5 | 3 |
| 012 | [deploy-ci-observability](../012-deploy-ci-observability/README.md) | Dockerfile/compose/nginx（D9）/health、CI 双库 matrix + 卡口、测试分层、多实例/备份/限制 | 0+ |
| 013 | [rest-imports](../013-rest-imports/README.md) | 导入会话 3：上传解析、候选、commit 变更集/幂等/覆盖、放弃；30 分钟 TTL | 0 |
| 014 | [dsh-mcp-compat](../014-dsh-mcp-compat/README.md) | **第一真实客户端 DSH 0.4.0-rc.1**：现代 2026-07-28 探测/头/结果、挂载与真机验收、失败诊断 | 0+ |
| 015 | [apifox-verification](../015-apifox-verification/README.md) | **Apifox 双路真机验证**：apifox-mcp 旧路 + apifox-cli 新路；67 接口 + 阶段 0 用例、读回/对比/执行、环境前置 | U11 |

## 口径更新（子 spec 定案后）

- **管理面 REST = 67**：`005` 补 `POST /tools` → 核心 30→**31**；`011` 补 agent token 管理 4 接口 → **67**。`/admin/mcp` 不计入；`/healthz` `/readyz` 不计入。
- **env-only 26 → 27 键**：新增 `MCP_ROOT_INIT_PASSWORD`（009）；`MCP_JWT_SECRET` 改为**所有模式必填**（同时用于产物 URL HMAC，008）。`MCP_S3_*` 仍二期预留。
- **表 17 → 18**：V5 增 `mcp_agent_audit` 与 `mcp_client_token.token_type`（011）；MCP 稿/DB 稿相关章节待同步。
- **实现决策**：各子 spec 的决策表（002 F1~F13、003 DB1~DB13、004 R1~R10、005 T1~T10、006 M1~M18、007 RT1~RT18、008 B1~B16、009 U1~U17、010 A1~A14、011 N1~N8/G1~G6/AD1~AD16、012 O1~O16、013 I1~I10、014 D1~D12、015 A1~A12）为**开发期不再重议**的口径。
- **真实客户端顺序**：**DSH 0.4.0-rc.1 先打通（仅 `streamable-http`，不做 `stdio`）**；现代 `server/discover` 成功（2026-07-28）才是验收主路径，legacy 兜底不算（014）；其它客户端后置、未验证不宣称。
- **Apifox 双路**：用户提供环境；**apifox-mcp 旧路 + apifox-cli 新路都验**（67 接口 + 阶段 0 用例）→ 015；当前未执行、CLI 未安装、未写入 Apifox。

## 已定案的门禁（原 G1~G6）

| 原缺口 | 定案 | 落点 |
| --- | --- | --- |
| G1 阶段 0 MCP 凭据 | `dev` 模式 MCP 同样免鉴权（固定租户/dev ROOT，与 A2 一致、不可对外部署）；`jwt` 只认 api-key | 006 M4、009 |
| G2 删服务的工具级联 | 管理面删除 = 级联软删工具/鉴权参数/关联（G2 关闭）；管理面 MCP 的 `service.delete` 另按「全部工具 enabled=0」 | 004、011 AD10 |
| G3 `detail_json` 缺列 | 003 补 `mcp_operation_log.detail_json`（脱敏白名单） | 003 DB8、002 |
| G4 字段级契约 | 004/005/013 补齐 30→31 核心接口字段级；009/010/011 补齐 1~3 阶段 36 个新接口 | 004/005/009/010/011/013 |
| G5 阶段 3 表/列/限流 | V5 增 `token_type`/`mcp_agent_audit`；限流只用于阶段 3 管理面 MCP（C4 冲突定案） | 011 AD15/V5 |
| G6 Q2/Q3 | 双库同级（B）+ Flyway，已落 002/003 | 002 F3、003 |

**其它已定案**：A7/A9 路径（不自动改写，`mcpPath` 显式；005 T4）、A11 导出（同步/JSON）、A16 流量指标（调用数/失败/平均耗时；004）、A17 服务删除（级联）、A19 test-connection（真实外发/5s/不跟随重定向/不做私网黑名单）、M8（不做 outputSchema/structuredContent）、M10（`mcpName` 联合唯一）、M18（DELETE /mcp：非现代 204、现代 405；GET=405）、U10（现代头校验已定，MRTR 二期）。

## 仍开放 / 需人工

- **U1~U4 环境执行**：`.gitattributes`、Docker、MySQL 8.0.30+、CI 骨架——012 已给方案与卡口，仍需落地执行。
- **真实客户端**：DSH 0.4.0-rc.1 已在隔离 `DSH_HOME` profile 真机验证（[014](../014-dsh-mcp-compat/README.md)）；未改桌面 profile，缺参模型层画面、过期/禁用 key 未验；其它客户端（Dify/Codex/OpenClaw/WorkBuddy）后置、未验证不宣称。
- **A4/A18** 服务卡片圆点/开关、**A5** 标签同名不同色等 UI 语义按 004 定案实现（可复查）；前端/视觉不在本 spec 集。
- **U11 剩余**：NFR/SLO/压测、Prometheus/OTel、镜像发布仍待；**Apifox 由用户提供环境，apifox-mcp + apifox-cli 两路真机验证（[015](../015-apifox-verification/README.md)）**，Round 15 复核：仍未执行、`apifox`/`apifox-cli` 未安装、`docs/apifox/` 不存在（A10 环境/清单未提供）→ 015 保持 planned。
- **docs/ 回写**：计数（31/67）、env 27 键、V5 表、`POST /tools` 与 agent-token 接口需同步到接口稿/DB 稿/基线（本 spec 集是设计，未改 docs）；另：`mcp_service_auth_param` 物理列 `is_sensitive`（`SENSITIVE` 为 MySQL 保留字）、默认租户种子 `created_by=0` 待回写；`docs/MCP-Server对外接口设计.md` §3.1 的形一 `endpoint` 事件 data 写为 `POST /messages?...`，2024-11-05 要求 URI / SDK 2.1.0 拒绝该前缀，实现已改为相对 URI `/messages?...`（见 006 implementation/evidence），docs 待回写。
- **导出/导入往返口径**：005 导出把**所有固定值**脱敏为 `***`（含非敏感），013 导入将 `***` 还原为动态参数而非密文；导出文件不能无损还原固定值，若 A11「往返不丢」要求还原固定值需 docs 确认（当前实现按安全优先）。
- **009/010/011 落地后的接线遗留**：`/admin/mcp` 已实现（独立端点、JWT 只认 `agt_`、dev 固定 ROOT；10 工具复用 004/005/007/008 的校验、SSRF 与运行时）；`access.change_mode` 已由 010 接入（SIMPLE/APPROVAL 的权限与可见性）；`notify.retention_days` 已由 011 消费；`mcp_user_notification` 收件人扇出已由 011 的 `NotificationService` 实现（`RecordingNotificationPublisher` 保留为同步观察者）。
- **006 完成（SDK 偏离，Round 15）**：三形态 HTTP/协议层自研（SDK provider 不可用，已记录）；三形态、A1 会话、版本协商/缓存/热生效、工具清单/`inputSchema`、取消与矩阵全部收尾。Round 15 新增三形态×五版本矩阵（`McpVersionMatrixIntegrationTest`）、形一/二在途取消与 `initialize` 不可取消（`McpCancellationIntegrationTest`）、官方 SDK 2.1.0 客户端形一/二 happy path（`McpSdkClientIntegrationTest`）、curl 实录；**修复形一 endpoint 事件 data 为相对 URI**；双库全量见下（225 tests / 74 suites）。未覆盖 M23 其它真实客户端/U10 不做项已如实记录（006 `evidence/version-method-matrix.md`）。
- **007 完成（Round 16）**：`McpToolRuntimeService`、取消、审计、惰性校验、Cookie/octet-stream/BODY_RAW/FORM_DATA 与位置不兼容、64MB、形一/三 `tools/call`（2024-11-05 audio 降级、uri 文本/`resource_link`）、内容矩阵均已测；**Round 16** 新增 `McpBundleManager`（每租户缓存 + 60s 兜底 TTL + Redis `mcp:bundle:invalidate` 广播 + 事务提交后失效；`ServiceService`/`ToolService`/`ConfigAdminService` 写触发）、形一旧会话快照保持、双租户隔离（跨租户直调 `-32602`，租户 2 写入不影响租户 1 缓存）；双库全量 **235 tests / 78 suites**（见下）。详见 007 `implementation.md`。
- **008 完成**：SSRF 全套（OkHttp pinned DNS、8+ 验收与 8 类地址/主机名黑名单、不重定向/超时/大小上限、`BLOB_FETCH` 审计）、base64/BLOB_URL 输入、`mcp_artifact` 本机存储与 HMAC 签名 URL、Range 下载与异步下载计数、按 `storage_type` 分派的产物清理与 GLOBAL cron；两库全量 **176 tests / 56 suites**（详见 008 `implementation.md`）。
- **010 完成**：变更申请 7 接口（R1~R7、六种 target×action、CAS、`***` 掩码、回滚/并发、列表/我的/详情、驳回/撤回、`REQUEST_*` 审计）+ 11 个配置键（白名单/范围/Cron、GLOBAL/TENANT、审计、缓存广播、热生效；`log.retention_days` 按租户清理、`import.max_file_mb` 实拦、`artifact.cleanup_cron` 热重排）；两库全量 **188 tests / 59 suites**。通知事件契约按 after-commit 发出；`mcp_user_notification` 收件人扇出/落库已由 011 `NotificationService` 实现（详见 010 `implementation.md`）。
- **011 完成**：V5（18 表/5 迁移）、`token_type` 隔离（009 的 api-key/校验只匹配 CLIENT）、agent token REST 4 接口 + `AgentAuthService`（`agt_` 每次查库、禁用/删除即时 `40100`）、`NotificationService` 扇出/模板/保留/清理（after-commit 异步，010 事件联调）+ 通知 5 接口，以及独立 `POST /admin/mcp`（仅 `2026-07-28`；discover/tools list/call；10 工具；草稿/凭据/删除硬规则；SSRF；`tool.test` 5s/4KB 且不建产物；`mcp_agent_audit` 逐次审计与 canonical digest；Redis 写 60 / 读 300 / test 20 按 token 限流）；两库全量 **200 tests / 63 suites**（详见 011 `implementation.md`）。下一轮进入 **012/014/015**（006/007 余项继续收尾）。
- **012 进行中（仅 T-O7 待环境）**：已实测 Docker 多阶段镜像（JDK 25、非 root、`/readyz` healthcheck）、合并 compose 启动（后端+nginx+MySQL/Redis；修好 Redis healthcheck 缺 `REDIS_PASSWORD` 的既有缺陷）、nginx D9 正反例（`initialize`→形二、`Mcp-Method`→形三、SSE 首事件 23ms；剥头 `-32020`/改路径 404）、prod+jwt 启动与数据/产物卷持久；`/healthz` `/readyz`（DB/Redis/Flyway；不套信封、免鉴权）、logback traceId 格式 + `MCP_LOG_LEVEL` 生效 + 启动摘要/迁移版本；`backend/scripts/ci-gates.py`（7 类卡口 + `--self-test`）、`.github/workflows/backend-ci.yml`、`.gitattributes`、`deploy/README.md` 运维/备份/限制手册；Round 13 完成双实例（worker 1/2、配置广播 86ms、形二/三任意实例、形一 `ip_hash` 成功与非粘性 `-32004` 反例）与 MySQL 备份→删除→恢复→`/readyz` 200 演练；两库全量 **235 tests / 78 suites**（Round 15/16 新增 006/007 用例；详见 012 `implementation.md`）。**剩余：仅 T-O7 GitHub Actions 真跑/违规 PR 红未验证（不 commit/push 约束）**。下一轮：T-O7 环境确认后收尾 012；015 Apifox 环境/CLI 前置确认。
- **014 进行中（真机已验）**：DSH 0.4.0-rc.1（隔离 profile，未改桌面 profile）现代 discover/list/call 通过；dev/jwt 正例、错误 key 401、白名单 403；夹具 2 用例；余 T-DSH3 模型层缺参、T-DSH4 过期/禁用 key；上游 006/007 均已完成，014 因自身两项未完成保持 in-progress。证据：[014 implementation](../014-dsh-mcp-compat/implementation.md)。

## 尺寸预算（实测）

实测 `tiktoken cl100k_base`；行数按 `check_spec.py`。**子 spec 目标**：design ≤4,500 tokens（硬 5,000）、requirements/tasks ≤2,000 tokens、README ≤800；单文件行数 ≤400。

| 范围 | 现状 |
| --- | --- |
| 001 自身 | README 5,879 / design 3,288 / requirements 3,362 / tasks 2,839（行 104/79/115/124） |
| 002~015 design | 最大 **4,495**（002、011）、最小 **3,036**（013，已含实现口径）；**全部 ≤4,500 / ≤115 行**；009 4,484、006 4,481、014 3,583、015 3,556 |
| 002~015 requirements/tasks | 最大 1,905（002）/ 1,890（007）；全部 ≤2,000；README 最大 **753**（006）、014 744、009 670、015 617（≤800） |
| 拆纪录 | 005 曾 5,388 → 导入拆为 **013**；实现回写后 005 3,686 / 013 3,036；009/006/007/008/010/011/012/014 落地口径单列 `implementation.md`（2,526t / 4,371t / 4,282t / 4,017t / 4,837t / 5,603t / 4,396t / 2,830t（012/014 部分交付）），均不计入 design 预算 |

- **怎么补**：字段级/DDL 列/MCP 报文等新细节 → 新建子 spec（`leanspec create --parent 001-backend-scope`）或写进现有子 spec 未满的余量；决策回写 `docs/设计基线.md §2` + 对应子 spec 决策表；**任一 design >4,500 先拆、>5,000 必拆**。

## 阅读顺序

1. 本 README → 先读 [002](../002-backend-foundation/README.md)~[008](../008-artifacts-ssrf/README.md)（阶段 0），再 [009](../009-auth-tenants-users-apikeys/README.md)~[011](../011-notifications-admin-mcp/README.md)、[012](../012-deploy-ci-observability/README.md)、[013](../013-rest-imports/README.md)、[014](../014-dsh-mcp-compat/README.md)（DSH 真机）、[015](../015-apifox-verification/README.md)（Apifox 双路）。
2. 契约真源：`docs/设计基线.md`（红线/DoR）→ 接口稿 / MCP 稿 / 数据库稿 → `stack-decision.md`；子 spec 中标注「本 spec 定案」处为 docs 未定或矛盾的处理结论。
