# Tasks: 后端工程地基（002-backend-foundation）

> Related: [requirements.md](./requirements.md) · [design.md](./design.md) · 父 [001](../001-backend-scope/README.md)

## Implementation Strategy

- 先骨架与启动门禁，再 Web 契约、持久层插件、审计/清理、测试固件；每一层都有独立测试。
- `backend/` 目录由本 spec 创建；所有实现遵守 design.md 的 F1~F13。
- 验证环境：Docker + Testcontainers（U2 关闭后本地可跑，或 CI）。

## Phase F1: 工程骨架

- [x] **T-F1** 创建 `backend/` Maven 工程（`com.veronicadavichi.mcprestbridge`；Boot 4.1.1 / JDK 25 / MP 3.5.17 / Flyway / MCP SDK 2.1.0 / Jackson 3）
  - Test: `mvn -q -DskipTests package` exit 0；`mvn -v` JDK 25；包根/目录符合 design.md
  - Refs: REQ-F1

## Phase F2: 配置与启动门禁

- [x] **T-F2** `EnvProperties` + `StartupGuard`（26+1 键校验、prod+dev、s3、UTC URL、未知 `MCP_*` 检测、一次列全）
  - Test: 每组非法配置一个失败用例；正常配置启动成功；日志不含密钥
  - Refs: REQ-F1
- [x] **T-F3** RC/strict/workerId：Hikari 隔离级别 + MySQL init SQL + 启动断言；Redis `mcp:worker:{id}` 占位与续期；时钟回拨
  - Test: 第二实例启动失败；回拨 >5ms 拒启/抛错；`@@transaction_isolation`=RC；`@@sql_mode` 含 strict
  - Refs: REQ-F1
- [x] **T-F4** Flyway wiring：按 `MCP_DB_DIALECT` 选目录，validate=true、clean=false（DDL 由 003）
  - Test: 空库 mysql/postgres 升级通过；`flyway_schema_history` 表存在
  - Refs: REQ-F1

## Phase F3: Web 契约

- [x] **T-F5** 信封/错误码/异常处理/traceId/分页/Jackson 配置（ID 字符串、Instant UTC）
  - Test: 各错误码 → HTTP 映射（含 50002→502、40500、41500）；`data.errors[]` 排序；X-Trace-Id
  - Refs: REQ-F2
- [x] **T-F6** `@Sensitive` 序列化器 + `SensitiveValues` + 日志脱敏 `LogSanitizer`
  - Test: 非 null → `***`；null → null；不出现手写掩码
  - Refs: REQ-F2, REQ-F4

## Phase F4: 持久层

- [x] **T-F7** MyBatis-Plus 配置 + 租户拦截器 + 自定义软删拦截器 + 乐观锁 + 忽略表白名单/清理专用 SqlSession
  - Test: 软删后同名不 500；租户隔离；CAS 40901；清理会话无租户/软删附加
  - Refs: REQ-F3
- [x] **T-F8** 方言收敛层（`databaseId` 双份：upsert/deleteLimit/流量时间桶）+ 禁用清单自检
  - Test: 双库同用例结果一致；Java 无方言分支；SQL 禁词 0
  - Refs: REQ-F3
- [x] **T-F9** 雪花 ID 生成器（workerId/回拨）
  - Test: ID 单调、位数正确；回拨抛错；双实例 workerId 互斥
  - Refs: REQ-F1, REQ-F3

## Phase F5: 审计、清理、异步、缓存

- [x] **T-F10** `AuditService`（同事务）+ `AuditBatchWriter`（异步、显式 tenantId）+ `detail_json` 白名单
  - Test: 管理写与业务同事务（失败回滚不留审计）；MCP 调用批量落库；敏感字段不落
  - Refs: REQ-F4
- [x] **T-F11** `CleanupMapper` + 调度（导入/通知/日志；产物接口留给 008）+ 每批 500 + 跨租户用例
  - Test: 两租户过期全清、未过期不动；无限循环保护；不读 TenantContext
  - Refs: REQ-F4
- [x] **T-F12** `ConfigCache`（内存 TTL + Redis 广播）与异步线程池（显式 tenantId）
  - Test: 收到失效事件即 evict；异步写落正确租户
  - Refs: REQ-F4

## Phase F6: 测试固件

- [x] **T-F13** `AbstractIntegrationTest`（mysql:8.0.36 / postgres:16 按 `MCP_TEST_DB`）、RestAssured/MockMvc 固件
  - Test: 双库各跑通 smoke；测试可重复、容器复用
  - Refs: REQ-F1~REQ-F4

## Verification Checklist

- [x] 所有 tasks 完成；REQ-F1~REQ-F4 验收通过
- [x] Testcontainers 双库全绿；`./harness/verify-spec.sh` exit 0
- [x] F1~F13 已实现且无遗漏；无开发期未决项
