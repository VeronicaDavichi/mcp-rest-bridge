# Tasks: MCP 工具运行时（007-mcp-tool-runtime）

> Related: [requirements.md](./requirements.md) · [design.md](./design.md) · 父 [001](../001-backend-scope/README.md)

## Implementation Strategy

- 先 bundle + schema + 可见性（可单测/无上游），再上游请求构造（WireMock 断言 wire 格式），最后内容映射矩阵与取消/审计。
- 形一/形二通过 SDK 注册工具；形三用同一 `ToolRuntime` 服务；三者共享 `TenantMcpBundle`、`InputSchemaBuilder`、`ToolInvoker`。
- 验证：WireMock 假上游（记录请求/返回可编排响应）+ Testcontainers；内容映射矩阵独立测试。

## Phase RT1: Bundle 与注册

- [x] **T-RT1** `TenantMcpBundle`（工具/鉴权快照 + 预生成 schema）+ per-tenant SDK server/transport 构建；形三 map
  - Test: 两租户互不串；空租户无 `tools` 键；非空 `listChanged:false`；bundle 构建校验工具名（非法跳过+ERROR）
  - Refs: REQ-RT1
  - 已完成：bundle/schema/能力/非法名跳过；SDK 按 006 偏离自研；两租户隔离用例 `McpTenantIsolationIntegrationTest`（跨租户 `-32602`、缓存不互扰）
- [x] **T-RT2** `McpBundleManager` 缓存 + `invalidate(tenantId)`（本地 + Redis pub/sub `mcp:bundle:invalidate`）+ 写操作触发点（004/005/010）
  - Test: 改工具后新请求生效；旧形一会话保持旧快照；多实例广播
  - Refs: REQ-RT1, REQ-RT4
  - 已完成：`McpBundleManager` 每租户缓存 + 60s 兜底 TTL；`invalidate(0)` 清全部；Redis `mcp:bundle:invalidate` 广播；ServiceService/ToolService/ConfigAdminService 提交后失效；形一旧会话保持快照。测试：`McpBundleManagerTest`(5)、`McpBundleManagerRedisTest`、`McpBundleCacheIntegrationTest`(3)、`McpTenantIsolationIntegrationTest`

## Phase RT2: 可见性与 inputSchema

- [x] **T-RT3** `tools/list` 过滤（scope ALL/WHITELIST、enabled、service enabled、排序、不分页、形三 ttl/cacheScope）+ `tools/call` 处理器内再鉴权（R8）
  - Test: 可见 A 不可见 B；直调 B → 403 且上游 0 调用；停用 → -32602/403
  - Refs: REQ-RT1
- [x] **T-RT4** `InputSchemaBuilder`（三态+派生、AND/OR、nonEmpty、pathParams、BLOB）与快照测试
  - Test: 每条规则一个 schema 快照；固定值不出现；无 outputSchema
  - Refs: REQ-RT2

## Phase RT3: 参数校验与上游请求

- [x] **T-RT5** arguments 校验器（未知参数、类型、必填、非空、OR/AND、BLOB string）→ isError
  - Test: 每类错误 isError 文案；协议错误不走这里
  - Refs: REQ-RT2
- [x] **T-RT6** 上游请求构造器：URL/路径编码/query/header/cookie/body（json/formData/octet-stream/blob）/服务鉴权注入/同头覆盖
  - Test: WireMock 断言 wire 格式；固定凭据注入；'' 行为；位置不兼容 isError
  - Refs: REQ-RT3
  - 已完成：URL/路径/query/header/JSON/BODY_JSON 已测；008 补 formData+BLOB；新增 Cookie 合并/覆盖、octet-stream、BODY_RAW/FORM_DATA、位置不兼容零上游；WireMock 用 JDK `HttpServer` 替代

## Phase RT4: 超时、响应映射、审计

- [x] **T-RT7** `HttpClient` 调用：超时（默认 15000/租户覆盖）、不重定向、64MB 上限、取消登记、不自动重试
  - Test: 超时/302/5xx/网络错误；取消 in-flight（形一/二）；`initialize` 忽略取消
  - Refs: REQ-RT3, REQ-RT4
  - 已完成（Round 15）：超时覆盖/302 不跟随已测；**64MB+1 响应 isError**；**形一/形二在途取消**（202 空体、不写 SSE/不返回结果、审计 FAIL、上游中止）、**预取消零上游**、**`initialize` 不可取消**（`McpCancellationIntegrationTest`、`McpToolRuntimeIntegrationTest`）
- [x] **T-RT8** 内容映射（json/xml/html/plainText/blob × base64/uri × effective 版本）+ base64 告警 + 调 008 存产物/签名
  - Test: 矩阵逐格；audio 版本门槛；resource_link 仅 ≥2025-06-18；低版本文本 URL；形三 `tools/call` 含 `resultType:"complete"`；无 structuredContent
  - Refs: REQ-RT3
  - 已完成：text/json 已测；008 测 uri 形二矩阵/开关；新增形一 2024-11-05 audio→resource、形一 uri→文本、形三 audio/uri→`resource_link`、xml/html、`resultType`/无 `structuredContent`
- [x] **T-RT9** 审计 `TOOLS_CALL`（异步、显式 tenantId、detail_json 白名单）+ `last_used_at` + 无凭据泄漏断言
  - Test: 每调用一条；字段齐；arguments/headers/body 不入日志；FAIL 语义
  - Refs: REQ-RT3

## Phase RT5: 联调与回归

- [x] **T-RT10** 与 006 三形态联调 + 参数/内容矩阵 + WireMock 全绿；惰性校验断言（保存不探测）
  - Test: 形一/二/三的 tools/list & tools/call；保存/导入零上游请求；DSH 真机证据另见 014
  - Refs: REQ-RT1~REQ-RT4
  - 已完成：三形态 list/call 联调（006 矩阵、SDK、DSH 014）；保存/导入/启停/列表零上游（`McpLazyValidationIntegrationTest`）；WireMock 用 JDK `HttpServer`

## Verification Checklist

- [x] 所有 tasks 完成；REQ-RT1~REQ-RT4 通过
- [x] inputSchema 快照、可见性、内容矩阵、取消/审计、WireMock 全绿；`./harness/verify-spec.sh` exit 0
