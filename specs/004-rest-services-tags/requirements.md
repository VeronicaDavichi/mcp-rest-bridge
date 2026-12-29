# Derived Requirements: 管理面 REST：首页、服务、服务批量、标签（004-rest-services-tags）

> Related: [design.md](./design.md) · 父 [001](../001-backend-scope/README.md) · 依据：接口稿 §3.1/§5.1/§5.2/§5.3/§5.5；DB 稿 §8.5~§8.8；决策记录 §6.7。

## 0. 项目文档摘要

> `docs/` 当前为扁平目录；本 spec 采用：

| 文件 | 采用点 |
| --- | --- |
| docs/前后端交互接口设计.md | §3.1 信封/错误/分页、§5.1 首页、§5.2 服务、§5.3 服务批量、§5.5 标签、§6 约束 |
| docs/数据库设计.md | §8.5 服务、§8.6 鉴权参数、§8.7 标签、§8.8 服务标签、§8.14 操作日志、C1~C15 |
| docs/设计决策记录.md | §6.7 字段校验口径、A16 流量指标、A17 级联删除、A19 测试路径 |
| docs/设计基线.md | R10/R13 等红线、错误码与审计口径 |
| stack-decision.md | Boot 4.1.1 / JDK 25 / MyBatis-Plus 3.5.17 / MySQL 8.0.36 / PG 16 |

## Derived Requirements

### REQ-S1: 首页概览与流量（P0）

**User Story**: 首页用户要看服务/工具计数与调用趋势。

**Acceptance Criteria**:
1. GIVEN 存在未软删服务/工具 WHEN `GET /dashboard/overview` THEN `{services,tools,resources:0,prompts:0}`，计数不受 enabled 影响。
2. GIVEN `GET /dashboard/traffic` WHEN 默认参数 THEN 返回近 7 天按天桶；GIVEN 超范围/hour>7d/day>90d THEN `40001`；返回 `points[{bucketStart,calls,failures,avgDurationMs}]` 且空桶补 0（来源 `mcp_operation_log` 的 `TOOLS_CALL`）。

**Priority**: P0

### REQ-S2: 服务 CRUD 与鉴权参数（字段级）（P0）

**User Story**: 用户要完整配置一个被代理服务及其鉴权映射。

**Acceptance Criteria**:
1. GIVEN `POST /services` WHEN 任一字段非法 THEN `40001`（`data.errors[]` 列全）；重名 `40002`；合法 THEN 返回 `ServiceDetail`（`version=0`）；`shortName` 半角单位 >8 或 `urlPrefix` 非 http(s)/带 query/fragment → `40001`。
2. GIVEN 三个列表筛选 WHEN `keyword/tagIds/enabled` THEN `keyword` 匹配 name_norm 或 description、`tagIds` 任一命中；分页 A 形状；`GET /services/options` 返回轻量下拉且无鉴权信息。
3. GIVEN `PUT`/`DELETE` WHEN 缺或错 `version` THEN `40901` + `data.current`；PUT 整份替换、authParams 整表替换（`***`+id 保留原值、未知 id `40001`）；URL 改动不回写工具。
4. GIVEN `PATCH /services/{id}/status` THEN 幂等 set、变更才 version+1、返回 `{id,enabled,version}`；GIVEN `DELETE` THEN 同事务级联软删工具/鉴权参数、物理删关联；GIVEN `test-connection` THEN 按 design 的 GET 外发/5s/不跟随重定向/失败也 `20000`。
5. GIVEN 敏感固定值 WHEN 读取 THEN `***`；动态 `value=null`、固定 `''` 与 `null` 不混淆；`mcpName` 重复/relation 不一致/动态缺 description → `40001`。

**Priority**: P0

### REQ-S3: 服务批量操作（P0）

**User Story**: 批量启停/删除/打标签要能部分成功并可重试。

**Acceptance Criteria**:
1. GIVEN 批量 enable/disable WHEN 含不存在 id THEN 该项 `40401`、其余成功、整体 `20001`、`data={successIds,failed}`；同值不写不涨 version。
2. GIVEN `batch/delete` WHEN `items[{id,version}]` 中某项版本失配 THEN 该项 `40901`+`currentVersion`、其余照常；成功项按单删级联；`ids` 空/超 200 → `40001`。
3. GIVEN `batch/tags` WHEN `mode=add|remove` THEN 关联增删幂等、受影响服务 version+1；`tagIds` 含不存在标签或 mode 非法 → 整请求 `40001`。

**Priority**: P0

### REQ-S4: 标签（含统一改名合并）（P0）

**User Story**: 标签改名要显式合并、可回滚、影响可告知。

**Acceptance Criteria**:
1. GIVEN `GET /tags` THEN 按 `name_norm ASC`、含 `version/serviceCount`；`POST/PUT` 重名 `40002`；`PUT/DELETE` 缺/错 version → `40901`+current；`DELETE` 解绑关联并 bump 关联服务版本。
2. GIVEN `POST /tags/rename` WHEN 新名已存在/不存在、tagIds 空/非空 THEN 按 design 算法合并或新建，返回 `{tag,created,mergedTagIds,affectedServiceCount}`；被并入标签软删；名称冲突 `40002` 整体回滚。
3. GIVEN 合并 WHEN 检查 THEN 无重复 service_tag、受影响服务 `version` 均 +1、审计 `TAG_RENAME` 一条（不含旧名）。

**Priority**: P0

## Success Criteria

- [x] REQ-S1~REQ-S4 全部 AC 通过（MySQL 8.0.36 / PG 16 双库集成测试）
- [x] 19 个接口字段契约与 design.md 逐字段一致；错误码 40001/40002/40401/40901/20001 均有反例测试
- [x] `./harness/verify-spec.sh` exit 0
