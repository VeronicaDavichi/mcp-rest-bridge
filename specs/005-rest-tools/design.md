# Design: 管理面 REST：工具与工具批量（005-rest-tools）

> 父 [001](../001-backend-scope/README.md) · 依赖 [002](../002-backend-foundation/README.md)、[003](../003-database-schema/README.md)、[004](../004-rest-services-tags/README.md) · 导入会话已拆到 [013-rest-imports](../013-rest-imports/README.md) · 依据接口稿 §5.6、DB §8.9、MCP 稿 §7、决策 #24/C5/A11。

## 目标与范围

**9 个接口**字段级契约：工具 7（`GET /tools`、**新增 `POST /tools`**、`GET /{id}`、`PUT /{id}`、`PATCH status`、`DELETE /{id}`、`curl-preview`）+ 工具批量 2（delete/export）。**T1 是 docs 缺口**：接口树没有创建工具接口，但决策 #24 要求「新增接口→跳转新建工具」→ 本 spec 补 `POST /api/v1/tools`，核心接口 **30→31**、总数 **62→63**（导入见 013）。

## 决策（T1~T10）

| # | 决策 |
| --- | --- |
| T1 | **新增 `POST /api/v1/tools`**（`ToolInput` → `ToolDetail`，`enabled=true`、`version=0`）；无此接口「新增工具」无法落地。 |
| T2 | `enabled` 不出现于 `POST/PUT`：创建默认 `true`；PUT 保持原值；开关只走 `PATCH /tools/{id}/status`。 |
| T3 | `originPath` 的 `{name}` 占位符唯一、`^[A-Za-z_][A-Za-z0-9_]*$`；`pathParams` **只读派生**（`originName=mcpName=name,type=string,required=true,nonEmpty=true,value=null,overridable=true,description=null`）；提交的 `request.pathParams` 忽略并重算。 |
| T4 | `mcpPath` 缺省=`originPath`；`/` 开头、无 query/fragment、占位符集合与 `originPath` 相同。**A7/A9 定案**：不实现任何自动改写规则；上游 URL=`urlPrefix`+替换占位符后的 `mcpPath`。 |
| T5 | 服务 `urlPrefix` 改动只影响调用时拼接，不回写工具。 |
| T6 | 工具名 `^[A-Za-z0-9_\-.]+$`、1..128，`name_norm=lower(name)`，**租户内唯一**（`uk_tool_name`）→ 重名 `40002`。 |
| T7 | `mcpName`：1..64、`^[A-Za-z_][A-Za-z0-9_]*$`；**同一工具的动态参数**（派生 pathParams、headers/cookies/query/body、所属服务动态鉴权参数）联合唯一 → `40001`；保存服务鉴权参数时与所属服务全部工具对称校验（004 补充规则）。 |
| T8 | `value` 三态：`null` 动态 / `''` 固定空串 / 非空固定值；PUT 时 `***` 仅当同 section 存在同名 `mcpName` → 保留原值，否则 `40001`；`required=true` 且 `value!=null` → `40001`；`nonEmpty=true` 仅 `string`/`string[]`；动态参数 `description` 必填。 |
| T9 | 请求体 `none\|formData\|json`；`xml/html/plainText/blob` → `40001`；`BLOB_URL/BLOB_BASE64` 仅 formData 文件字段，附可选 `blobConfig`（默认 `submitAs=multipart, fieldName=originName, fileName=upload.bin, contentType=octet-stream`）；`submitAs=octet-stream` 仅 formData 且仅 1 个 blob 参数，否则 `40001`。响应类型 `json\|xml\|html\|plainText\|blob`；`blob` 可带 `mode:"base64"\|"uri"`（默认 base64），仅 blob 允许。 |
| T10 | 导出：**同步**、仅 `format=json`、OpenAPI 3.1 + `x-mcp-kind:"tool"` + `x-mcp-tool` 完整定义（往返不丢）；同 `mcpPath+method` 冲突时后者用合成路径 `<mcpPath>/__mcp_tool__/<name>`，真值在 `x-mcp-tool.mcpPath`。 |

## 工具输入（`ToolInput`，POST/PUT）

| 字段 | 类型 | 必填 | 校验 / 默认 |
| --- | --- | --- | --- |
| `name` | string | 是 | 1..128，`^[A-Za-z0-9_\-.]+$`；租户内唯一（`40002`「工具名已存在」） |
| `description` | string? | 否 | ≤1000；默认 null |
| `httpMethod` | enum | 是 | `GET/POST/PUT/DELETE/PATCH/HEAD/OPTIONS`（大写，非法 `40001`） |
| `serviceId` | string | 是 | 未软删服务；不存在 `40001`（field `serviceId`） |
| `originPath` | string | 是 | 1..1000；`/` 开头；无 `?`/`#`；`{name}` 合法唯一（T3） |
| `mcpPath` | string? | 否 | 默认=`originPath`；T4 校验 |
| `request` | RequestInput | 是 | 见下 |
| `response` | ResponseInput | 是 | 见下 |
| `version` | int | PUT 必填 | 失配 `40901` + `data.current`（完整 `ToolDetail`）；POST 传 → `40001` |

`RequestInput`：`{headers:[Param], cookies:[Param], queryParams:[Param], requestBody:{type:"none"|"formData"|"json", params:[Param], example?:string}}`（数组默认 `[]`；`requestBody` 必填，`type=none` 时 params 必须空）；`pathParams` 不接受（T3）。

`Param`：`{originName, mcpName, type, required?, nonEmpty?, value?, description?, sensitive?, blobConfig?}`

| 字段 | 规则 |
| --- | --- |
| `originName` | 1..100；trim 非空；同一数组内唯一；`requestBody.params` 为 JSON 顶层字段名 |
| `mcpName` | T7；同数组必唯一（全局联合 T7） |
| `type` | `string\|string[]\|number\|boolean\|object\|BLOB_URL\|BLOB_BASE64`；`object` 仅 json body；`BLOB_*` 仅 formData |
| `required` / `nonEmpty` | 默认 false；T8 约束；`required` 仅动态时可为 true |
| `value` | ≤1000；T8 三态/`***`；动态时 `description` 1..500 必填 |
| `description` | ≤500；动态必填 |
| `sensitive` | boolean，默认 `true`；仅固定值（`value!=null`）读回时生效：true→`***`、false→明文；写回 `***` 保留原值 |
| `blobConfig` | 仅 `BLOB_*`：`{submitAs?:"multipart"\|"octet-stream",fieldName?,fileName?,contentType?}`；缺省见 T9 |

`ResponseInput`：`{success:{type:"json"|"xml"|"html"|"plainText"|"blob", example?:string, mode?:"base64"|"uri"}, failure:{type:..., example?:string, mode?:"base64"|"uri"}|null}`；`example` 为 json 时必须可解析；`failure=null` 表示仅成功态；`mode` 仅 `type=blob` 允许，缺省 `base64`（007 定义语义）。

派生：`param_count` = pathParams + headers + cookies + queryParams + requestBody.params；保存时重算。

## 工具接口

| 方法/路径 | 请求 | 响应 / 行为 |
| --- | --- | --- |
| `GET /tools` | `name,httpMethod,serviceId,path,enabled,page,pageSize` | 分页 A；`name` LIKE `name_norm`；`path` LIKE `origin_path`；`httpMethod` 枚举；`enabled` bool；项 `{id,name,description,httpMethod,serviceId,serviceName,originPath,mcpPath,enabled,paramCount,version,updatedAt}`；排序 `updated_at DESC,id DESC` |
| `POST /tools`（T1 新增） | `ToolInput` | 返回 `ToolDetail`；`enabled=true,version=0`；审计 `TOOL_CREATE` |
| `GET /tools/{id}` | — | `ToolDetail`；40401 |
| `PUT /tools/{id}` | `ToolInput+version` | 整份替换；`version+1`；`40901`+current；审计 `TOOL_UPDATE`；返回 `ToolDetail` |
| `PATCH /tools/{id}/status` | `{enabled:boolean}` | 幂等 set；变更才 `version+1`；返回 `{id,enabled,version}`；审计 `TOOL_STATUS` |
| `DELETE /tools/{id}?version=N` | — | 软删；历史产物自然过期；返回 null；审计 `TOOL_DELETE` |
| `POST /tools/curl-preview` | `{seq:int,httpMethod,serviceId?,path,request}` | `{seq,curl,warnings:[{code,message}]}`；无副作用 |
| `POST /tools/batch/delete` | `{items:[{id,version}]}` | 逐项 CAS 软删；`20000/20001`（R8 同 004）；`40901` 项带 `currentVersion` |
| `POST /tools/batch/export` | `{ids?,filters?,format?:"json"}` | 文件流（不套信封）；见下 |

`ToolDetail`：`{id,name,description,httpMethod,serviceId,serviceName,originPath,mcpPath,enabled,paramCount,version,createdAt,updatedAt,request:{pathParams,headers,cookies,queryParams,requestBody},response}`；`pathParams` 为 T3 派生；Param 回显 `required/nonEmpty/overridable`（`overridable=(value==null)`）、`sensitive`、`value`（动态 null；固定+sensitive=`***`；固定+非敏感=明文）。

**curl-preview**：`seq` 原样回带；`httpMethod` 必填枚举；`path` 必填 `/` 开头；`serviceId` 可空；`request` 同 `RequestInput`（路径参数用 `{originName}`；headers/cookies/query/body 用草稿）。POSIX `sh` 单引号转义；`serviceId` 空 → `SERVICE_NOT_SELECTED`；服务不存在 → `SERVICE_NOT_FOUND`；缺 path → `40001`；URL 前缀缺失则从 `path` 开始；服务级鉴权固定值注入（动态用 `<mcpName>` 占位；敏感固定值→`***`）；json 用 `--data-raw`、formData 用 `-F`、blob 用 `<mcpName>` 占位。告警码 `SERVICE_NOT_SELECTED`/`SERVICE_NOT_FOUND`/`SENSITIVE_MASKED`。不落库、不审计、日志不记 body。

> 实现口径：始终输出 `curl -X <METHOD> '<url>'`；路径占位符替换为 `<name>`；query 以草稿值直接拼 URL；`BODY_*/FORM_DATA` 服务鉴权不注入；任一敏感固定值被掩码时只追加一条 `SENSITIVE_MASKED`。

**导出**（T10）：`ids` ≤500（不存在/他租户忽略），否则 `filters{keyword?,httpMethod?,serviceId?,path?,enabled?}`；都空=全部未删工具；无结果 `40001`；`format` 仅 `json`。响应 200 + `Content-Type: application/json; charset=utf-8` + `Content-Disposition: attachment; filename="mcp-tools-<yyyyMMddHHmmss>.json"`；OpenAPI `3.1.0`、`info{title:"mcp-rest-bridge exported tools",version:"1.0.0"}`；按 `mcpPath`+method 建 operation：`operationId=tool.name`、`summary/description`、`parameters`、`requestBody`、`responses`、`x-mcp-kind:"tool"`、`x-mcp-tool:{name,description,enabled,serviceId,serviceName,originPath,mcpPath,httpMethod,request,response}`；冲突按 T10；导出不含鉴权明文（`value` 统一 `***`/null）。

> 实现口径：`ids` 按入参顺序，`filters`/全部按 `id ASC`（同 `mcpPath+method` 后者用合成路径）；OpenAPI `parameters` 用 `originName`；成功响应键 `200`、失败 `default`；`x-mcp-tool.serviceId` 为字符串；`x-mcp-tool.request` 的固定 `value` 全部 `***`、动态 `null`。

## 错误 / 审计 / 验收

- 40001：字段校验（ToolInput/Param/Request/Response/curl/export）；40002：工具名重复；40401：工具不存在/跨租户；40901：version 失配（`data.current`）；20001：批量部分失败；40003：保留。
- 审计：`TOOL_CREATE/UPDATE/STATUS/DELETE`、`TOOL_BATCH_DELETE`；`detail_json` 不含参数值/鉴权值。
- 验收：POST/PUT 回显派生 pathParams 与 `overridable`；`***` 保留；固定值不进 `inputSchema`（007 联测）；导出文件可被 013 重新导入（`x-mcp-tool` 往返）；curl 预览掩码/警告/seq；批量部分成功；两库一致。

## 不做 / 后续

- 自动路径改写、工具健康探测、导入（→013）、MCP 调用（→007）、批量删除导入会话、GraphQL/XML 请求体、`outputSchema`/`structuredContent`。
