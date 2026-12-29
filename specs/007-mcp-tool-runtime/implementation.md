# Implementation Notes: MCP 工具运行时（007）

> [README](./README.md) · [design.md](./design.md) · [requirements.md](./requirements.md) · [tasks.md](./tasks.md)
>
> design 已接近 4,500 token 预算，落地口径单列本文件（与 006/009 同法）。

## 0. 文档摘要

| 文件 | 采用点 |
| --- | --- |
| docs/MCP-Server对外接口设计.md | §7 参数三态/AND-OR/固定值不入 schema、§8 二进制（base64 输出、版本裁剪、8.6 矩阵）、§9 调用链与惰性校验 |
| docs/数据库设计.md | §8.9 `mcp_tool`、§8.5/8.6 服务与鉴权参数、§15 清理 |
| docs/设计决策记录.md | C3/C16 参数语义、M5/M8/M10/M19/M22、A3/A4/A23 |
| docs/设计基线.md | 凭据/参数值不进日志、审计白名单 |

## 本轮落地（真实 `tools/call`）

- **替换占位执行器**：`PendingMcpToolExecutor` 删除；`McpToolRuntimeService implements McpToolExecutor` 为唯一实现。`McpDispatcher` 现在把 `effectiveVersion` 与 `Era` 传给执行器。
- **参数校验（RT9）**：`arguments` 缺省 `{}`、必须为 object；拒绝未知参数；类型严格（string/array of strings/number/boolean/object；BLOB 为 string）；required 缺失/为空 → isError；`nonEmpty`（schema 的 `minLength`/`minItems`）→ isError；服务级 OR 组无任何最终值 → isError；AND 动态参数由 schema `required` 保证；**固定值同名 arguments 被忽略**（不报未知参数）。所有校验失败都是 `isError:true` 文本结果，不是 JSON-RPC error。
- **上游请求（RT10/RT11）**：
  - URL = 去尾 `/` 的 `urlPrefix` + `mcpPath`；路径占位符按 originName 替换并 URL 编码（空格 `%20`，`/`→`%2F`）；工具 query 数组按 originName 重复、随后追加服务级 QUERY；header/cookie 同名时**服务级覆盖工具级**；Cookie 合并为单个头；`''` 固定空串作为值保留。
  - `json` 体：`ObjectNode`（数字/布尔/对象保持原生类型；固定值按 type 解析）；合并 BODY_JSON 注入；BODY_RAW/FORM_DATA 与 json 不兼容 → isError。
  - `formData` 体：手写 `multipart/form-data`（字段名/文件名/类型取 `blobConfig`，默认 `originName`/`upload.bin`/`application/octet-stream`）；文本字段 + `FORM_DATA` 服务鉴权作为文本 part；`BLOB_BASE64` 用 MIME Base64 解码；唯一 BLOB 的 `submitAs=octet-stream` → 原始字节 + `blobConfig.contentType`；BODY_JSON/BODY_RAW 与之不兼容 → isError。
  - `none` 体：可写 BODY_JSON（JSON 对象）或 BODY_RAW（`text/plain; charset=utf-8` 原样）；FORM_DATA 不兼容；BODY_JSON+BODY_RAW 同时出现 → isError。
  - 头/参数值含 CR/LF → isError；上游请求头非法 → isError。
- **HTTP 执行（RT12/RT17）**：连接超时 `min(3000, timeout)`；总超时 `mcp.upstream_timeout_ms`（默认 15000，租户覆盖）；**不跟随重定向**（`Redirect.NEVER`）；响应读取上限 64MB（超出 isError，不截断）；不自动重试；未显式设置 HTTP/2，使用 **HTTP/1.1**（设计原文为 HTTP/2 可回退 HTTP/1.1；为兼容测试上游/常见内网服务采用 1.1，行为等价且更稳，记录为口径）。
  - 取消：`McpCancellationRegistry` 增加 in-flight 集合；执行器 `begin` → 用 `sendAsync` 发送并每 50ms 检查 `notifications/cancelled` 标记 → `future.cancel(true)` 并抛 `McpCancelledException`；控制器捕获后**不回响应**（形一不写 SSE、形二 202 空体）；形三不检查/不登记取消；`initialize` 不经过执行器，天然不可取消。**尚无自动化 in-flight 取消用例**。
- **结果映射（RT13/RT14）**：
  - 2xx → success spec；非 2xx → 有 failure 用 failure、否则仍用 success spec，`isError:true`；非 2xx 且映射为单个空 text 时补可读文案（404 →「上游接口不存在或不可达（HTTP 404）」，其他 →「上游请求失败（HTTP n）」）。
  - `json/xml/html/plainText` → 一个 text 块（UTF-8 原文；空体 `""`）。
  - `blob` + `base64`：mime 取上游 Content-Type 去参数；`image/*` → image 块；`audio/*` 且 effective ≥ `2025-03-26` → audio 块，否则内嵌 resource；其他 → 内嵌 resource（`uri:"artifact://inline/<sha256>"`、`mimeType`、`blob`）；超过 `artifact.size_warn_mb`（默认 20）先加 text 告警块且**不截断**。
  - `blob` + `uri`：由 008 的 `ArtifactService.create` 落 `mcp_artifact`+本机文件并生成 HMAC 签名 URL；`effective ≥ 2025-06-18` 且 `mcp.file_interface_enabled=true` → `resource_link`（`uri/name/mimeType/size`，无 blob），否则文本 URL；写入失败 → isError「产物存储失败」。`BLOB_URL` 输入经 008 `BlobResolver`/`UrlBlobFetcher`（SSRF 全套 + `BLOB_FETCH` 审计）后按 `blobConfig` 组 multipart/octet-stream。详见 [008/implementation.md](../008-artifacts-ssrf/implementation.md)。
  - 形三 `resultType:"complete"` 由 dispatcher 追加；无 `structuredContent`。
- **审计（RT18）**：每次 `tools/call`（含校验失败/上游失败/超时）经 `AuditBatchWriter` 异步提交一条 `source=MCP, action=TOOLS_CALL`：tenantId 显式、user/token、targetType=TOOL、targetId/name、serviceId、toolId、method=`tools/call`、result=SUCCESS|FAIL、durationMs、requestId=traceId、clientIp/userAgent、`detail_json={httpStatus?,isError}`；不含 arguments/headers/body/凭据。`last_used_at/ip` 由 `AuthFilter → ApiKeyAuthenticator` 异步更新（009 已实现并在 009 测试断言）。
- **惰性校验**：保存/导入/启用不触达上游；仅 `tools/call` 与 004 `test-connection` 外发。

## Round 15 补齐（T-RT6 / T-RT7 / T-RT8 / T-RT10）

- **Cookie / octet-stream / 鉴权位置**（`McpToolRuntimeIntegrationTest` 新增 2 用例）：
  - 工具级 cookie + 服务级 COOKIE 鉴权合并为**单个 `Cookie` 头**，服务级同名覆盖工具级；动态 cookie 取 arguments。
  - `formData` 单 BLOB + `blobConfig.submitAs=octet-stream` → 原始字节 + `blobConfig.contentType`，无 multipart 边界。
  - `BODY_RAW`（none 体）注入原始文本；`FORM_DATA` 注入为 multipart 文本 part。
  - `FORM_DATA` × json/none、`BODY_JSON`/`BODY_RAW` × formData → `isError`「鉴权参数位置与请求体类型不兼容」，上游零调用。
  - 响应 **64MB+1** → `isError`「上游响应过大（超过 64MB）」，不截断、不落盘。
- **取消**（`McpCancellationIntegrationTest`，3 用例）：形一/形二在途 `tools/call` 收到 `notifications/cancelled` → 202 空体、不写 SSE/不返回结果、审计 `FAIL`、上游请求被中止；预取消调用不到上游；`initialize` 不可取消；未知/已完成 id 为 202 no-op。
- **形一 / 形三 `tools/call` + 内容版本**（`McpForm1AndModernToolCallIntegrationTest`，2 用例）：
  - 形一（effective 2024-11-05）：audio → 内嵌 `resource`；`uri` → 文本 URL；plainText → text；无 `resultType`。
  - 形三（effective 2025-06-18）：audio → `audio`；`uri` → `resource_link`（签名 URL、无 blob）；xml/html → text；`resultType:"complete"`、无 `structuredContent`。
  - 008 已覆盖形二 2025-03-26/06-18/11-25 的 `uri` 矩阵、`file_interface_enabled` 开关与签名下载；本轮补齐 2024-11-05 audio 降级与形一/形三 uri 两端。
- **惰性校验**（`McpLazyValidationIntegrationTest`）：创建服务、上传/commit 导入、启停工具、`tools/list` 均不触达上游；仅 `tools/call` 发出 1 次上游请求。
- 假上游仍用 JDK `HttpServer`（非 WireMock），与 006/008 既有测试口径一致。

## Round 16 补齐（T-RT1 / T-RT2）

- **`McpBundleManager`**（`com.veronicadavichi.mcprestbridge.mcp.runtime`）：每租户缓存 `TenantMcpBundle`，60s TTL 兜底；`invalidate(tenantId)`（0=清全部）、`invalidateAndBroadcast`（本地清 + Redis `mcp:bundle:invalidate`）、`invalidateAfterCommit`（事务提交后执行，无事务立即执行）；独立 Redis 订阅容器，模式与 `ConfigCache` 一致。
- **读取路径**：`McpEndpointController`（形二/形三）与 `McpSseController`（`GET /sse` 快照）改为 `bundleManager.get(tenantId)`；`McpToolCatalogService.load` 保留为未缓存构建器。
- **写触发点**（均在事务提交后失效，失败不使业务写失败）：
  - `ServiceService`：create/update/delete/deleteWithoutAudit/setStatus/setStatusWithoutAudit（含级联删工具/鉴权参数；批量、导入、变更审批、管理面 MCP 共用这些方法）。
  - `ToolService`：doCreate/update/setStatus 变更时/doDelete（含 createDraft、批量、导入、审批）。
  - `ConfigAdminService`：变更批含 `mcp.file_interface_enabled` 时失效（GLOBAL → tenantId=0 清全部；TENANT → 对应租户）。
- **测试**：
  - `McpBundleManagerTest`（5）：TTL 60s、按租户缓存、本地失效、0 清全部、无 Redis 广播降级、`invalidateAfterCommit` 提交后才失效/无事务立即失效。
  - `McpBundleManagerRedisTest`（1）：两个 manager 实例经 Redis 广播，tenant 1 失效不影响 tenant 2；0 清全部；发布者本地立即失效。
  - `McpBundleCacheIntegrationTest`（3）：工具 create/update/status/delete 与 service update/status/delete 后下一次 `tools/list` 生效；形一旧会话保持旧快照而新请求/新会话使用新 bundle；`mcp.file_interface_enabled` 写入后 `bundleManager.get(1)` 重建（对象更换）。
  - `McpTenantIsolationIntegrationTest`（1，jwt 双租户）：两租户各看各的 tool（形二/形三）、跨租户直调 `-32602`、tenant 2 写入后仅 tenant 2 列表刷新。
  - 测试基类清理（`AbstractIntegrationTest`/`AbstractJwtIntegrationTest`）直接 DELETE 业务表时同步清空 bundle 缓存，避免测试间快照串扰。
- **偏差/说明**：bundle TTL 60s 为失效广播失败时的兜底（design 未指定 TTL，参考 `ConfigCache` 口径）；`mcp.file_interface_enabled` 实际不在 bundle 内容内，仍按 RT2 失效以保证口径一致。

## 仍余非阻塞项

- 形一断开清理的专项测试（依赖 Tomcat 回调/写失败，既有 A1/keepalive 覆盖主要路径）；BLOB_URL 下载成功后的 multipart 端到端（008 已有单测/拒绝路径）。
- 已知偏差：HTTP 客户端固定 HTTP/1.1（design 允许 HTTP/2 回退 1.1）；WireMock 以 JDK `HttpServer` 替代。

## 本轮验证

- 新增 `McpToolRuntimeIntegrationTest`（3 个测试，JDK `HttpServer` 假上游）：
  1. JSON 调用：路径 `%2F`/`%20`、query 数组重复、固定/动态 header、服务级固定/动态鉴权注入、BODY_JSON 注入、固定值同名 arguments 忽略、数字/对象类型保持；审计 SUCCESS 字段与无凭据断言。
  2. 参数校验：未知参数、缺必填、类型错、nonEmpty 空串、OR 全空 → isError 且上游零调用；OR 提供一个 → 成功并断言 query。
  3. 上游失败/404/302 不跟随/超时覆盖/plainText、image、audio（effective 2025-03-26）、pdf→内嵌 resource、超过 1MB 告警阈值不截断；审计 SUCCESS/FAIL、httpStatus/isError、无参数泄漏。
- 与 006 的 `McpProtocolIntegrationTest`/`McpAuthIntegrationTest`/`McpSseIntegrationTest` 联跑通过（现 `tools/call` 为真实执行；原占位测试断言仍成立）。
- MySQL/PostgreSQL 上 4 个 MCP 测试类通过；两库全量回归均 **158 tests / 52 suites / 0 errors / 0 failures**（MySQL 需 `spring.test.context.cache.pause=never` 避免测试上下文暂停使共享 dev 上下文的 30s 租约过期，详见 006/009 `implementation.md`）。
- **008 联调（第 8 轮）**：`uri` 输出（`resource_link`/文本 URL 按 effective 与 file_interface 开关）、`BLOB_BASE64` 严格标准解码+大小上限、`BLOB_URL` SSRF 下载与 `BLOB_FETCH` 审计均已接入；`ArtifactIntegrationTest`（5）在 MySQL/PostgreSQL 通过，两库全量 **176 tests / 56 suites / 0 errors / 0 failures**。
- **Round 15**：新增 `McpToolRuntimeIntegrationTest` 2 用例（Cookie/octet/位置不兼容、64MB）、`McpCancellationIntegrationTest` 3 用例、`McpForm1AndModernToolCallIntegrationTest` 2 用例、`McpLazyValidationIntegrationTest` 1 用例；连同 006 的矩阵/取消/SDK 客户端用例，双库全量见 001 README（Round 15 收尾）。
- **Round 16**：新增 `McpBundleManagerTest`(5)、`McpBundleManagerRedisTest`(1)、`McpBundleCacheIntegrationTest`(3)、`McpTenantIsolationIntegrationTest`(1)；双库全量 235 tests / 78 suites（见 001 README）。
