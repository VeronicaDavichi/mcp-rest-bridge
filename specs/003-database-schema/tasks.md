# Tasks: 数据库 Schema 与 Flyway 迁移（003-database-schema）

> Related: [requirements.md](./requirements.md) · [design.md](./design.md) · 父 [001](../001-backend-scope/README.md)

## Implementation Strategy

- 按 `V1→V4` 分文件写两套 DDL；每个版本一次提交；先写 MySQL，再写 PG，逐表对齐。
- 不使用任何 JPA/实体生成；DDL 手写、与 docs §8 逐列核对。
- 验证：Testcontainers 双库 + `information_schema` 差分脚本（012 接入 CI）。

## Phase DB1: V1（租户 / 用户 / 配置）

- [x] **T-DB1** 写 `mysql/V1__init_tenant_user.sql` 与 `postgresql/V1__init_tenant_user.sql`
  - Test: 空库 V1 成功；表 `mcp_tenant/mcp_user/mcp_config` 存在；唯一索引齐全
  - Refs: REQ-DB1, REQ-DB2

## Phase DB2: V2（服务 / 标签 / 工具 / 导入会话）

- [x] **T-DB2** 写两库 `V2__init_service_tool.sql`
  - Test: `mcp_service/auth_param/tag/service_tag/tool/import_session` 建表；索引按 design 逐表表
  - Refs: REQ-DB1, REQ-DB2

## Phase DB3: V3（运行时表）

- [x] **T-DB3** 写两库 `V3__init_runtime.sql`（含 `detail_json`、`tenant_id` 补列）
  - Test: 13 张运行时/阶段表按 docs 建表；`mcp_operation_log.detail_json` 存在；`mcp_negotiated_version.tenant_id` 存在
  - Refs: REQ-DB1, REQ-DB3

## Phase DB4: V4 种子

- [x] **T-DB4** 写两库 `V4__init_seed.sql`（默认租户 + 3 标签，幂等；不种 ROOT）
  - Test: 种子行断言；重复执行不重复；`created_by` 为 NULL
  - Refs: REQ-DB3

## Phase DB5: 双库校验

- [x] **T-DB5** 双库结构比对脚本/测试：表数、列、唯一索引列集合
  - Test: 两库均通过；差异为 0
  - Refs: REQ-DB1
- [x] **T-DB6** 名称唯一 6 用例 + 软删重建 + 跨租户唯一性集成测试
  - Test: MySQL 8.0.36 与 PG 16 结果逐条一致
  - Refs: REQ-DB2
- [x] **T-DB7** 禁止项检查（外键/CHECK/部分索引/生成列/`TEXT` 唯一/`utf8`）
  - Test: 双库 DDL grep 命中 0；结果接入 012 的 CI 卡口
  - Refs: REQ-DB4

## Verification Checklist

- [x] 所有 tasks 完成；REQ-DB1~REQ-DB4 通过
- [x] 两库空库 → V4 全绿；`./harness/verify-spec.sh` exit 0
- [x] 无已发布脚本被修改；无 docs 未列的隐藏表
