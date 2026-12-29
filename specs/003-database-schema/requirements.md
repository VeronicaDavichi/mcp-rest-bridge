# Derived Requirements: 数据库 Schema 与 Flyway 迁移（003-database-schema）

> Related: [design.md](./design.md) · 父 [001](../001-backend-scope/README.md) · 依据：数据库稿 §7~§15；兼容性稿 §5/§8；设计决策记录 B6/B7/B8。

## 0. 项目文档摘要

> `docs/` 当前为扁平目录（无子目录）；本 spec 采用：

| 文件 | 采用点 |
| --- | --- |
| docs/数据库设计.md | §6 通用约定、§7 表清单、§8 17 表列/索引、§13 迁移组织、§15 清理、§17 验收 |
| docs/数据库兼容性评估.md | §3 兼容矩阵、§5 路线 B、§6 名称/软删/时区/严格模式、§8 禁止清单 |
| docs/设计基线.md | 红线 R9~R15、DoR、U1~U4 |
| docs/设计决策记录.md | B6/B7/B8 等数据一致性决策 |
| stack-decision.md | MySQL 8.0.30+ / PostgreSQL 13+ / Flyway / Boot 4 / JDK 25 |

## Derived Requirements

### REQ-DB1: 双库同构 DDL（P0）

**User Story**: 运维/开发者要在 MySQL 与 PostgreSQL 上得到同一套语义。

**Acceptance Criteria**:
1. GIVEN 空库（MySQL 8.0.30+ / PG 13+）WHEN Flyway 运行 THEN `V1~V4` 成功；两库 `V*.sql` 文件成对、表数 17。
2. GIVEN 任一文本列 WHEN 检查 THEN MySQL 为 `utf8mb4_0900_bin`、PG 为 `COLLATE "C"`；时间/布尔/JSON 按 DB2~DB4 映射。
3. GIVEN `information_schema` 比对 THEN 表列集合、唯一索引列集合两库一致；`utf8mb4` 建表（非 `utf8`）。

**Priority**: P0

### REQ-DB2: 约束、索引与软删唯一（P0）

**User Story**: 名称唯一、软删重建、租户隔离在持久层有确定行为。

**Acceptance Criteria**:
1. GIVEN 唯一索引清单 WHEN 检查 THEN 全部含 `tenant_id`（`mcp_tenant` 自身除外）且含 `deleted_seq`（软删表）；`mcp_client_token` **无** `token_hash` 全局唯一索引。
2. GIVEN 名称唯一 6 用例（大小写/尾空格/重音/全角/软删后重建/并发）WHEN 两库执行 THEN 结果逐条一致。
3. GIVEN 任一表 WHEN 检查 THEN 无物理外键、无 CHECK、无部分索引/生成列、无 `TEXT` 唯一索引；索引名与 docs §8 一致。

**Priority**: P0

### REQ-DB3: 种子与补列（P0）

**User Story**: 默认租户和内置标签开箱可用；A4 引用的审计列有承载。

**Acceptance Criteria**:
1. GIVEN `V4` 后 WHEN 查询 THEN 存在 `mcp_tenant(id=1, code='default', status='ACTIVE')` 与 3 个内置标签；不种 ROOT、不种 `mcp_config`。
2. GIVEN `mcp_operation_log` WHEN 检查 THEN 含 `detail_json`（JSON/JSONB NULL），`mcp_negotiated_version` 含 `tenant_id`。
3. GIVEN 种子脚本 WHEN 重复执行 THEN 不产生重复行（幂等）。

**Priority**: P0

### REQ-DB4: 迁移组织与校验（P0）

**User Story**: 迁移可审计、可回归。

**Acceptance Criteria**:
1. GIVEN `db/migration/{mysql,postgresql}` WHEN 检查 THEN `V1~V4` 文件名与版本号成对，语义对应。
2. GIVEN CI WHEN 检查 THEN 成对性/禁止项（外键、`CHECK`、部分索引、`AUTO_INCREMENT`、`serial`、`TEXT` 唯一）命中 0。
3. GIVEN 已发布脚本 WHEN 变更 THEN 只追加新版本（`V5+`），不改 `V1~V4`。

**Priority**: P0

## Success Criteria

- [x] REQ-DB1~REQ-DB4 通过；两库 Testcontainers 迁移/比对全绿
- [x] `./harness/verify-spec.sh` exit 0
