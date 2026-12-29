# Derived Requirements: 管理面 REST：导入会话（013-rest-imports）

> Related: [design.md](./design.md) · 父 [001](../001-backend-scope/README.md) · 依赖 [005-rest-tools](../005-rest-tools/requirements.md) · 依据：接口稿 §5.4/§6.1、DB §8.10、C5/A6/A20。

## 0. 项目文档摘要

> `docs/` 当前为扁平目录；本 spec 采用：

| 文件 | 采用点 |
| --- | --- |
| docs/前后端交互接口设计.md | §5.4 导入会话、§6.1 四步↔三接口、§3.1 信封/错误、A6 上传限制、A20 TTL 30 分钟 |
| docs/数据库设计.md | §8.10 `mcp_import_session`、§8.9 `mcp_tool`、§15 清理、C1~C15 |
| docs/MCP-Server对外接口设计.md | §7 工具参数语义（导入落为 005 ToolInput 后由 007 运行时消费） |
| docs/设计决策记录.md | C5 导入格式/版本解耦、A6/A20、A23 存储范围 |
| docs/设计基线.md | 错误码、审计、文件上传与租户隔离红线 |

## Derived Requirements

### REQ-I1: 上传解析与候选（P0）

**User Story**: 用户上传 OpenAPI/Swagger，拿到可检查的候选接口清单。

**Acceptance Criteria**:
1. GIVEN 上传 `.json/.yaml/.yml` ≤10MB WHEN 解析 THEN 按内容探测支持 Swagger 2.0 / OpenAPI 3.0 / 3.1（扩展名与版本解耦）；不能识别/解析失败 → `40001`；服务不存在/跨租户 → `40401`。
2. GIVEN 解析成功 THEN 返回 `{importId,serviceId,fileName,fileSize,itemTotal,warningCount,expiresAt,fileSha256,duplicateFile,candidates}`；候选含 `candidateId/name/httpMethod/originPath/mcpPath/hasRequestBody/hasResponseBody/conflict/duplicatePathMethod/mcpType:"TOOL"`；7 方法提取、名称清洗/去重/`candidateId`、参数/响应提取按 I4/I5；`conflict` 检查同租户工具名、`duplicatePathMethod` 仅提示。
3. GIVEN 上传 THEN 临时文件解析后即删；`mcp_import_session` 落库 `PARSED`、`expires_at=now+30min`、`parsed_json`、`file_sha256`；`duplicateFile` 判定；TTL 30 分钟；审计 `IMPORT_UPLOAD`（只计数）。

**Priority**: P0

### REQ-I2: commit 变更集与幂等（P0）

**User Story**: 用户确认后只提交变更，重复提交不重复建工具。

**Acceptance Criteria**:
1. GIVEN commit WHEN 只传 `{deselected?,overrides?}` THEN 未提及沿用解析；未知 `candidateId`/`mcpType≠TOOL`/非法 name/mcpPath → `40001`；最终 `ToolInput` 走 005 校验器（失败 `40001` 进 `failedItems`）。
2. GIVEN 名称冲突 THEN 同服务 → 覆盖（保留原 `enabled`、`version+1`、`overwritten++`）；他服务 → 失败 `40002` 不改挂；不存在 → 新建 `enabled=true`；返回 `{importId,status,total,imported,overwritten,failed,failedItems,committedAt}`，`imported` 含 `overwritten`。
3. GIVEN 同一 `importId` 重复/并发 commit THEN 只落库一次（CAS `PARSED→COMMITTED` 闸门）；后到者返回 `commitResult` 重放；`CANCELLED/EXPIRED`/过期 → `40003`；不存在/非本服务 → `40401`；事务回滚可重试；审计 `IMPORT_COMMIT` + 工具 `TOOL_CREATE/UPDATE`，无敏感内容。

**Priority**: P0

### REQ-I3: 放弃导入（P0）

**User Story**: 关闭页面能释放会话；已提交的不能被放弃。

**Acceptance Criteria**:
1. GIVEN `DELETE` WHEN `PARSED` THEN `status='CANCELLED'`；已 `CANCELLED`/`EXPIRED` → 幂等 `20000`；`COMMITTED` → `40003`；不存在/非本服务 → `40401`；返回 null。
2. GIVEN 会话过期 THEN 002 清理任务删行；不残留临时文件；导出→导入往返可将 005 导出的 `x-mcp-tool` 还原。

**Priority**: P0

## Success Criteria

- [x] REQ-I1~REQ-I3 通过；3 接口字段契约与 design.md 一致
- [x] 3 版本 × 2 格式、commit 幂等/并发、覆盖/失败统计、导出↔导入往返、双库全绿；`./harness/verify-spec.sh` exit 0
