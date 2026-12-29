# Design: 管理面 REST：导入会话（上传/commit/放弃，字段级）

> 父 [001](../001-backend-scope/README.md) · 依赖 [003](../003-database-schema/README.md)、[005-rest-tools](../005-rest-tools/README.md)（ToolInput 校验/工具写入）· 依据接口稿 §5.4/§6.1、DB §8.10、决策 C5/A6/A20、MCP 稿 §7。

## 目标与范围

**3 个接口**字段级契约：`POST /services/{serviceId}/imports`、`POST .../imports/{importId}/commit`、`DELETE .../imports/{importId}`；把 OpenAPI/Swagger 解析为候选（步骤② 纯前端）、commit 只收变更集；会话 TTL 30 分钟、commit 幂等、不重复建工具。解析结果最终落为 005 的 `ToolInput`（同一校验器/写入器）。

## 决策（I1~I10）

| # | 决策 |
| --- | --- |
| I1 | 上传为 `multipart/form-data`，字段名 **`file`**；扩展名 `.json/.yaml/.yml`；大小 ≤ 生效 `import.max_file_mb`（010，默认 10MB）；超限/扩展名错 → `40001`（超限文案「文件超过 10MB」）。服务不存在/跨租户 → `40401`（先于解析）。 |
| I2 | **内容探测**：解析 JSON（Jackson）或 YAML（SnakeYAML `SafeConstructor`）成 `Map`；顶层 `swagger:"2.0"` → 2.0；`openapi:"3.0.x"/"3.1.x"` → 3.0/3.1；否则 `40001`「无法识别为 OpenAPI 3.x / Swagger 2.0」。扩展名仅提示；JSON/YAML 都可承载任一版本；不引 swagger-parser。 |
| I3 | 原始文件写 `<MCP_STORAGE_LOCAL_ROOT>/imports/{tenantId}/{importId}/{fileName}`，**解析成功后立刻删除**（只留 `parsed_json`）；`file_path` 记录原路径；`file_sha256`=原文 SHA-256；`file_size`=字节数；`fileName` 原样（≤255、去路径）。解析失败不建会话、不残留文件。 |
| I4 | 仅提取 7 种方法 `GET/POST/PUT/DELETE/PATCH/HEAD/OPTIONS`（trace 等跳过并进 `warnings`）；`candidateId = sha256(httpMethod + "\n" + originPath).hex[0:16]`；`name` = `operationId` 清洗（非 `[A-Za-z0-9_.-]`→`_`、去首尾 `_`、截断 128；空 → `tool_<candidateId>`；候选内重名追加 `_2`、`_3`）；`mcpType` 恒 `TOOL`；`conflict.type=NAME`（同租户未删工具 `name_norm`，附 `existingToolId`）；`duplicatePathMethod`（同服务未删工具 method + `mcpPath`）仅提示、不阻断；`hasRequestBody`=requestBody.type≠none；`hasResponseBody`=存在 responses 内容；`mcpPath` 初值 = `originPath`。 |
| I5 | 参数提取：`parameters[]` 的 `in=path/query/header/cookie`：path 不入 `request`（T3 派生）；query/header/cookie → Param（`originName=name`，`mcpName` 清洗去重，`type` 映射 `string→string`、`array→string[]`、`integer/number→number`、`boolean→boolean`、`object→object`、其他→`string`，`required` 按 OpenAPI（path 恒 true），`value=null`、`nonEmpty=false`、`sensitive` 缺省 true、`description` 取 description）。`requestBody`：`application/json`→`json`；`application/x-www-form-urlencoded`/`multipart/form-data`→`formData`；`schema.properties`+`required` → params；`format:binary` → `BLOB_BASE64`；`example` 取 schema/example 的 JSON 串（无则 null）。响应：2xx 第一个 → `success`；4xx/5xx → `failure`（可空）；content-type 映射 `application/json→json`、`text/html→html`、`application/xml|text/xml→xml`、`text/plain→plainText`、其他→`blob`；无内容 → `json`；example 缺省 null；blob 的 `mode` 缺省 base64（005 校验器再验）。 |
| I6 | 落库：`mcp_import_session`（`status='PARSED'`、`expires_at=now+30min`、`file_name/file_size/file_sha256/file_path`、`parsed_json={fileFormat:"json"|"yaml", specVersion:"2.0"|"3.0"|"3.1", candidates, warnings, commitResult:null}`、`item_total`、`warning_count`）；返回 `{importId,serviceId,fileName,fileSize,itemTotal,warningCount,expiresAt,fileSha256,duplicateFile,candidates}`；`duplicateFile`=同租户+服务+sha256 已有 `COMMITTED` 会话；`candidates[]={candidateId,name,summary?,httpMethod,originPath,mcpPath,hasRequestBody,hasResponseBody,conflict,duplicatePathMethod,mcpType}`。审计 `IMPORT_UPLOAD`（仅计数）。 |
| I7 | commit 只收**变更集**：`{deselected?:string[], overrides?:[{candidateId,name?,mcpPath?,mcpType?}]}`（空 body 合法=全部按解析值）；未知 candidateId、`mcpType≠TOOL`、非法 name/mcpPath → `40001`；会话不存在/非本服务 → `40401`；`COMMITTED` → 返回 `parsed_json.commitResult`（**幂等重放**）；`CANCELLED`/`EXPIRED`/已过期 → `40003`。 |
| I8 | commit 原子/并发：单事务；先 `UPDATE mcp_import_session SET status='COMMITTED', committed_at=:now WHERE id=? AND status='PARSED'`（0 行 → 重读；已 COMMITTED 重放；否则 `40003`/`40401`）；逐候选：`finalName=override.name ?? candidate.name`；`name_norm` 查未删工具：不存在 → 新建（`enabled=true,version=0`，`TOOL_CREATE`）；**同服务** → 覆盖（保留原 `enabled`、`version+1`、`TOOL_UPDATE`，`overwritten++`）；**他服务** → 失败 `40002`（不改挂）；非法/校验失败 → 失败项；最终 `ToolInput` 用 005 同一校验器（失败 `40001`）；`param_count` 重算。写审计 `IMPORT_COMMIT`（汇总），`parsed_json.commitResult` 存结果；回滚则状态不变可重试。 |
| I9 | 返回：`{importId,status:"COMMITTED",total,imported,overwritten,failed,failedItems:[{candidateId,name,code,message}],committedAt}`；`total`=未被 deselected 的候选数；`imported`=成功总数（**含 overwritten**）；`overwritten`=覆盖子计数；`failed`=失败数（`failedItems` 长度）。 |
| I10 | `DELETE`：会话不存在/非本服务 → `40401`；`COMMITTED` → `40003`；`PARSED` → `status='CANCELLED'`；已 `CANCELLED`/`EXPIRED` → 幂等 `20000`；`data=null`；过期由 002 清理任务删行。失败项不阻断其他项（失败不写库），整体事务不因单项失败回滚成功项（成功项保留，失败项在结果中）。 |

## Schema / 依赖

- 会话表列见 003（`mcp_import_session`，无软删）；`parsed_json` 存候选与 `commitResult`；`item_total`/`warning_count` 冗余。
- 复用 005 的 `ToolInput` 校验器与工具写入器（含 `enabled` 保留、版本、审计、`mcpName` 联合唯一）；导入创建的审计动作按 005 的 `TOOL_CREATE/TOOL_UPDATE` + 本 spec 的 `IMPORT_UPLOAD/COMMIT`。
- 导出（005）→ 导入（本 spec）往返：`x-mcp-tool` 完整定义可还原 `name/description/httpMethod/originPath/mcpPath/request/response`。

## 实现口径

- 上传响应只暴露 I6 字段；`parsed_json` 额外存内部 `definitions{candidateId: ToolInput}` 供 commit 直接复用 005 校验器/写入器，不对外返回。
- `warnings` 为字符串数组（如跳过不支持的 HTTP 方法），只出现在 `warningCount` 与 `parsed_json`。
- 上传临时文件写 `MCP_STORAGE_LOCAL_ROOT/imports/{tenantId}/{importId}/{safeName}`，解析结束（成功或失败）即删；`file_path` 仍记录该路径；解析失败不建会话。
- 存在 `x-mcp-tool` 时优先从它还原 ToolInput（`mcpPath` 取真实值，不取导出合成路径）；其中固定 `***` 导入为动态参数（description 缺失时补「导入时已脱敏的固定值参数」），不还原密文。
- 往返验证以**同服务覆盖**为准：导出工具名在同租户已存在，按 I8 覆盖；他服务同名仍按 40002 失败。

## 错误 / 审计 / 验收

- 错误：`40001`（扩展名/大小/解析/版本/字段/override）；`40002`（导入撞他服务工具名）；`40401`（服务/会话不存在或跨租户）；`40003`（会话不可提交/不可放弃）；`40901` 由 005 写入器产生（并发版本）；`20001` 不使用（commit 用 `failedItems`）。
- 审计：`IMPORT_UPLOAD`（计数）、`IMPORT_COMMIT`（total/imported/overwritten/failed）、工具 `TOOL_CREATE/UPDATE`；`detail_json` 不含文件内容/参数值/凭据。
- 验收：上传 3 版本 × 2 格式（Swagger 2.0/OpenAPI 3.0/3.1 × JSON/YAML）；扩展名与内容解耦（`.yaml` 载 OpenAPI 3.1 也接受）；不支持版本 `40001` 回显探测版本；>10MB/错误扩展名；候选字段/派生名称/冲突/`duplicatePathMethod`；临时文件删除；TTL 30 分钟；commit 只收变更集（deselected/overrides）；同服务覆盖保留 enabled/他服务失败/新建；重复与并发 commit 只落一次（幂等重放）；`CANCELLED/EXPIRED` 40003；`DELETE` 状态机；导出↔导入往返；两库一致。

## 不做 / 后续

- 步骤② 改名/改路径/反选/解除的实时校验（纯前端；commit 服务端最终判定）；`x-mcp-kind:"resource"` 导入（resources 本期不实现；仅 `TOOL`）；OpenAPI 之外的格式（Postman/gRPC）；文件持久化（解析后即删）；导入历史查询接口；异步导出。
