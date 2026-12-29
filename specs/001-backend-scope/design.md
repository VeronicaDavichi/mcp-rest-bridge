# Design: 后端可实施范围与分期（Backend Scope）

> Related: [requirements.md](./requirements.md) · [tasks.md](./tasks.md) · 只做映射/切片；契约以 `docs/` 为唯一真源。

## Technical Vision

**一个 Spring Boot 4.1.1 单体**（JDK 25 / MyBatis-Plus 3.5.17 / Flyway / MCP SDK 2.1.0）承载：

- **管理面 REST** `/api/v1/**` → **67 接口**（核心 31 / S1 18 / S2 9 / S3 9）；凭据：S0 `dev` 固定主体，S1 起 JWT（HttpOnly cookie / Bearer）。
- **数据面 MCP** `POST /mcp`（形态二/三）、`GET /sse` + `POST /messages`（形态一）→ api-key；S0。
- **产物下载** `GET /artifacts/{id}?sig=&exp=` → URL 签名（含 tenant_id，15 分钟）；S0。
- **管理面 MCP** `POST /admin/mcp` → `agent_token`；S3（本期不做）。

**取舍**：SDK 承载形态一/二，形态三（`2026-07-28`）自研；`EraRouterServlet` 按 `Mcp-Method` 分流（D6/D9）。**当前目标 = 阶段 0**：核心 31 接口 + 三形态 MCP + 本机存储 + `auth.mode=dev`（4 护栏）。

## Context

- 仓库（2026-12-28）：仅设计文档 + LeanSpec 地基；`docs/` 冻结 v0.1（2026-10-23）；`stack-decision.md` 锁后端栈。规模（子 spec 后）：**管理面 67 接口**（核心 31 + 18 + 9 + 9）；3 形态×5 版本；17 表（V5 后 18）；env 26→27 键 vs page 11；红线 19 条。
- 本会话实测：无 `.gitattributes`、PATH 无 Docker/Maven/MySQL、`java` 22 → **U1~U4 未关闭**（DoR D-2）；字段级契约与 G1~G6 已在子 spec 定案（见 README 子 Spec 地图/已定案门禁）。
- 编号：`A2/B1/D6` 指 `设计决策记录.md`；`接口稿 A7` 指 `前后端交互接口设计.md §7`。

## Goals / Non-Goals

- **Goals**：能力地图 + 开工门禁/未决（不拍板）+ 细节余量；**Non-Goals**：不写代码/不改 `docs/`/不做前端与 UI E2E；不实现 `resources`/`prompts`、长连接上游、S3、配额限流、OAuth/SSO、`stdio`、用户组、站外通知/推送、MRTR；不复制字段级契约/DDL/报文。

## Architecture

```text
浏览器 /api/v1/** ─┐        MCP 客户端 /mcp /sse /messages /artifacts ─┐
                   ▼                                                    ▼
    nginx（同源；/sse 关缓冲；透传 Mcp-*；proxy_pass 不带路径；/mcp 只认 api-key）
                   ▼
 Spring Boot 4.1.1 (JDK 25 / Tomcat 11)
   AuthFilter: /api/v1→JWT | /mcp /sse /messages→仅 api-key | /artifacts→只认签名
   管理面 Controller(31 核心→67) ─ Service（校验/乐观锁/审批/导入）
   EraRouterServlet(POST /mcp) ─ 形态二 SDK | 形态三自研 | 形态一 SSE(SDK)
   工具执行链 inputSchema → 上游 REST（15s / SSRF）→ 内容块映射
   产物本地存储+签名 URL+Range | 清理（跨租户专用 Mapper）| 审计 | mcp_config 热生效
        │                              │                              │
   MySQL 8.0.30+/PG 13+           Redis 7.4                    本地存储根（TTL 168h）
   （17 表；Flyway V1~V4）         （缓存广播/会话/协商缓存）
```

## 后端能力地图

状态：✅ 契约已定；⚠️ 有条件；🅿️ 后续阶段仅规划。

| 能力块 | 内容 | 阶段 | 状态/阻塞 |
| --- | --- | --- | --- |
| 工程与数据底座 | env fail-fast（缺必需键 / prod+dev / s3 拒启）；`@Sensitive`；MyBatis-Plus 插件链；雪花+RC；Flyway V1~V4 双方言；清理 Mapper；CI | 0 | ⚠️ U1~U4；`backend.test`/目录名未定；双库 Q2；B7 待实测 |
| 管理面 S0（31） | 首页 2 / 服务 8 / 批量 4 / 导入 3 / 标签 5 / 工具 7 / 批量 2 | 0 | ✅ 字段级已定案（004/005/013）；接口稿 A7/A11/A16/A17/A19 已关闭 |
| MCP 三形态 + 工具运行时 | 形态一 `/sse`+`/messages`；形态二 SDK（无会话；缺版本头按 2025-03-26）；形态三自研（`server/discover`、必需头、`resultType/ttlMs/cacheScope`）；按租户动态工具 + 能力快照（空→无 `tools` 键）；`tools/list` 过滤 + `tools/call` 处理器内再鉴权（R8）；`inputSchema` 三态+1 派生 | 0 | ✅ Router 已 spike；G1 已定案；**DSH 真机见 014（隔离 profile 已验）**；MRTR 二期 |
| 产物/二进制/SSRF | `url→blob`（8+8）、`base64→blob`；输出 `base64` 或 `uri`（≥2025-06-18 `resource_link`）；本机存储；签名下载（15min）；TTL 168h；按 `storage_type` 清理 | 0 | ✅；S3 二期；`resources/read` 兜底无 |
| 鉴权/会话/租户 | dev 4 护栏 + AuthFilter 骨架；形态一会话绑定（404、不终止）；api-key（内嵌租户、SHA-256、范围）；JWT cookie | 0 骨架/1 完整 | ⚠️ api-key 管理在 S1 → G1 |
| S1·S2·S3（18/9/9 + 管理面 MCP） | S1 认证/租户/用户/api-key；S2 审批+配置；S3 通知 5 + agent-token 4 + 管理面 MCP（10 工具、审计） | 1/2/3 | 🅿️；S3 需加表/列（G5） |
| 运维/测试 | 清理（导入/产物/通知/日志）；CI 双库、禁词、RC/软删断言；nginx 约束（D9）；DSH/Apifox 真机（014/015） | 0+ | ⚠️ U1~U4 环境未执行；真机未执行前不宣称 |

**明确不做（本期）**：`resources`/`prompts`（`-32601`）、长连接上游、S3、配额/限流（42901 预留）、OAuth/SSO、`stdio`、用户组、站外通知、推送、管理面 MCP、MRTR。

## 关键约束（细则见 docs）

- **数据/API**：17 表；`tenant_id` 隔离；雪花；`deleted_seq` 拦截器；`*_norm`+deleted_seq 唯一；`0900_bin`；RC；审批草稿式；env 26 vs config 11；Flyway V1~V4 双方言。信封 `{code,message,data,traceId}`；分页 `{list,total,page,pageSize}`；`40002` ≠ `40901`；鉴权分流（`/api/v1` JWT；`/mcp /sse /messages` 仅 api-key；`/artifacts` 签名）。
- **安全/协议**：红线 19 条（基线 §1）逐条落代码（R1~R8 安全、R9~R15 一致性、R16~R19 协议）；凭据不入日志/审计/堆栈/curl；MCP 两层错误（协议 JSON-RPC `-32601/-32602/-32603/-32020/-32021/-32022`；上游失败 `isError:true`；401/403/404）；`DELETE /mcp` 非现代标识 204、现代标识 405（M18）。
- **测试/扩展**：单测 + Testcontainers（MySQL 8.0.36 + PG 16；V1~V4、隔离、软删、唯一 6 用例、RC、CAS、清理）+ 协议（三形态×5 版本、A1、R8 直调、能力快照、内容裁剪、SSRF 8 用例）；纯后端无 UI E2E/视觉（两桩 exit 2）；CI 待建（U4）；DSH 真机（014）与 Apifox 双路（015）为独立验收。扩展位：字段级契约/DDL/MCP 报文 → 新 detail spec（写 Controller 前）；决策 → 基线 §2 + 本表；任务 → `tasks.md`。**子 spec design ≤4,500 tokens（硬 5,000）、requirements/tasks ≤2,000、README ≤800；行数 ≤400**。

## 开工门禁与待定项（子 spec 定案后）

| 项 | 状态 |
| --- | --- |
| U1~U4 | ⛔ 环境执行未关闭（012 已给 `.gitattributes`/compose/CI 方案与卡口） |
| G1~G6 | ✅ 已定案：G1→006/009；G2→004；G3→003；G4→004/005/013；G5→011；G6→002/003（详见 README「已定案的门禁」） |
| 接口稿 A7/A9/A11/A16/A17/A19、A4/A5/A18 | ✅ 已定案：004（A4/A5/A16/A17/A18/A19）、005（A7/A9/A11）；可复查 |
| M8/M10/M18/U10、Flyway Q2/Q3 | ✅ 已定案：006（M18/U10）、007（M8）、005（M10）、002/003（Q2=B、Q3=Flyway）；MRTR 二期 |
| 真实客户端 | **DSH 0.4.0-rc.1 先打通**（014）：modern 2026-07-28 真机已在隔离 profile 验证；Dify/Codex/OpenClaw/WorkBuddy 后置，不得宣称已验证 |
| U11 剩余 | 012 已覆盖 health/CI/测试分层/备份/限制；SLO/压测/Prometheus/OTel/发布流水线仍待；**Apifox 由用户给环境，apifox-mcp + apifox-cli 两路真机验证（015），当前未执行、CLI 未安装** |
| docs 回写 | ⚠️ 31 核心/67 管理面、env 27、V5 18 表、`POST /tools`、agent-token 4 接口、DSH 现代协议字段待同步 docs |

**Stage 0 依赖链**：U1~U4 → 002 骨架 + 003 V1~V4 → 004/005/013 管理面 31 → 006/007 MCP → 008 产物/SSRF → 阶段 0 验收；S1（009）→ S2（010）→ S3（011）。
