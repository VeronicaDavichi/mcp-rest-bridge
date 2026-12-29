# Derived Requirements: 管理面 REST：工具与工具批量（005-rest-tools）

> Related: [design.md](./design.md) · 父 [001](../001-backend-scope/README.md) · 导入会话见 [013-rest-imports](../013-rest-imports/requirements.md) · 依据：接口稿 §5.6、DB §8.9、MCP 稿 §7、决策 #24/C5/A11。

## 0. 项目文档摘要

> `docs/` 当前为扁平目录；本 spec 采用：

| 文件 | 采用点 |
| --- | --- |
| docs/前后端交互接口设计.md | §5.6 工具 CRUD / 列表 / 导入占位、§5.3 批量约定、§3.1 信封/分页；T1 新增 `POST /tools` 为 docs 缺口定案 |
| docs/数据库设计.md | §8.9 `mcp_tool`、§8.5 服务、§8.6 鉴权参数、C1~C15（软删/版本/审计） |
| docs/MCP-Server对外接口设计.md | §7 MCP 工具/参数语义、`mcpPath`、敏感与调用口径（007 承接） |
| docs/设计决策记录.md | T1 新增工具接口、T7 联合唯一、T8 三态、T9 请求/响应类型、T10 导出 |
| docs/设计基线.md | R10 `PUT`/删除 version、R13 异步显式 tenantId、审计与错误码红线 |

## Derived Requirements

### REQ-T1: 工具创建/编辑/查询（字段级 + `POST /tools`）（P0）

**User Story**: 用户要完整定义工具（请求/响应参数）并保存。

**Acceptance Criteria**:
1. GIVEN `POST /tools`（T1 新增）WHEN `ToolInput` 合法 THEN 返回 `ToolDetail`、`enabled=true`、`version=0`；非法 `name`/`serviceId`/`originPath`/`mcpPath` → `40001`；重名 `40002`；`GET /tools/{id}` 回显派生 `pathParams` 与 `overridable`。
2. GIVEN `PUT /tools/{id}` WHEN 无/错 version → `40901` + `data.current`；`***` 且同 section 有同名 `mcpName` → 保留原值，否则 `40001`；`required=true`+固定值、`nonEmpty` 非 string、动态缺 description、BLOB 非 formData、请求体类型不支持 → `40001`。
3. GIVEN 工具保存 WHEN 动态 `mcpName` 与 `pathParams`/服务级动态鉴权参数冲突 → `40001`；`param_count` 重算；`enabled` 仅可经 `PATCH /tools/{id}/status`（幂等、变更才 version+1）；`DELETE` 软删并带 version。
4. GIVEN 敏感固定值（`sensitive` 默认 true）WHEN 读取 THEN `***`；非敏感固定值/动态值按原样/null；`***` 不可写回不存在的参数（`40001`）。

**Priority**: P0

### REQ-T2: 工具列表、curl 预览、批量导出（P0）

**User Story**: 用户要筛选、看 curl、导出工具。

**Acceptance Criteria**:
1. GIVEN `GET /tools` WHEN `name/httpMethod/serviceId/path/enabled` 筛选 THEN 结果正确、分页 A 形状、项含 `originPath` 与 `mcpPath` 及 `serviceName`。
2. GIVEN `POST /tools/curl-preview` THEN 返回原 `seq` 与 POSIX sh 风格 `curl`；`serviceId` 空/不存在给出对应 warnings；敏感固定值输出 `***`、动态参数用 `<mcpName>` 占位；无副作用/无审计/不落库。
3. GIVEN `POST /tools/batch/export` THEN 返回 OpenAPI 3.1 JSON 文件流（不套信封、`Content-Disposition`），含 `x-mcp-kind:"tool"` 与 `x-mcp-tool` 完整定义；ids/筛选/全部三种来源；无结果 `40001`；`format!=json` `40001`；不含鉴权明文；导出文件可被 013 重新导入。

**Priority**: P0

### REQ-T3: 工具批量删除（P0）

**User Story**: 批量删除要部分成功且可重试。

**Acceptance Criteria**:
1. GIVEN `batch/delete` WHEN `items` 含合法项与版本失配/不存在项 THEN 合法项软删、失配项 `40901`+`currentVersion`、不存在项 `40401`、整体 `20001`；空/超 200 → `40001`。
2. GIVEN 批量审计 WHEN 成功 THEN 1 条 `TOOL_BATCH_DELETE` 汇总，`detail_json` 不含参数值。

**Priority**: P0

## Success Criteria

- [x] REQ-T1~REQ-T3 通过；9 个接口（含新增 `POST /tools`）双库集成测试全绿
- [x] `30→31` 核心接口 / `62→63` 总数口径已回写 001；接口稿等 `docs/` 同步保留在 001 backlog（本轮不改 docs）
- [x] 导出可被 013 导入往返（`ImportRoundTripIntegrationTest`）；`./harness/verify-spec.sh` exit 0
