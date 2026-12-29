# Design: MCP 工具运行时：注册、inputSchema、调用链、内容映射（007-mcp-tool-runtime）

> 父 [001](../001-backend-scope/README.md) · 依赖 [005](../005-rest-tools/README.md)、[006](../006-mcp-transports/README.md) · 依据：MCP 稿 §5/§6/§7/§8/§9、DB §8.9、决策 D1/D2/D4/D7/M8/M10/M19/M22。

## 目标与范围

`tools/list` / `tools/call` 的运行时：租户 bundle（工具注册 + 能力快照）、`inputSchema` 生成、可见性过滤与处理器内再鉴权（R8）、参数校验与语义（三态+派生）、上游 HTTP 构造（含服务级鉴权注入）、响应内容块映射与版本裁剪、超时/取消/错误/审计、惰性校验。传输细节见 006；二进制/产物/SSRF 见 008。

## 决策（RT1~RT18）

| # | 决策 |
| --- | --- |
| RT1 | **Per-tenant bundle**：`TenantMcpBundle` 持有该租户 `tool.enabled=1 且 service.enabled=1` 的工具定义快照 + 服务鉴权参数快照 + 预生成 `inputSchema`；为形一/形二各建一个 SDK server/transport（不注册容器，006 调 `service()`），形三用自有 map。**禁止**跨租户共享 server（同名工具/能力串台）。 |
| RT2 | Bundle 失效：服务/工具/鉴权参数/`mcp.file_interface_enabled` 写操作提交后 `invalidate(tenantId)`（本地清 + Redis pub/sub `mcp:bundle:invalidate`）；下次 initialize / `GET /sse` / 请求重建。**形一已有会话绑定旧 bundle（握手定格）**；形二/形三每次取当前 bundle。 |
| RT3 | 能力快照 = 该租户 enabled 工具集（不含 token scope）：空 → 无 `tools` 键；非空 → `tools:{listChanged:false}`。`tools/list`/`tools/call` 用当前 bundle 实时过滤（token 可见性）。 |
| RT4 | `tools/list`：返回**全部**可见工具（不分页、无 cursor）；顺序固定 `name_norm ASC, id ASC`；只含 `tool.enabled=1 && service.enabled=1 && token 可见`；tool 定义 `{name, description?, inputSchema}`；形三结果附加 `ttlMs:60000, cacheScope:"private", resultType:"complete"`。 |
| RT5 | 可见性：`token.scope_mode=ALL` → 该租户全部 enabled 工具；`WHITELIST` → 仅 `mcp_token_service_scope` 内 service 的 enabled 工具。`tools/list` 过滤 + **`tools/call` 处理器内再校验**（R8）；不可见 → `403/-32003` 且**不发起上游**；不存在/已停用 → `-32602`。 |
| RT6 | **`inputSchema`**：`{"type":"object","properties":{...},"required":[...],"additionalProperties":false}`；属性名 = `mcpName`；类型 `string→string`、`string[]→{type:"array",items:{type:"string"}}`、`number→number`、`boolean→boolean`、`object→object`、`BLOB_*→string`；`nonEmpty=true` 且 string → `minLength:1`、string[] → `minItems:1`；`description` 仅动态参数有则带。 |
| RT7 | 入 schema 的集合：**工具级动态参数**（headers/cookies/query/requestBody.params + 派生 pathParams）+ **服务级动态鉴权参数**（`value IS NULL`）；`value` 非空（固定）**完全不进** `properties/required`。`required` 数组：pathParams、工具级 `required=true` 的动态参数、**AND** 组的动态鉴权参数；**OR** 组动态参数一律不进 required（运行时校验「至少一个」）。 |
| RT8 | 参数三态（与 005 同源）：固定 `value!=null` → 服务端注入；动态 `value==null` → 由 arguments 取；`''` 是固定空串。`BLOB_*` 由 008 转 blob；参数 `sensitive` 只影响管理面回显，不影响调用。 |
| RT9 | 调用入参校验（服务端，不信任客户端）：`arguments` 必须为 object（缺省 `{}`）；拒绝未知参数（isError）；类型严格（string/array of strings/number/boolean/object）；required 缺失 → isError；`nonEmpty` 空串/空数组 → isError；`OR` 组无任何最终值 → isError；`AND` 组有任一最终值为 null → isError；`BLOB_*` 值必须 string（URL 或 base64）。**参数校验失败 → 工具错误 `isError:true`**（不是 JSON-RPC error）。 |
| RT10 | 上游 URL：`urlPrefix`（去尾 `/`）+ 展开后的 `mcpPath`（pathParams 用 `UriUtils.encodePathSegment`，保留占位符外字面量）；query = 工具 query 参数（按 originName，数组重复）+ 服务级 QUERY 鉴权（含动态）；工具 header/cookie + 服务级 HEADER/COOKIE 鉴权；header 同名后者覆盖（服务级优先）；Cookie 合并为单个 `Cookie` 头。 |
| RT11 | 上游请求体：`none` → 无 body；`json` → `Content-Type: application/json`，JSON object（`originName→value`；含服务级 `BODY_JSON` 注入；`BODY_RAW` 仅当 `requestBody.type=none` 时把 raw 值作 body，否则 isError）；`formData` → 含 `BLOB_*` 时 `multipart/form-data`（文本 part + 文件 part；`blobConfig` 定字段名/文件名/类型），纯文本字段可 `application/x-www-form-urlencoded`？**简化为恒 `multipart/form-data`**；`FORM_DATA` 鉴权作为文本 part；`submitAs=octet-stream` 仅允许「formData 且仅 1 个 blob 参数」→ 原始 `application/octet-stream`。不兼容位置 → `isError:true`「鉴权参数位置与请求体类型不兼容」。 |
| RT12 | 上游目标：仅 http/https（管理员配置的服务，**不做 A3 私网黑名单**——A3 只用于 `url→blob`）；默认**不跟随重定向**；`HttpClient` 默认 HTTP/2（可回退 HTTP/1.1）；连接超时 `min(3000, timeout)`，总超时 = 生效 `mcp.upstream_timeout_ms`（默认 15000，租户覆盖）；**本期不自动重试**（幂等重试留后续）；响应体读取上限 **64MB**，超出 → isError「上游响应过大」；不落盘（除 008 产物）。 |
| RT13 | 响应映射：HTTP 2xx → `success`；非 2xx → 若配了 `failure` 用 failure，否则仍用 success；**非 2xx / 超时 / 网络错误 → `isError:true`**（仍是正常 result）。内容类型：`json/xml/html/plainText` → 一个 `text` 块（UTF-8 原文，空 body 为 `""`）；`blob` → 按 `mode`（**005 补充字段：`response.success.mode`/`failure.mode` ∈ `base64`(默认)\|`uri`**）。 |
| RT14 | `blob` 输出（与 008 协作，按 effective 版本）：mime = 上游 `Content-Type` 去参数、缺省 `application/octet-stream`。`base64`：`image/*`→`image` 块（所有版本）；`audio/*`→`audio` 块（effective ≥2025-03-26）否则内嵌 `resource`(blob)；其他 → 内嵌 `resource`(blob，`uri:"artifact://inline/<sha256>"`)；解码字节数 > `artifact.size_warn_mb`(20) 先加 `text` 告警块（「产物约 X MB，超过告警阈值」），**不截断**。`uri`：落产物（008）→ effective ≥2025-06-18 且 `mcp.file_interface_enabled=true` → `resource_link`（`uri=https 签名 URL`、`name`、`mimeType`、`size`）；否则 `text` 块内给 URL（加文件名/mime/大小）。**`resources/read` 本期不存在**。 |
| RT15 | **M8 定案**：形三 `tools/call` 结果带 `resultType:"complete"`；**本期不输出 `structuredContent`，不声明 `outputSchema`**；JSON 结果只走 `text` 块（原文）。`M10`：参数名唯一由 005 保存校验 + 本 spec 运行时不重复校验（防御：bundle 构建时发现重复 → 跳过该工具并 ERROR）。`D2`：bundle 构建时再校验 `^[A-Za-z0-9_\-.]+$` 1..128，非法 → 跳过 + ERROR（SDK 不校验）。 |
| RT16 | 惰性校验：保存/导入/启用**不探测上游**；只有 `tools/call` 与 004 的 `test-connection` 发真实请求；`tools/call` 404/不可达 → `isError:true`（文案可读）。 |
| RT17 | 取消（与 006 配合）：工具调用登记 `(tokenId, requestId)` in-flight；形一/二收到 `notifications/cancelled` → 置取消标记；若尚未发送上游则直接中止；已发送则 `CompletableFuture.cancel(true)`，不再回响应（尽力而为）。形三不保证。 |
| RT18 | 审计：每次 `tools/call` 一条 `mcp_operation_log`（异步批量）：`source=MCP, action=TOOLS_CALL`、`token_id/token_name`、`target_type=TOOL, target_id, target_name`、`service_id, tool_id`、`method="tools/call"`、`result=SUCCESS|FAIL`（isError/异常为 FAIL）、`duration_ms`、`request_id=traceId`、`client_ip/user_agent`、`detail_json={httpStatus?,isError}`（不含 arguments/headers/body/凭据）；异步更新 `mcp_client_token.last_used_at`。 |

## 调用链（一次 `tools/call`）

```text
1 解析请求（006）→ 形状校验（tools/call 参数必须 {name:string, arguments?:object}）
2 查 bundle：name → 工具；不存在/停用 → -32602；可见性（token scope）不通过 → 403/-32003（不上游，WARN）
3 生成/取 inputSchema（bundle 预生成）→ 服务端校验 arguments（RT9）→ 失败：isError:true
4 解析最终值：动态参数取 arguments；固定值取库；服务级 AND/OR 判定（RT9）；替换 pathParams
5 拼 URL/headers/cookies/query/body（RT10/RT11）；注入服务级鉴权（位置不兼容 → isError）
6 外发（RT12，超时/不重定向/取消登记）→ 读响应（≤64MB）
7 映射内容块（RT13/RT14，effective 版本裁剪，008 存储/签名）→ 组装 CallToolResult{content,isError}
8 审计（RT18）+ last_used_at（异步）→ 199? 否，正常返回
```

- `tools/call` 的 JSON-RPC 协议级错误只用于：未知方法 `-32601`、`params` 形状错 `-32602`（如 name 非字符串）、未知/停用工具 `-32602`、可见性 403。**入参校验失败、上游失败都是 `result.isError=true`**（模型可自纠）。
- `inputSchema` 在 bundle 构建时生成并缓存；`tools/list` 直接返回缓存对象。一个工具处理调用期间使用 bundle 快照（service auth 也算快照）；配置变更后新请求用新 bundle。
- 返回内容块版本裁剪只看 **effective = min(协商版本, 方言上限)**（006 M13）；形一固定 2024-11-05 → 无 `audio`/`resource_link`、无内容块 `_meta`；形二 2025-03-26 → 有 audio、无 resource_link；≥2025-06-18 → resource_link；形三受方言上限制约。
- 固定值凭据：只在服务端内存用于拼上游；不写任何日志/审计/异常；`curl-preview` 与导入导出已按 005 掩码。
- `MCP` 请求内 `arguments` 里的凭据值也按 A4 第 8 条：**不进日志/审计/堆栈**；审计只记 `httpStatus/isError`。

## 验收（可二值判定）

- `inputSchema`：固定值参数不出现；动态 required 进 required；`nonEmpty` → `minLength/minItems`；pathParams 恒 required；AND/OR 组规则；`BLOB_*` → string；`additionalProperties:false`；无 `outputSchema`/`structuredContent`。
- 可见性：只可见 A 的 token `tools/list` 只回 A；直调 B 工具 → 403 且**上游零调用**（mock 计数）；停用 tool/service 后列表不出现、直调 `-32602`/403；不存在工具 `-32602`。
- 参数：三态（固定/动态/''）；缺失 required、类型错、非空为空、未知参数、OR 全空 → isError；固定值实际注入上游（wiremock 断言）；动态凭据不进日志。
- 上游：URL/query/header/cookie/body 构造矩阵（json/formData/blob）；超时 15s（配置覆盖生效）；不跟随 302；非 2xx → isError + failure 内容；404 文案；响应过大；取消。
- 内容映射矩阵：response type × effective version × mode（json/xml/html/plainText/blob；base64/uri；image/audio/other）逐格；base64 告警阈值；resource_link 仅 ≥2025-06-18；低版本 URL 文本；`resources/read` 不存在。
- 审计：每次调用一条、字段齐、无 arguments/凭据；`last_used_at` 更新；bundle 失效后新请求生效、旧形一会话保持旧快照。
- 回归：与 006 的方法矩阵联跑；两库一致；DSH 0.4.0-rc.1 真机见 [014](../014-dsh-mcp-compat/README.md)（text/图片结果；audio/嵌入资源可被 DSH 投影为诊断文本，不算服务端失败）。

## 不做 / 后续

- `outputSchema`/`structuredContent`、`resources`/`prompts`、长连接上游、自动重试、`notifications/progress`（本期同步调用，超时 15s）、分页 cursor、`tools/list` 变更推送（M19）、请求域 SSE、MRTR、每租户工具数配额。
