# Design: 后端可实施范围与分期（Backend Scope）

> Related: [requirements.md](./requirements.md) · [tasks.md](./tasks.md) · [README.md](./README.md) · 只做映射/切片；契约以 `docs/` 与各子 spec 为准。

## Technical Vision

**一个 Spring Boot 4.1.1 单体**（JDK 25 / MyBatis-Plus 3.5.17 / Flyway / MCP SDK 2.1.0）承载：

- **管理面 REST** `/api/v1/**` → **67 接口**（核心 31 / S1 18 / S2 9 / S3 9）；`/api/v1/apifox/**` 为 016 的导入源读取入口，`/api/v1/services/{serviceId}/imports/apifox` 复用 013 导入会话。
- **数据面 MCP** `POST /mcp`（形态二/三）、`GET /sse` + `POST /messages`（形态一）→ api-key；支持 5 个协议版本，现代 `2026-07-28` 由 DSH 0.4.0-rc.1 真机验证。
- **产物下载** `GET /artifacts/{id}?sig=&exp=` → URL 签名（含 tenant_id，15 分钟）；本机存储与 Range 下载。
- **管理面 MCP** `POST /admin/mcp` → `agent_token`；10 工具、审计、限流（011 已实现）。

**取舍**：SDK 承载形态一/二，形态三（`2026-07-28`）自研；`EraRouterServlet` 按 `Mcp-Method` 分流（D6/D9）。**收口状态**：阶段 0~3 对应子 spec 均完成（002~014、016）；015 因方向纠正归档。

## Context

- 仓库：`backend/` Spring Boot 工程 + `harness/` 校验脚本 + `deploy/`（nginx/frontend-dist 占位）；`docs/` 冻结 v0.1（2026-10-23）为设计输入；`stack-decision.md` 锁后端栈。
- 最终规模：管理面 67 接口 + `/admin/mcp`；3 形态×5 版本；18 表（Flyway V1~V5 双方言）；env 30 键（002/009/016）vs `mcp_config` 11 键；红线 19 条。
- 收口依据：子 spec 决策表、`implementation.md`、双库全量测试（251 tests）与真实客户端证据（014 DSH、016 Apifox）。
- 编号：`A2/B1/D6` 指 `设计决策记录.md`；`接口稿 A7` 指 `前后端交互接口设计.md §7`。

## Goals / Non-Goals

- **Goals**：能力地图、最终口径与遗留边界；全部后端工作包由子 spec 承接并可追溯；不复制字段级契约/DDL/报文。
- **Non-Goals（本期不做/二期）**：`resources`/`prompts`、长连接上游、S3、配额限流（42901 预留）、OAuth/SSO、`stdio`、用户组、站外通知/推送、MRTR、前端/UI。`/admin/mcp` 已在 011 实现，不再列为不做项。

## Architecture

```text
浏览器 /api/v1/** ─┐        MCP 客户端 /mcp /sse /messages /artifacts ─┐
                   ▼                                                    ▼
    nginx（同源；/sse 关缓冲；透传 Mcp-*；proxy_pass 不带路径；/mcp 只认 api-key）
                   ▼
 Spring Boot 4.1.1 (JDK 25 / Tomcat 11)
   AuthFilter: /api/v1→JWT | /mcp /sse /messages→仅 api-key | /artifacts→只认签名
   管理面 Controller(67) ─ Service（校验/乐观锁/审批/导入/Apifox 源）
   EraRouterServlet(POST /mcp) ─ 形态二 SDK | 形态三自研 | 形态一 SSE(SDK)
   工具执行链 inputSchema → 上游 REST（15s / SSRF）→ 内容块映射
   产物本地存储+签名 URL+Range | 清理（跨租户专用 Mapper）| 审计 | mcp_config 热生效
        │                              │                              │
   MySQL 8.0.30+/PG 13+           Redis 7.4                    本地存储根（TTL 168h）
   （18 表；Flyway V1~V5）         （缓存广播/会话/协商缓存）
```

## 后端能力地图（收口）

状态：✅ 已完成并验收；所有能力均由子 spec 承接实现与证据。

| 能力块 | 内容 | 阶段 | 状态/落点 |
| --- | --- | --- | --- |
| 工程与数据底座 | env fail-fast（缺必需键 / prod+dev / s3 拒启）；`@Sensitive`；MyBatis-Plus 插件链；雪花+RC；Flyway V1~V5 双方言；审计/清理/缓存/日志；CI 卡口 | 0 | ✅ 002/003/012；env 30 键、18 表 |
| 管理面 S0（31） | 首页 2 / 服务 8 / 批量 4 / 导入 3 / 标签 5 / 工具 7 / 批量 2 | 0 | ✅ 004/005/013；字段级契约与实现完成 |
| MCP 三形态 + 工具运行时 | 形态一 `/sse`+`/messages`；形态二 SDK；形态三自研（`server/discover`、必需头、`resultType/ttlMs/cacheScope`）；租户动态工具/能力快照；`tools/list` 过滤 + `tools/call` 处理器内再鉴权（R8） | 0 | ✅ 006/007；DSH 真机 014 |
| 产物/二进制/SSRF | `url→blob`（SSRF 8+8）、`base64→blob`；输出 `base64` 或 `uri`（`resource_link` 版本降级）；本机存储；签名下载（15min）；TTL 168h；按 `storage_type` 清理 | 0 | ✅ 008；S3 二期；无 `resources/read` 兜底 |
| 鉴权/会话/租户 | dev 4 护栏 + AuthFilter；形态一会话绑定（404、不终止）；api-key（内嵌租户、SHA-256、范围）；JWT cookie/CSRF；RBAC | 0 骨架/1 完整 | ✅ 006/009；权限矩阵验收完成 |
| S1·S2·S3（18/9/9 + 管理面 MCP） | S1 认证/租户/用户/api-key；S2 审批+配置；S3 通知 5 + agent-token 4 + 管理面 MCP（10 工具、审计） | 1/2/3 | ✅ 009/010/011；V5 已落 |
| 运维/测试 | 清理（导入/产物/通知/日志）；CI 双库、禁词、RC/软删断言；nginx 约束（D9）；DSH 真机（014） | 0+ | ✅ 012/014；Actions 双库绿/违规 PR 红已验 |
| Apifox 导入源 | 开放 API + 访问令牌读取项目/模块接口（只读），复用 013 导入会话生成候选并导入工具 | U11 | ✅ 016；真实项目 67 候选/67 导入；015 归档 |

## 关键约束（细则是各子 spec 与 docs）

- **数据/API**：18 表；`tenant_id` 隔离；雪花；`deleted_seq` 拦截器；`*_norm`+deleted_seq 唯一；`0900_bin`；RC；审批草稿式；env 30 vs config 11；Flyway V1~V5 双方言。信封 `{code,message,data,traceId}`；分页 `{list,total,page,pageSize}`；`40002` ≠ `40901`；鉴权分流（`/api/v1` JWT；`/mcp /sse /messages` 仅 api-key；`/artifacts` 签名）。
- **安全/协议**：红线 19 条（基线 §1）逐条落代码（R1~R8 安全、R9~R15 一致性、R16~R19 协议）；凭据不入日志/审计/堆栈/curl；Apifox 令牌仅出站头/环境回退，不入库/审计/日志；MCP 两层错误（协议 JSON-RPC `-32601/-32602/-32603/-32020/-32021/-32022`；上游失败 `isError:true`；401/403/404）；`DELETE /mcp` 非现代标识 204、现代标识 405（M18）。
- **测试/结构**：单测 + Testcontainers（MySQL 8.0.36 + PG 16）+ 协议矩阵 + SSRF + 清理 + 真实客户端证据；纯后端无 UI E2E/视觉（两桩 exit 2）；Java 包根 `com.veronicadavichi.mcprestbridge`，`modules/*`、`infra`、`artifacts` 分层对齐。子 spec 尺寸预算：design ≤4,500 tokens（硬 5,000）、requirements/tasks ≤2,000、README ≤800、行数 ≤400。

## 收口门禁与遗留（子 spec 定案后）

| 项 | 状态 |
| --- | --- |
| U1~U4 | ✅ 已由 012 关闭：`.gitattributes`、Docker/Testcontainers、MySQL/PG、CI gates 与 GitHub Actions 真机（T-O7） |
| G1~G6 | ✅ 已定案并落地：G1→006/009；G2→004；G3→003；G4→004/005/013；G5→011；G6→002/003 |
| 接口稿 A7/A9/A11/A16/A17/A19、A4/A5/A18 | ✅ 已定案并于 004/005 实现；可复查 |
| M8/M10/M18/U10、Flyway Q2/Q3 | ✅ 已定案于 005/006/007/002/003；MRTR 二期 |
| 真实客户端 | ✅ DSH 0.4.0-rc.1 已验（014，隔离 profile + 桌面真机）；Dify/Codex/OpenClaw/WorkBuddy 后置、不宣称 |
| Apifox（U11） | 原 015 双路验证已归档；原意由 016「Apifox 项目/模块导入源」承接并完成真实项目验证 |
| U11 后续 | ⏳ NFR/SLO、压测、Prometheus/OTel、镜像发布流水线仍待（非阻塞） |
| docs 回写 | ⏳ 历史稿旧计数/描述（30/62、env 27、V1~V4、旧 Apifox 同步表述等）未全面回写；以子 spec/代码为准 |

**依赖链（已走完）**：U1~U4 → 002 骨架 + 003 V1~V5 → 004/005/013 管理面 31 → 006/007 MCP → 008 产物/SSRF → 阶段 0 验收；S1（009）→ S2（010）→ S3（011）；012 部署/CI；014 DSH；016 Apifox 导入源。
