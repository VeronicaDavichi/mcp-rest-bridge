# Design: Apifox 项目/模块导入源（016-apifox-import-source）

> 父 [001](../001-backend-scope/README.md) · 依赖 [013](../013-rest-imports/README.md)、[005](../005-rest-tools/README.md)、[009](../009-auth-tenants-users-apikeys/README.md) · 工作流：Design-First（先设计，再反推需求）

## 目标与范围

在 mcp-rest-bridge 中新增 **Apifox 导入源**：用户提供 Apifox 访问令牌，选择 Apifox 项目与模块，后端用 Apifox 开放 API 读取该模块的 HTTP 接口，生成与 013 相同的导入会话与候选清单；确认后走现有 commit 落为 Tool。**只读 Apifox**，不创建/修改 Apifox 资产；不改变文件上传导入行为；不实现前端页面（后端提供 API）。

## 决策（AP1~AP9）

| # | 决策 |
| --- | --- |
| AP1 | **开放 API + 令牌**：后端调用 Apifox 开放 API（CLI 同源）：`GET {base}/api/v1/user-projects`、`GET {base}/api/v1/projects/{projectId}/modules`、`POST {base}/api/v1/projects/{projectId}/export-openapi`。请求头 `Authorization: Bearer <accessToken>`、`X-Apifox-Api-Version: 2026-05-28`、`User-Agent: mcp-rest-bridge/0.1.0`；导出/模块请求带 `X-Project-Id`，可选 `X-Branch-Id`。默认 `base=https://api.apifox.com`，仅管理员通过 `MCP_APIFOX_API_BASE_URL` 配置；不接受请求级 base URL（防 SSRF）。 |
| AP2 | **令牌来源**：优先请求头 `X-Apifox-Access-Token`；缺省时回退服务端 `MCP_APIFOX_ACCESS_TOKEN`。两者都缺失 → `40001`（field `accessToken`）。令牌只在出站请求头使用，**不写入 DB/审计/响应/日志/错误文案**；入站头不得回显。 |
| AP3 | **读取链路**：`POST /api/v1/services/{serviceId}/imports/apifox` 校验服务（40401）→ 按 `import.max_file_mb` 限制（默认 10MB）调 Apifox 导出模块 OpenAPI（`scope.type=ALL`、`moduleId`、`oasVersion:"3.0"`）→ 交给 013 的 `ImportParser` 生成候选。导出为 0 个 HTTP 操作 → `40001`（field `moduleId`），不建空会话。响应、commit、cancel 与 013 完全同形同语义。 |
| AP4 | 发现接口：`GET /api/v1/apifox/projects` 返回可访问项目 `[{id,name,teamId,description,type}]`；`GET /api/v1/apifox/projects/{projectId}/modules?branchId=` 返回 `[{id,name,description,type}]`。顺序保持 Apifox 返回顺序；无本地分页/缓存/持久化。`branchId` 可不传（默认分支）；传则 >0。 |
| AP5 | **会话/数据**：不新增表/迁移，复用 `mcp_import_session`。Apifox 导入 `file_name = apifox-<projectId>-<moduleId>[-b<branchId>].json`；`file_path = apifox://projects/<projectId>/modules/<moduleId>[/branches/<branchId>]`（虚拟标记，不是本地文件）；`file_size`/`file_sha256` = 导出字节长度/SHA-256；`parsed_json`/TTL(30min)/`itemTotal`/`warningCount`/`duplicateFile` 与 013 一致。候选 `candidateId` 仍由 `method+path` 派生；commit 的覆盖/重名/幂等规则完全沿用 013/005。 |
| AP6 | **审计**：Apifox 导入写 `IMPORT_UPLOAD`，detail 至少含 `source:"APIFOX"`、`apifoxProjectId`、`apifoxModuleId`、可选 `apifoxBranchId`、`count`、`warningCount`；不含 token、OpenAPI 内容或参数值。commit 审计沿用 `IMPORT_COMMIT` 与 `TOOL_CREATE/UPDATE`。 |
| AP7 | **权限**：所有新接口沿用 009：要求控制台认证 + `RESOURCE_WRITE`（target=当前用户租户），失败按既有 401/403 信封；`/api/v1/**` 走现有 AuthFilter/CSRF 规则。 |
| AP8 | **错误映射**：Apifox 401 → `40001` field `accessToken`（「Apifox 访问令牌无效或已过期」）；403 → `40001`（模块/导出 field `projectId`「Apifox 项目不存在或无权访问」；项目列表 field `accessToken`「Apifox 访问令牌无权访问该资源」）；404 → `40001`（导出 field `moduleId`「Apifox 模块不存在或无权访问」；模块列表 field `projectId`「Apifox 项目不存在或无权访问」）；400/422 → `40001`（按操作 field `request`/`projectId`/`moduleId`）；429/5xx/重定向/网络/超时/非法响应 → `50002`（HTTP 502，`UPSTREAM_UNAVAILABLE`）；超时/网络错误文案不暴露内部地址与令牌。导出超过大小上限 → `40001`（field `moduleId`）；列表响应过大 → `50002`。本地服务不存在/跨租户 → `40401`。 |
| AP9 | **配置/部署**：`MCP_APIFOX_API_BASE_URL`（默认 `https://api.apifox.com`，可选；须为 http/https 绝对 URL，有 host、无 userinfo/query/fragment，允许私有化地址）、`MCP_APIFOX_ACCESS_TOKEN`（可选 secret）、`MCP_APIFOX_TIMEOUT_MS`（500..60000，默认 15000；连接/请求超时）。加入 `EnvProperties.KNOWN_ENV_KEYS`，未知 `MCP_*` 仍 fail-closed；`toString` 不输出 token。更新 `.env.example`/部署文档。 |

## 实现结构

| 组件 | 职责 | 接口/文件 |
| --- | --- | --- |
| `ApifoxApiClient` | 调用 Apifox 开放 API；固定请求头、超时、禁重定向、流式大小上限、响应解析与错误分类；不记录/回显 token | `modules/apifox/client/ApifoxApiClient.java` |
| `ApifoxService` | 解析 token（请求头→env）、校验 ID、调用 client、将上游异常映射为本地 `BizException` | `modules/apifox/service/ApifoxService.java` |
| `ApifoxController` | `GET /projects`、`GET /projects/{projectId}/modules`；RBAC | `modules/apifox/controller/ApifoxController.java` |
| DTO | 最小字段视图 | `ApifoxProjectView`、`ApifoxModuleView`、`ApifoxImportRequest` |
| `ImportController` | 新增 `POST /api/v1/services/{serviceId}/imports/apifox` | `modules/imports/controller/ImportController.java` |
| `ImportService` | 抽取公共建会话逻辑；`importFromApifox` 导出→解析→建会话→审计；commit/cancel 复用 | `modules/imports/service/ImportService.java` |
| 配置 | 三个 env 键的读取、校验、脱敏 | `config/EnvProperties.java`、`deploy/.env.example`、`deploy/README.md` |

## API 契约

统一信封 `{code,message,data,traceId}`。成功 `code=20000`。

1. `GET /api/v1/apifox/projects`：无参数；返回 `data: ApifoxProjectView[]`。
2. `GET /api/v1/apifox/projects/{projectId}/modules?branchId=<可选>`：返回 `data: ApifoxModuleView[]`。
3. `POST /api/v1/services/{serviceId}/imports/apifox`（`application/json`；`X-Apifox-Access-Token` 可选）：
   ```json
   {"projectId": 9191073, "moduleId": 9120425, "branchId": 9020246}
   ```
   `branchId` 可省略；ID 字段为字符串（兼容数字 JSON 值，Jackson 会转为字符串）；成功返回与 013 `POST /imports` 相同结构的 `ImportUploadResponse`：
   `{importId, serviceId, fileName, fileSize, itemTotal, warningCount, expiresAt, fileSha256, duplicateFile, candidates}`。
   候选字段、名称清洗/去重、`conflict`/`duplicatePathMethod`、`mcpType` 均由 013 `ImportParser` 产生；commit/cancel 路径与 013 一致。

## 安全与边界

- 权限与 CSRF/认证沿用 009；新查询接口虽然只读，但也要求 `RESOURCE_WRITE`（属于导入链路，避免未授权用户借服务端令牌消耗 Apifox 配额或探测项目）。
- 不在请求中接受任意 URL，仅管理员配置的 Apifox base URL；不跟随 3xx；出站只访问配置的 base 与固定路径；默认超时 15s；流式读取封顶 `import.max_file_mb` 对应字节数。
- Apifox 返回 4xx/5xx 的原始 `errorMessage` **不直接回显**（仅用受控中文文案）；日志只记状态码/操作，不记 token 或响应体。
- 只使用现有错误码（40001/40401/50002/40100/40300 等），不新增错误码。
- 私有化 Apifox 地址通过服务端配置支持；未配置时默认官方地址。HTTP 地址仅建议内网/本地开发使用，生产应使用 HTTPS。

## 验收口径

- 真实 Apifox：用保留的 `mcp-rest-bridge-verify`（projectId=9191073）列出项目/模块；读取模块 `9120425`（67 条）能返回 67 个候选并完成一次本地 commit（验证后清理本次工具或记录残留）。
- 自动化：客户端单测（请求头/URL/请求体/分页无/超时/大小上限/错误映射/不跟随重定向/令牌不回显）、集成测试（发现接口、导入会话、commit、缺 token、上游 401/403、空模块、超限、无权限）、双库回归。
- 不产生 Apifox 写入（仅 GET 与 export POST 读取）；token 不出现在仓库、测试、DB、审计、日志与响应。

## 不做 / 后续

前端选择项目/模块 UI；OAuth/多用户 Apifox 授权；token 加密持久化；Apifox 项目/模块/接口缓存；gRPC 等非 OpenAPI 项目；同步写回 Apifox；按标签/目录/接口子集筛选（后续可加 `scope` 选择，当前固定 `ALL` 模块）。
