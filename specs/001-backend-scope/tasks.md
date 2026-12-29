# Tasks: 后端可实施范围与分期（Backend Scope）

> Related: [requirements.md](./requirements.md) · [design.md](./design.md) · [README.md](./README.md)
> 收口说明：任务已细化到子 spec（002~008、013 阶段 0；009~011 阶段 1~3；012 部署/CI；014 DSH 真机；016 Apifox 导入源；015 已归档）；本文保留总览里程碑与最终勾选。

## Implementation Strategy

- TDD；先门禁 → 骨架/数据层 → 管理面 → MCP → 产物/SSRF → 阶段 0 验收。
- 契约先行：`docs/` 为设计输入；字段级契约（G4）与 A7/A16/A17/A19 拍板后落子 spec。
- 验证：单测 + Testcontainers 双库 + MCP 三形态/五版本 + SSRF 8 用例 + CI 卡口 + 真实客户端（DSH 014、Apifox 016）；纯后端，无 UI E2E/视觉任务（桩保持 exit 2）。

## Phase 0: 开工门禁

- [x] **T0.1** 关闭 U1~U4（`.gitattributes`、Docker/Testcontainers、MySQL 8.0.30+、Actions + 本地脚本）
  - Test: `git check-attr`、`docker info`、`SELECT VERSION()`、CI 绿。Refs: REQ-1, REQ-7
  - 已完成：012（Docker/compose/nginx/双库、`ci-gates.py`、GitHub Actions PR/违规 PR 真机）。

- [x] **T0.2** 补 31 接口字段级契约（已由 004/005/013 定案）
  - Test: 每接口字段类型/必填/示例齐全；DoR D-3 关闭。Refs: REQ-3

- [x] **T0.3** 拍板 G1~G4 与接口稿 A7/A11/A16/A19
  - Test: 结论回写基线 §2 + 本 spec G/U 表。Refs: REQ-3, REQ-4, REQ-5
  - 已完成：G1~G6 与接口稿/协议待定项均落各子 spec。

- [x] **T0.4** 定 `backend.test`、三个目录名、双库路线 Q2/Q3
  - Test: 实施结构已收口——`backend/`、`harness/`、`deploy/frontend-dist`（前端占位）；测试栈 JUnit5+AssertJ+Mockito+Testcontainers+RestAssured（012）；Q2=B / Q3=Flyway（002/003）。Refs: REQ-1, REQ-7

## Phase 1: 工程骨架与数据底座

- [x] **T1.1** Maven/Spring Boot 4.1.1 骨架；profiles；env 30 键绑定与启动校验
  - Test: 缺键 / prod+dev / s3 / Apifox 配置非法 / 回拨 各失败用例。Refs: REQ-1

- [x] **T1.2** Flyway 双方言 V1~V5 + 种子
  - Test: MySQL 8.0.36 与 PG 16 空库升级成功；脚本成对；information_schema 一致。Refs: REQ-1, REQ-2

- [x] **T1.3** MyBatis-Plus 插件链 + 方言收敛层
  - Test: 分页/租户/乐观锁集成测试；插件顺序断言；禁词 0。Refs: REQ-2, REQ-7

- [x] **T1.4** 软删拦截器 + RC + 雪花 workerId
  - Test: 软删后同名不 500；漏加即红；`@@transaction_isolation` = RC。Refs: REQ-1, REQ-2

- [x] **T1.5** 信封/错误码/traceId/分页 A 形状/Jackson 3 `@Sensitive`/ID 字符串化
  - Test: 各码信封与 HTTP；分页字段；敏感 `***` 与写回保留。Refs: REQ-3

- [x] **T1.6** 操作日志（显式 tenantId 异步）+ 清理专用 Mapper/白名单 + 4 个清理任务
  - Test: 异步落对租户；两租户全清、未过期不动；日志无敏感值；detail 白名单含 016 源标识。Refs: REQ-2, REQ-5, REQ-7

- [x] **T1.7** 配置分层（env 30 vs mcp_config 11）+ 生效链 + Redis 广播
  - Test: 键无交集；租户覆盖；热生效；越界 `40001`。Refs: REQ-1, REQ-6

## Phase 2: 管理面阶段 0（31 接口）

- [x] **T2.1** 服务 8 + 批量 4 + 鉴权参数映射
  - Test: CRUD/筛选/分页；唯一名 `40002`；简称 `40001`；批量部分失败 `20001`；A17 后补删服务用例。Refs: REQ-3

- [x] **T2.2** 标签 5（含统一改名合并）
  - Test: 合并影响服务数、事务回滚、删标签解绑。Refs: REQ-3

- [x] **T2.3** 工具 7（含 `POST /tools`）+ 批量 2（curl 预览、导出 `x-mcp-kind`）
  - Test: 工具名 `40001`；5 筛选项；预览掩码；导出 OpenAPI 3.1。Refs: REQ-3

- [x] **T2.4** 导入会话 3（上传解析/commit/放弃；TTL 30 分钟）
  - Test: 内容探测 3 版本 × 2 格式；>10MB `40001`；commit 幂等；冲突服务端判定；016 Apifox 导入源复用本流程。Refs: REQ-3

- [x] **T2.5** 首页 2（overview；traffic 按 A16 定案）
  - Test: 四计数（资源/提示词=0）；traffic 按拍板指标。Refs: REQ-3

## Phase 3: 对外 MCP 数据面

- [x] **T3.1** AuthFilter 路径分流 + api-key 校验 + 形态一会话绑定 + Origin
  - Test: 跨主体 POST → 404 且流零新增；cookie 调 `/mcp` 拒；401/403。Refs: REQ-4

- [x] **T3.2** EraRouterServlet + 形态一 SSE（SDK）+ 形态二（SDK）+ 形态三（自研）
  - Test: `initialize`→形态二；`Mcp-Method: tools/list`→形态三；`server/discover`；`-32020/-32022`。Refs: REQ-4

- [x] **T3.3** 动态工具注册 + 能力快照 + 可见性过滤 + 处理器内再鉴权
  - Test: 只列可见；隐藏工具直调拒且不上游；空租户无 tools 键；握手定格。Refs: REQ-4, REQ-5

- [x] **T3.4** `tools/call` 执行链（inputSchema/上游/15s/两级错误/内容映射与版本裁剪）
  - Test: 参数语义；`isError` vs JSON-RPC；5 版本内容块矩阵；协议头（U10）。Refs: REQ-4, REQ-5

- [x] **T3.5** 协商版本缓存 + `mcp.file_interface_enabled` 方言上限
  - Test: `min(协商版本, 上限)`；开关热生效。Refs: REQ-4

## Phase 4: 产物、二进制与 SSRF

- [x] **T4.1** 输入侧 `url→blob`（SSRF 8+8）+ `base64→blob` + 大小/超时
  - Test: 8 用例全拒；重定向默认关；rebind/5GB 拒绝。Refs: REQ-5

- [x] **T4.2** 输出侧 `base64`（告警）与 `uri`（签名 URL / `resource_link` 版本降级）
  - Test: 内容块按版本裁剪；阈值告警。Refs: REQ-5

- [x] **T4.3** 本机存储 + `mcp_artifact` + `GET /artifacts/{id}` 签名下载
  - Test: 有效签名 200 流；过期/篡改/跨租户拒绝；AuthFilter 放行。Refs: REQ-5

- [x] **T4.4** 产物清理（按 storage_type、先文件后行、幂等、03:30）
  - Test: 两租户清掉；缺文件不失败；download_count 异步。Refs: REQ-5, REQ-7

## Phase 5: 阶段 0 验收

- [x] **T5.1** 阶段 0 验收：双库集成 + MCP 三形态矩阵 + SSRF + A1 + R8 + 清理
  - Test: REQ 验收清单逐项勾选；`verify-one.sh 001-backend-scope --dry-run` 可列验证点；当前全量 251 tests × 双库通过。Refs: REQ-1~REQ-5, REQ-7

- [x] **T5.2** 部署约束验收（nginx/compose/SSE 长连接/`/artifacts` 可达/头透传）
  - Test: 部署验收清单；D9 反例可复现且被排除。Refs: REQ-7

## Phase 6: 阶段 1~3（009/010/011 已完成）

- [x] **T6.1** 阶段 1：认证 4 + 租户 4 + 用户 5 + api-key 5（18）
  - Test: REQ-6 验收（009 complete）。Refs: REQ-6

- [x] **T6.2** 阶段 2：审批 7 + 配置 2（9）
  - Test: REQ-6 + 审批 6 不变量逐条（010 complete）。Refs: REQ-6

- [x] **T6.3** 阶段 3：通知 5 + agent-token 4 + 管理面 MCP（另需 `mcp_agent_audit`/`token_type`，V5）
  - Test: REQ-6 + V1~V10（011 complete）。Refs: REQ-6

## Verification Checklist

- [x] Phase 0~6 任务完成（阶段 0~3 与部署/真实客户端/Apifox 导入源）
- [x] REQ-1~REQ-7 Acceptance Criteria 全过（阶段 0~3 分别由子 spec 验收）
- [x] `./harness/verify-spec.sh` 与 `python harness/check_spec.py` exit 0
- [x] DoR D-1~D-7 全绿；G1~G6 与接口稿待定项有结论
- [x] 无假通过；子 spec 行数/预算满足；001 为总览索引；双库全量 251 tests 通过
