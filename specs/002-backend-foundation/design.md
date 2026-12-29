# Design: 后端工程地基（002-backend-foundation）

> 父: [001](../001-backend-scope/README.md) · 相关: [003 数据库](../003-database-schema/README.md) · 契约细节以 `docs/` 为准；本文补齐 docs 未定的实现决策。

## 目标与范围

建立 `backend/` Maven 工程与横切能力：配置/启动门禁、统一信封与错误、traceId、分页、ID/时间序列化、`@Sensitive`、MyBatis-Plus 插件链与方言收敛、雪花/RC、审计与清理基础设施、日志脱敏、测试固件。

**不含**：业务接口（004/005）、DDL（003）、MCP 协议（006/007）、产物（008）、阶段 1~3（009~011）、CI/部署（012）。

## 决策（本 spec 拍板；后续 spec 不得另起口径）

| # | 决策 |
| --- | --- |
| F1 | 目录：`backend/` Java 工程；`frontend/` 留给前端；`harness/` 维持现状。包根 `com.veronicadavichi.mcprestbridge`，主类 `McpRestBridgeApplication`；分层 `common / config / auth / infra / modules / mcp`。`infra` 与 `artifacts` 内部同样按 `controller / service / entity / mapper / dto`（及 `config / util / security / storage / context`）分层。 |
| F2 | `groupId=com.veronicadavichi.mcprestbridge`、`artifactId=mcp-rest-bridge`、`version=0.1.0-SNAPSHOT`；Maven 3.9.16 + JDK 25；`maven-compiler-plugin` release 25。 |
| F3 | 双库路线 = **B 同级**，迁移 = **Flyway**（关闭 Q2/Q3）；`MCP_DB_DIALECT` 唯一决定方言；MySQL JDBC URL 必须含 `connectionTimeZone=UTC`（启动校验）。 |
| F4 | 启动校验 `StartupGuard implements InitializingBean`，在 Tomcat 启动前抛出使上下文失败的异常；**所有缺失/非法键一次列全**。 |
| F5 | 插件链：TenantLine → **SoftDeleteInnerInterceptor（自研）** → DynamicTableName（预留） → Pagination → OptimisticLocker（对 DB C12 顺序的唯一扩展）。 |
| F6 | 雪花 `workerId` 用 Redis 占位 `mcp:worker:{id}`：`SET NX PX 30000`，每 10s 续期；冲突/续期失败 → 停止服务。回拨 >5ms：启动失败、运行抛错。 |
| F7 | `version` 初始 `0`；每次成功更新 `+1`；CAS 影响行 0 → `40901` + `data.current`；`mcp_config`/`mcp_user` 不参与乐观锁（保留列、接口不要求）。 |
| F8 | 管理面审计与业务**同事务同步**落库；MCP 调用日志、`last_used_at`、`download_count` **异步批量**（每批 500 / 500ms），显式 `tenantId`；禁用 `TaskDecorator`。 |
| F9 | 管理面错误码 `50002` 的 HTTP 状态按接口稿表取 **502**（其余 `code/100`）；新增 `40500`(405) / `41500`(415) 两个兜底码。下载/导出不套信封；ID 出参一律字符串。 |
| F10 | 校验错误 `data.errors[]` 元素 `{field,message}`；`field` 为 camelCase 路径（`authParams[0].value`）；按 field 排序。 |
| F11 | `traceId`：请求头 `X-Trace-Id`（≤64 且 `[A-Za-z0-9-]`，否则丢弃）→ 生成 32 位 hex；响应头回写，MDC 注入日志。 |
| F12 | 时间：DTO 用 `Instant` → ISO-8601 UTC（`...Z`）；仅日期用 `LocalDate`（`yyyy-MM-dd`）；请求接受带偏移 ISO-8601；DB 存 UTC。 |
| F13 | 未知 `MCP_*` env 键（未登记；S3 预留键与测试专用 `MCP_TEST_DB` 视为已登记）→ 启动失败，防拼写错误。缺省值以 DB §12.1.1 为准。 |

## 工程与依赖

```
backend/
  pom.xml
  src/main/java/com/veronicadavichi/mcprestbridge/
    McpRestBridgeApplication.java
    common/   ApiResponse, ErrorCode, BizException, GlobalExceptionHandler, PageResult, TraceIdFilter, Sensitive
    config/   EnvProperties, StartupGuard, MybatisPlusConfig, JacksonConfig, AsyncConfig, ConfigCache
    auth/     AuthFilter, AuthContext, PermissionService
    infra/    TenantContext, SoftDeleteInnerInterceptor, SnowflakeIdGenerator, CleanupMapper, AuditService
    modules/  service tag tool imp dashboard config approval notification user tenant token artifact
    mcp/      era transport runtime
  src/main/resources/  application.yml, mapper/**/*.xml, db/migration/{mysql,postgresql}/V1..V4
  src/test/java/...
```

- 依赖：`spring-boot-starter-web` / `validation`、`spring-security-crypto`（仅 BCrypt）、`mybatis-plus-spring-boot4-starter` + `mybatis-plus-jsqlparser`（3.5.17，租户/分页）、Flyway（core/mysql/postgresql）、MySQL/PG 驱动、MCP SDK 2.1.0、`data-redis`、Jackson 3。
- 测试：`spring-boot-starter-test`、`testcontainers-junit-jupiter`、`testcontainers-mysql`、`testcontainers-postgresql`、`rest-assured`。**不用 H2**。
- 不使用 Spring Security 全家桶；鉴权/授权由 `AuthFilter` + `PermissionService` 实现（009）。

## 配置与启动门禁

绑定：`EnvProperties.of(Environment)` 按**精确 env 名**读取（含 `SNOWFLAKE_WORKER_ID`、`SSRF_ALLOWED_PORTS`、`SERVER_PORT` 等例外）；`MCP_*` 未知键检测见 F13。

| 键 | 规则 / 默认 | 违反时 |
| --- | --- | --- |
| `MCP_DB_DIALECT` | `mysql` \| `postgresql`（必填） | 拒启 |
| `MCP_DB_URL/USERNAME/PASSWORD` | 非空；mysql URL 必含 `connectionTimeZone=UTC`；密码不打印 | 拒启 |
| `MCP_DB_POOL_MAX` | 1..100，默认 20 | 拒启 |
| `MCP_REDIS_HOST/PORT/PASSWORD/DB` | host 非空；port 1..65535(6379)；db 0..15(0) | 拒启 |
| `MCP_SESSION_STORE` | `redis`(默认)\|`db`\|`memory`；memory 打 WARN「仅单实例」 | 拒启 |
| `SNOWFLAKE_WORKER_ID` | 0..31（必填）+ Redis 占位（F6） | 拒启 / 停服 |
| `MCP_AUTH_MODE` | `dev`\|`jwt`(默认)；prod profile + dev | 拒启 |
| `MCP_JWT_SECRET` | **所有模式必填**（JWT 签名 + 产物 URL HMAC 域分隔复用，008），长度 ≥32 字符（不打印） | 拒启 |
| `SPRING_PROFILES_ACTIVE` | 逗号分隔，含 `prod`（忽略大小写）= prod | — |
| `MCP_STORAGE_BACKEND` | 仅 `local`；`s3`/其他 → 拒启「本期未实现」 | 拒启 |
| `MCP_STORAGE_LOCAL_ROOT` | local 时必填，可创建且可写 | 拒启 |
| `SSRF_ALLOWED_PORTS` | 端口列表，默认 `80,443`，逐项 1..65535 | 拒启 |
| `SERVER_PORT` / `MCP_LOG_LEVEL` | 8080 / INFO..ERROR，默认 INFO | 拒启 |
| `MCP_NEGOTIATED_VERSION_TTL` | Duration，默认 `24h` | 拒启 |
| `MCP_S3_*` | 本期不读 | 忽略 |

- SQL 初始化：Hikari `transactionIsolation=TRANSACTION_READ_COMMITTED`；MySQL 连接初始化 SQL `SET SESSION sql_mode='STRICT_ALL_TABLES,NO_ENGINE_SUBSTITUTION,ONLY_FULL_GROUP_BY'`；启动后校验隔离级别 = RC、MySQL `@@sql_mode` 含 `STRICT_ALL_TABLES`，否则拒启。
- Flyway：`spring.flyway.locations=classpath:db/migration/${MCP_DB_DIALECT}`；`validate-on-migrate=true`、`clean-disabled=true`、`baseline-on-migrate=false`。
- 登录引导 `MCP_ROOT_INIT_PASSWORD` 由 009 定义（可选；jwt 模式且无 ROOT 时必填）。env 清单 26 → 27 键（另 `MCP_JWT_SECRET` 改为全模式必填），登记到 DB §12.1.1。

## Web 契约

- 成功：`ApiResponse{code:20000,message:"OK",data,traceId}`，HTTP 200；部分失败 `code:20001`，`data={successIds:[...],failed:[{id,code,message}]}`（`id` 为字符串；仅批量接口使用，定义见 004/005）。
- 异常：`BizException(code,message,data?)` → HTTP 按 F9 + 信封；`data` 默认 null。`40001` 的 `data.errors[]` 见 F10；`40901` 的 `data.current` 为当前对象快照（含 id/version）。
- 校验：请求 DTO 用 Jakarta Validation；`@Valid`；`MethodArgumentNotValidException` / `ConstraintViolationException` / `HandlerMethodValidationException` / `HttpMessageNotReadableException` → `40001`；`MaxUploadSizeExceededException` → `40001`「文件超过 10MB」；`NoHandlerFoundException`/`NoResourceFoundException` → `40401`；`HttpRequestMethodNotSupportedException` → `40500`；`HttpMediaTypeNotSupportedException` → `41500`；未捕获 → `50001`，只返回「服务器内部错误」，日志带 traceId+堆栈。
- 列表分页：`page` 默认 1（≥1）、`pageSize` 默认 10（1..100）；非法 → `40001`；响应 `data={list,total,page,pageSize}`；`total` 为数字；ID 出参字符串。
- `@Sensitive`：元注解（`@JsonSerialize(using = SensitiveSerializer.class)`，Jackson 3 `tools.jackson`）；字段非 null → 输出 `***`；null 保持 null；值 `***` = 保留原值的写语义，由各业务 spec 定义；禁止各 Controller 手写掩码。
- 限流/CSRF/CORS：按 docs；无 CORS 配置（nginx 同源）；CSRF 在 009 定义。
- 错误响应同样带 `X-Trace-Id` 头；`traceId` 同时写入 `mcp_operation_log.request_id`。

## 持久层

- MyBatis-Plus：`@MapperScan("com.veronicadavichi.mcprestbridge.modules.**.mapper")` + `com.veronicadavichi.mcprestbridge.infra`；XML 在 `resources/mapper`；分页 `PaginationInnerInterceptor`（按 `DbType` 自动识别）；乐观锁 `OptimisticLockerInnerInterceptor`。
- 租户：`TenantLineInnerInterceptor` 自动追加 `tenant_id`；忽略表 `mcp_tenant`、`mcp_config`；登录按 `tenant_code` 查 `mcp_user` 的 SQL 显式绕过；清理用独立 `SqlSessionFactory`（无插件）。`TenantContext`（ThreadLocal）由 `AuthFilter` 设置/清理；异步与定时任务显式传 `tenantId`。
- 软删：`SoftDeleteInnerInterceptor`（自研，JSqlParser）：表清单 = `mcp_tenant, mcp_user, mcp_client_token, mcp_service, mcp_service_auth_param, mcp_tag, mcp_tool`；SELECT/UPDATE/DELETE 缺少 `deleted_seq` 条件时按表别名补 `AND <alias>.deleted_seq = 0`；跳过 INSERT、已有 `deleted_seq`、清理 Mapper；解析失败直接抛错（不静默放行）。软删统一 SQL：`UPDATE t SET deleted_seq = id, updated_at = ?, version = version + 1 WHERE id = ? AND deleted_seq = 0`。
- 乐观锁：实体 `@Version`；`updateById` 影响行 0 → `40901` 并读当前对象回 `data.current`；自定义 SQL 必须手工 `version = version + 1` 且 `WHERE version = ?`。`mcp_config`/`mcp_user` 不参与（F7）。
- 方言收敛层（仅此一处可写方言）：`upsert`（标签合并、配置）、`deleteLimit`、`truncate` 无、时间桶（004 流量）、`roundTs` 等；全部走 MyBatis `databaseId` 双份 SQL；Java 层零 `if (mysql)`。禁止清单见 012。
- 雪花：`IdType.ASSIGN_ID` + 自定义 `IdentifierGenerator`（41 位 ms（epoch 2024-01-01T00:00:00Z）+ 5 位 workerId + 12 位 seq）；F6 校验；`workerId` 取自 env。`id` 不连续、不暴露。
- RC：Druid 不引入；Hikari 配置与启动断言见上。

## 审计、清理、缓存、日志

- **审计**：`AuditService.record(event)`；管理面写与业务同事务、`source=CONSOLE`、字段按 DB §8.14；MCP `TOOLS_CALL` 用 `AuditBatchWriter` 异步批量（500 条/500ms，shutdown flush、显式 `tenantId`），失败仅告警不阻断响应。
- 敏感过滤：`detail_json` 只写**白名单字段**（如 name/id/result 摘要），不拷贝 request body / headers；写日志前统一过 `LogSanitizer`；禁止记录 `Authorization`、cookie、密码、`value`、调用方凭据、`sessionId` 原文。
- **清理**：独立 `CleanupMapper`（独立 `SqlSessionFactory`，无租户/软删插件）；表 `mcp_import_session, mcp_artifact, mcp_user_notification, mcp_operation_log`。每批 `SELECT id...LIMIT 500` → `DELETE...IN`；独立事务、不读 `TenantContext`；无进展/达 10,000 批即失败。判据：导入/通知取各自到期列、日志保留 180 天；产物 008 按 `storage_type` 先文件后行。调度：导入 `0 */10 * * * ?`、通知 `0 0 3 * * ?`、日志 `0 10 3 * * ?`、产物 `artifact.cleanup_cron`。跨租户清理为唯一例外；忽略表独立维护。
- **配置缓存**：`ConfigCache` 内存 TTL 60s + Redis pub/sub `mcp:config:invalidate`（消息 `{tenantId:0|n}`）；提交后广播；收到即 evict；生效链 `TENANT > GLOBAL(tenant_id=0) > code default`（010 定义 11 键）。
- **日志**：logback pattern 含 `traceId`；`MCP_LOG_LEVEL` 控根级别；不打印请求体/凭据；异常日志过 `LogSanitizer`；启动日志打印 `MCP_DB_DIALECT`、`MCP_AUTH_MODE`、方言上限（来自配置）、`MCP_STORAGE_BACKEND`（不含密钥）。
- **异步**：`ThreadPoolTaskExecutor` `mcpAsync`（core 4 / max 8 / queue 1000）；拒绝策略 CallerRuns；任务显式带 `tenantId`；无 `TaskDecorator`。

## 测试固件

- `AbstractIntegrationTest`：按 `MCP_TEST_DB=mysql|postgresql` 启动 mysql:8.0.36 / postgres:16 与 Redis，`@SpringBootTest(RANDOM_PORT)` + `@AutoConfigureMockMvc`（`spring-boot-starter-webmvc-test`）+ RestAssured（`json-path-gpath`）；静态容器/上下文按 JVM 复用。
- 必需用例：启动缺键、prod+dev、s3、回拨、Flyway、RC、插件顺序、软删同名、租户隔离、40901、`@Sensitive`、错误码/HTTP、traceId、清理、异步落对租户。
- CI/容器/部署不在本 spec（012）；U1~U4 关闭前本地需 Docker。

## 不做 / 后续

- JPA、Spring Security 全栈、H2 兼容、多数据源路由（`route_mode` 逃生舱只留列，不实现）、`TaskDecorator`、跨租户业务查询、DB 级全文检索、分区表、存储过程、触发器、物理外键。
