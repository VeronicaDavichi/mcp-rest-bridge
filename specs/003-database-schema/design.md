# Design: 数据库 Schema 与 Flyway 迁移（003-database-schema）

> 父 [001](../001-backend-scope/README.md) · 依赖 [002](../002-backend-foundation/README.md) · 依据：`docs/数据库设计.md` §6~§15、`docs/数据库兼容性评估.md` §5/§8。

## 目标与范围

把 **17 张表**落成两套 Flyway DDL（MySQL 8.0.30+ / PostgreSQL 13+，compose 用 MySQL 8.0.36 / PG 14，测试用 PG 16）+ `V4` 种子。**不改变 docs 的表语义**；只把 docs 未定的列类型、默认值、索引细节、缺失列定死。

## 决策（DB1~DB13）

| # | 决策 |
| --- | --- |
| DB1 | MySQL：所有表 `ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_bin`；**所有** `VARCHAR/CHAR` 列 `COLLATE utf8mb4_0900_bin`；PG：对应列 `COLLATE "C"`。比 docs「唯一/比较列」更严，消除 `LIKE` 行为分叉。 |
| DB2 | 时间：MySQL `DATETIME(3)`；PG `TIMESTAMPTZ(3)`；**应用层给值**，不用 `NOW()`/`ON UPDATE CURRENT_TIMESTAMP`；时间列不设 DB 默认。审计列 `created_at`/`updated_at` NOT NULL，`created_by`/`updated_by` NULL（系统/种子）。 |
| DB3 | 布尔：MySQL `TINYINT(1)`，PG `BOOLEAN`；默认值写 `1/0`（MySQL）/ `TRUE/FALSE`（PG）；JDBC 映射 `boolean`。 |
| DB4 | JSON：MySQL `JSON`、PG `JSONB`；只整存整取，不在 SQL 内查字段。 |
| DB5 | 主键 `id BIGINT NOT NULL`（应用雪花，非自增）；联合主键/无 id 表见逐表表。 |
| DB6 | 软删表统一 `deleted_seq BIGINT NOT NULL DEFAULT 0`；所有唯一索引含 `deleted_seq`；不建部分索引。 |
| DB7 | 审计列（除特别说明）：`created_at`、`created_by`、`updated_at`、`updated_by`、`version INT NOT NULL DEFAULT 0`；`mcp_config`/`mcp_user` 同样有列，但不参与乐观锁（002 F7）。 |
| DB8 | **G3 关闭**：`mcp_operation_log` 增 `detail_json JSON/JSONB NULL`（A4 引用的审计明细，只存脱敏白名单摘要）。 |
| DB9 | `mcp_negotiated_version` 增 `tenant_id BIGINT NOT NULL`（否则租户插件无列可加）；PK `token_id` 保留；`idx_negotiated_expire(expires_at)`。 |
| DB10 | `mcp_service_auth_param.value VARCHAR(1000) NULL`；`required TINYINT(1)/BOOLEAN NOT NULL DEFAULT 1`；`non_empty NOT NULL DEFAULT 0`；`overridable NOT NULL DEFAULT 1`（冗余，写时按 `value IS NULL` 派生）；**物理列 `is_sensitive NOT NULL DEFAULT 1`**（MySQL 8.0 的 `SENSITIVE` 是保留字，且 DB13 禁止引号；API/DTO 字段名仍为 `sensitive`）；`relation VARCHAR(3) NOT NULL DEFAULT 'AND'`；`seq INT NOT NULL`。 |
| DB11 | V4 种子：默认租户 `id=1, code='default', name='默认租户', name_norm='默认租户', status='ACTIVE'`；3 个内置标签（`示例 #1677FF`、`内部 #52C41A`、`公开 #FA8C16`）；**不种 ROOT**（由 009 的 `RootBootstrapper` 首次启动创建，避免默认口令）。 |
| DB12 | 脚本拆分：`V1__init_tenant_user.sql`（tenant/user/config）、`V2__init_service_tool.sql`（service/auth_param/tag/service_tag/tool/import_session）、`V3__init_runtime.sql`（client_token/token_service_scope/change_request/user_notification/operation_log/artifact/session*/negotiated_version*）、`V4__init_seed.sql`；阶段 3 增 `V5__agent_mcp.sql`（011 定义）。两库同名同语义。 |
| DB13 | DDL 约束：不加物理外键、不用 CHECK、不用部分索引/生成列/函数索引；列名/表名全小写非保留字、**不加引号**；唯一索引名与 docs §8 一致。 |

## 类型映射

| 逻辑类型 | MySQL | PostgreSQL |
| --- | --- | --- |
| 雪花 ID / 外键 | `BIGINT` | `BIGINT` |
| 短字符串 | `VARCHAR(n)` + `UTF8MB4_0900_BIN` | `VARCHAR(n) COLLATE "C"` |
| 固定哈希 | `CHAR(64)` + `utf8mb4_0900_bin` | `CHAR(64) COLLATE "C"` |
| 布尔 | `TINYINT(1)` | `BOOLEAN` |
| 时间 | `DATETIME(3)` | `TIMESTAMPTZ(3)` |
| JSON | `JSON` | `JSONB` |
| 枚举列 | `VARCHAR(n)` | `VARCHAR(n)` |

## 逐表（只列 docs 之外的补充；列全集以 docs §8 为准）

| 表 | PK | 唯一 / 索引（与 docs 一致） | 本 spec 补丁 |
| --- | --- | --- | --- |
| `mcp_tenant` | `id` | `uk_tenant_code(code,deleted_seq)`、`uk_tenant_name(name_norm,deleted_seq)`、`idx_tenant_status(status)` | `created_by NOT NULL`；含审计列；`deleted_seq` |
| `mcp_user` | `id` | `uk_user_username(tenant_id,username,deleted_seq)`、`uk_user_external(tenant_id,external_provider,external_id,deleted_seq)`、`idx_user_role(tenant_id,role,status)` | `username` 小写存储；`must_change_password` 默认 0；`deleted_seq` |
| `mcp_client_token` | `id` | `uk_token(tenant_id,token_hash,deleted_seq)`、`idx_token_hash(token_hash)`、`idx_token_user(tenant_id,user_id)`、`idx_token_status(tenant_id,status)` | `token_prefix VARCHAR(32)`、`token_hash CHAR(64)`；`expires_at` 可空（NULL=永不过期，接口层 009 控制）；`deleted_seq` |
| `mcp_token_service_scope` | `(tenant_id,token_id,service_id)` | `idx_tss_service(tenant_id,service_id)` | 无 `id`/无 `deleted_seq`/无 `version`；仅 `created_at` |
| `mcp_config` | `id` | `uk_config(scope,tenant_id,config_key)` | `tenant_id BIGINT NOT NULL DEFAULT 0`（全局=0）；含审计列；不软删 |
| `mcp_service` | `id` | `uk_service_name(tenant_id,name_norm,deleted_seq)`、`idx_service_enabled_updated(tenant_id,enabled,updated_at)` | `enabled` 默认 1；`deleted_seq` |
| `mcp_service_auth_param` | `id` | `uk_auth_service_mcpname(tenant_id,service_id,mcp_name,deleted_seq)`、`idx_auth_service(tenant_id,service_id,seq)`、`idx_auth_location(tenant_id,location)` | DB10 列；`deleted_seq` |
| `mcp_tag` | `id` | `uk_tag_name(tenant_id,name_norm,deleted_seq)` | `color VARCHAR(20) NULL`（`#RRGGBB`）；`deleted_seq` |
| `mcp_service_tag` | `(tenant_id,service_id,tag_id)` | `idx_st_tag(tenant_id,tag_id)` | 无 `id`/无软删/无 version；物理删除 |
| `mcp_tool` | `id` | `uk_tool_name(tenant_id,name_norm,deleted_seq)`、`idx_tool_service(tenant_id,service_id,deleted_seq)`、`idx_tool_enabled(tenant_id,enabled,deleted_seq)`、`idx_tool_method(tenant_id,http_method)` | `param_count INT NOT NULL DEFAULT 0`；`deleted_seq` |
| `mcp_import_session` | `id` | `idx_import_service_status(tenant_id,service_id,status)`、`idx_import_expire(expires_at)` | 物理删；`expires_at` NOT NULL（创建+30min）；无 `deleted_seq` |
| `mcp_change_request` | `id` | `uk_request_dedup(tenant_id,dedup_key)`、`idx_request_status(tenant_id,status,created_at)`、`idx_request_requester(tenant_id,requester_user_id,created_at)`、`idx_request_target(tenant_id,target_type,target_id)`、`idx_request_parent(tenant_id,parent_service_id,status)` | `draft_json NOT NULL`；`status` 默认 `PENDING`；不软删 |
| `mcp_user_notification` | `id` | `idx_notif_user(tenant_id,user_id,dismissed_at,created_at)`、`idx_notif_expire(expire_at)` | 扇出式；`expire_at NOT NULL` |
| `mcp_operation_log` | `id` | `idx_log_created(tenant_id,created_at)`、`idx_log_service(tenant_id,service_id,created_at)`、`idx_log_tool(tenant_id,tool_id,created_at)`、`idx_log_target(tenant_id,target_type,target_id,created_at)`、`idx_log_token(tenant_id,token_id,created_at)`、`idx_log_user(tenant_id,user_id,created_at)` | **`detail_json`（DB8）**；无软删/无 version；仅 `created_at` |
| `mcp_artifact` | `id` | `idx_artifact_expire(expires_at)`、`idx_artifact_tool(tenant_id,tool_id,created_at)`、`idx_artifact_token(tenant_id,token_id,created_at)` | `storage_type` 默认/仅 `LOCAL`；`download_count` 默认 0；无软删 |
| `mcp_session`（可选） | `session_id VARCHAR(64)`（可见 ASCII 0x21~0x7E） | `idx_session_expire(expires_at)`、`idx_session_token(tenant_id,token_id)` | 含 `tenant_id/token_id/transport/negotiated_version/client_info_json/created_at/last_seen_at/expires_at`；无软删 |
| `mcp_negotiated_version`（可选） | `token_id` | `idx_negotiated_expire(expires_at)` | **加 `tenant_id`（DB9）**；`protocol_version VARCHAR(20) NOT NULL`；无软删 |

## 迁移与种子

```text
src/main/resources/db/migration/
  mysql/      V1__init_tenant_user.sql  V2__init_service_tool.sql  V3__init_runtime.sql  V4__init_seed.sql
  postgresql/ V1__init_tenant_user.sql  V2__init_service_tool.sql  V3__init_runtime.sql  V4__init_seed.sql
```

- `V4` 种子用**固定 id**（租户 `1`、标签 `1/2/3`），重复执行不重复插入（迁移只跑一次；仍用 SQL 判重/幂等写法，兼容未来物理隔离重跑）。
- 内置标签 `name_norm` = 小写 NFKC 后 `示例/内部/公开`；`created_by` = NULL（系统）。
- 不种 ROOT、不种 `mcp_config`、不种业务数据。
- 所有 DDL 走 `V*` 版本号；**不得**在 `V5` 之前改已发布脚本；后续变更只追加新版本。

## 验证（可二值判定）

- 两库空库升级到 `V4` 成功；`V*.sql` 文件名/数量成对；`information_schema` 比对：表数 17、唯一索引列集合一致、表列一致（排序规则差异除外）。
- 种子断言：默认租户 1 行；3 个标签；非法重复插入被唯一索引拒。
- 唯一性 6 用例：大小写 / 尾空格 / 重音 / 全角 / 软删后重建同名 / 并发同名 → 两库结果一致（配合 002 的软删方案）。
- 禁止项：无物理外键、无 CHECK、无部分索引/生成列、无 `TEXT` 唯一索引、无 `utf8`（非 utf8mb4）。
- 迁移 CI 检查由 012 执行。

## 不做 / 后续

- 物理隔离（`route_mode` 四种只留列）、用户组表、资源/提示词表、上游长连接表；`mcp_config` 用户级作用域；日志分区/归档表；阶段 3 的 `mcp_agent_audit` 与 `token_type` 由 011 的 V5 定义。
