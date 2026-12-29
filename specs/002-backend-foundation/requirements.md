# Derived Requirements: 后端工程地基（002-backend-foundation）

> Related: [design.md](./design.md) · 父 [001](../001-backend-scope/README.md) · 依据：基线 §1/§5/§6；接口稿 §3.1/§3.2/§4.1.1；数据库稿 §6/§12/§15.1；兼容性稿 §5/§8；stack-decision §2。

## 0. 项目文档摘要

> `docs/` 当前为扁平目录（无子目录）；本 spec 采用：

| 文件 | 采用点 |
| --- | --- |
| docs/设计基线.md | 红线、DoR、U1~U4/U11 |
| docs/前后端交互接口设计.md | §3.1 信封/错误/分页、§4.1.1 契约与分期 |
| docs/数据库设计.md | §6 表/隔离/软删、§12 env、§15.1 清理 |
| docs/数据库兼容性评估.md | §5/§8 双库差异、SQL 禁止清单、Flyway |
| docs/设计决策记录.md | B 类决策（RC/软删/雪花/审计）依据 |
| stack-decision.md | Boot 4.1.1 / JDK 25 / MP 3.5.17 / MCP SDK 2.1.0 / Flyway |

> MCP 协议稿与管理面 MCP 稿不直接约束本 spec（分别见 006/011）。

## Overview

把 `docs/` 里已定但散落的横切约定固化为**一个工程骨架 + 一组拦截器/错误/审计/清理基础设施**，并补齐 docs 未定的实现决策（见 design.md F1~F13）。

## Derived Requirements

### REQ-F1: 配置与启动门禁（P0）

**User Story**: 运维/开发者要错误配置在启动即暴露，避免带病上线。

**Acceptance Criteria**:
1. GIVEN 缺必需 env、未知 `MCP_*` 键（S3 预留键与测试专用 `MCP_TEST_DB` 除外）、`prod`+`dev`、`MCP_STORAGE_BACKEND=s3` 或 MySQL URL 缺 `connectionTimeZone=UTC` WHEN 启动 THEN 拒绝启动并**一次列出全部问题**（不打印密钥值、不回落 local）。
2. GIVEN 正常配置 WHEN 启动 THEN 成功；启动后 RC 隔离级别、MySQL `STRICT_ALL_TABLES` 生效；`workerId` 被占用时第二实例拒绝启动；时钟回拨 >5ms 拒绝启动/停服。
3. GIVEN `MCP_DB_DIALECT=mysql|postgresql` WHEN 空库启动 THEN Flyway 只跑该方言的 `V1~V4`；`validate-on-migrate=true`、`clean-disabled=true`。

**Priority**: P0

### REQ-F2: 统一 Web 契约（P0）

**User Story**: 前端/测试要可预测的响应结构与错误语义。

**Acceptance Criteria**:
1. GIVEN 任意管理面响应 WHEN 成功/失败 THEN 信封 `{code,message,data,traceId}` + HTTP 按 F9；响应头回写 `X-Trace-Id`。
2. GIVEN 参数校验失败 THEN `40001` + 排序后的 `data.errors[]`；未知路由 `40401`；方法不允许 `40500`；未捕获异常 `50001` 且响应不含堆栈。
3. GIVEN 分页参数非法 THEN `40001`；合法 THEN `data={list,total,page,pageSize}`；出参 ID 为字符串、时间为 ISO-8601 UTC。
4. GIVEN 敏感字段非 null THEN 输出 `***`；null 保持 null；实现只走统一 `@Sensitive` 序列化器。

**Priority**: P0

### REQ-F3: 持久层隔离、软删、乐观锁与方言（P0）

**User Story**: 业务代码不得手写租户/软删条件，且双库行为一致。

**Acceptance Criteria**:
1. GIVEN 两租户各有数据 WHEN 任一租户查询 THEN 自动带 `tenant_id`（白名单表除外）；跨租户按 id 访问按各接口约定 404/403。
2. GIVEN 软删表删除后新建同名 WHEN 查询 THEN 不出现多行/500；`deleted_seq=0` 由拦截器追加，已有条件不重复追加；清理 Mapper 不经过拦截器。
3. GIVEN 并发更新 WHEN `version` 失配 THEN `40901` + `data.current`；`mcp_config`/`mcp_user` 不参与乐观锁。
4. GIVEN 任一 Mapper 使用方言 WHEN 双库测试 THEN 仅 `databaseId` 分支差异，Java 零方言 `if`；SQL 禁止清单命中 0。

**Priority**: P0

### REQ-F4: 审计、清理、异步与脱敏（P0）

**User Story**: 出问题能追溯、垃圾能清理、凭据不落盘。

**Acceptance Criteria**:
1. GIVEN 管理面写操作 THEN 审计与业务同事务写入 `mcp_operation_log`；GIVEN `tools/call` THEN 调用日志异步批量写入且显式 `tenantId`、字段齐全（含 tool/service/token/result/duration/requestId）。
2. GIVEN 两个租户各有过期与未过期行 WHEN 清理任务运行 THEN 两租户过期行全清、未过期不动；每批 500、`SELECT…LIMIT`+`DELETE IN`、不读 `TenantContext`。
3. GIVEN 带凭据的调用/异常 WHEN 检查日志、`detail_json`、堆栈 THEN 不出现凭据明文、sessionId 原文；`detail_json` 只白名单字段。
4. GIVEN 异步写库 THEN 任务显式携带 `tenantId`，无 `TaskDecorator`；集成测试断言落到正确租户。

**Priority**: P0

## Non-Functional Requirements

- WHEN 启动配置非法 THEN 拒绝启动而非 WARN；WHEN 解析失败 THEN 不降级放行。
- WHEN 批量写库 THEN 每批 500；WHEN 日志/审计运行 THEN 不因审计失败改变成功响应（仅告警）。
- WHEN 多实例 THEN 启动 workerId 占位互斥；配置缓存失效走 Redis 广播。

## Success Criteria

- [x] REQ-F1~REQ-F4 的 Acceptance Criteria 通过（对应的自动化用例在 Testcontainers 双库上全绿）
- [x] `mvn -B verify`（或等价）在 mysql / postgres 两种 `MCP_TEST_DB` 下均通过
- [x] 本 spec 的 F1~F13 决策已落到代码常量/配置；无开发期再决策项
