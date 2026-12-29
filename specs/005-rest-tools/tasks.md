# Tasks: 管理面 REST：工具与工具批量（005-rest-tools）

> Related: [requirements.md](./requirements.md) · [design.md](./design.md) · 父 [001](../001-backend-scope/README.md) · 导入会话见 [013](../013-rest-imports/README.md)

## Implementation Strategy

- 先 DTO/Param 校验与派生物（T3/T7/T8/T9）→ 工具 CRUD（含新增 `POST /tools`）→ curl/导出 → 批量；导入由 013 承接。
- 所有写入走 004 的 `version`/审计/批量约定；`mcpName` 联合唯一需同步改 004 的服务鉴权参数保存校验。
- 验证：Testcontainers 双库 + WireMock 不涉及；导出文件交给 013 的导入测试往返。

## Phase T1: 工具领域与校验

- [x] **T-T1** `ToolInput/Param/RequestInput/ResponseInput` DTO + 校验器（T3~T9；含 `sensitive`、`blobConfig`、`***` 保留）
  - Test: 每条规则至少 1 个 `40001` 用例；`***` 保留；`overridable` 派生
  - Refs: REQ-T1
- [x] **T-T2** 工具 CRUD：`POST /tools`（新增）、`GET /tools/{id}`、`PUT`、`PATCH status`、`DELETE`、列表筛选
  - Test: 字段回显/派生 pathParams；version `40901`+current；重名 `40002`；审计
  - Refs: REQ-T1, REQ-T2
- [x] **T-T3** 服务鉴权参数与工具参数 `mcpName` 联合唯一校验（改 004 保存路径 + 测试）
  - Test: 冲突 → `40001`；两处保存都拦截
  - Refs: REQ-T1

## Phase T2: curl / 导出 / 批量

- [x] **T-T4** `POST /tools/curl-preview`（seq、POSIX 转义、固定/动态参数、敏感掩码、告警）
  - Test: 每种 method；空/缺失 service 告警；`***`/占位；seq 回带；无副作用
  - Refs: REQ-T2
- [x] **T-T5** `POST /tools/batch/export`（OpenAPI 3.1 + `x-mcp-kind` + `x-mcp-tool`；文件流）
  - Test: ids/filters/all；冲突合成路径；Content-Disposition；无结果 `40001`；与 013 往返
  - Refs: REQ-T2
  - 往返：`ImportRoundTripIntegrationTest`（005 导出 → 013 同服务覆盖导入）已在 MySQL/PG 通过。
- [x] **T-T6** `POST /tools/batch/delete`（逐项事务、20001、汇总审计）
  - Test: 部分成功/版本失配/不存在；空/超 200
  - Refs: REQ-T3

## Verification Checklist

- [x] 9 个接口完成；`POST /tools` 与 `30→31/62→63` 口径已写入 001；`docs/` 同步仍留在 001 backlog（本轮不改 docs）
- [x] REQ-T1~REQ-T3 通过；`./harness/verify-spec.sh` exit 0
