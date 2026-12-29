# Derived Requirements: Apifox 项目/模块导入源（016-apifox-import-source）

> Related: [design.md](./design.md) · 父 [001](../001-backend-scope/README.md) · 依赖 [013-rest-imports](../013-rest-imports/requirements.md)、[009-auth-tenants-users-apikeys](../009-auth-tenants-users-apikeys/requirements.md)

## 0. 项目文档摘要

| 文件 | 采用点 |
| --- | --- |
| docs/前后端交互接口设计.md | 统一信封/错误码；§5.4 导入会话四步流程；`RESOURCE_WRITE` 权限与 ID 路径风格 |
| specs/013-rest-imports/design.md | 导入会话/TTL/候选提取/commit/cancel 语义；`ImportUploadResponse` 形状 |
| docs/设计决策记录.md | 外部源/凭据安全、文件大小限制、审计不记敏感数据 |

## Derived Requirements

### REQ-AF1: 列出 Apifox 项目与模块（P0）

**User Story**: 作为有资源写权限的控制台用户，我想用 Apifox 访问令牌查看可访问的项目和模块，以便选择导入来源。

**Acceptance Criteria**:
1. GIVEN 有效 Apifox 令牌 WHEN `GET /api/v1/apifox/projects` THEN 返回 `20000` 与 `data:[{id,name,teamId,description,type}]`，顺序与 Apifox 一致；无项目时 `data=[]`。
2. GIVEN `projectId`（及可选 `branchId`） WHEN `GET /api/v1/apifox/projects/{projectId}/modules` THEN 返回 `20000` 与 `data:[{id,name,description,type}]`；`branchId` 通过 `X-Branch-Id` 透传 Apifox。
3. GIVEN 未认证/无 `RESOURCE_WRITE` THEN 返回既有 `40100/40300` 信封；GIVEN 缺 token 或 token 非法/无权限/上游不可用 THEN 按 design AP8 返回 `40001` 或 `50002`，不泄露 token。

**Priority**: P0

### REQ-AF2: 从 Apifox 模块读取并生成导入候选（P0）

**User Story**: 作为控制台用户，我想把某个 Apifox 模块里的接口直接读成导入候选，确认后再落为工具。

**Acceptance Criteria**:
1. GIVEN 存在服务与有效 Apifox 项目/模块 WHEN `POST /api/v1/services/{serviceId}/imports/apifox` THEN 后端只读调用 Apifox 导出模块 OpenAPI，经 013 `ImportParser` 解析并返回与上传相同的 `ImportUploadResponse`；候选字段/名称/冲突/`duplicatePathMethod`/`mcpType` 与 013 一致；`file_name` 为 `apifox-...json`，会话 `file_path` 为 `apifox://...` 虚拟标记。
2. GIVEN 模块无接口或导出超过 `import.max_file_mb` 或无法解析/不支持版本 THEN `40001`（空模块/超限 field `moduleId`），不创建会话；GIVEN 服务不存在/跨租户 THEN `40401`。
3. GIVEN 成功导入会话 THEN `mcp_import_session` 落库 `PARSED`、30 分钟 TTL、`file_sha256`/`file_size`、`parsed_json`；同服务已 COMMITTED 相同导出内容时 `duplicateFile=true`；写审计 `IMPORT_UPLOAD` 含 `source:"APIFOX"`、项目/模块 ID、条数，无 token。

**Priority**: P0

### REQ-AF3: 复用预览/commit/放弃流程（P0）

**User Story**: 作为控制台用户，我想对 Apifox 读出的候选执行改名/反选/确认导入或放弃，行为与文件导入一致。

**Acceptance Criteria**:
1. GIVEN Apifox 导入会话 WHEN 调用 013 的 commit/cancel THEN 与文件导入完全一致：deselected/overrides、同服务覆盖、他服务重名失败、CAS 幂等重放、`CANCELLED/EXPIRED` `40003`、`DELETE` 幂等；工具通过 005 校验/写入落库。
2. GIVEN 已 commit 的 Apifox 会话 WHEN 重复 commit THEN 只落一次并返回相同结果；GIVEN 候选反选全部 THEN `total=0`，不创建工具。

**Priority**: P0

### REQ-AF4: 安全、凭据与错误映射（P0）

**User Story**: 作为系统管理员，我希望 Apifox 凭据只用于只读出站调用，不被持久化或回显，外部异常有明确错误码。

**Acceptance Criteria**:
1. GIVEN `X-Apifox-Access-Token` 或 `MCP_APIFOX_ACCESS_TOKEN` WHEN 调用 THEN 令牌只出现在出站 `Authorization: Bearer` 中；请求头优先于环境变量；二者皆无 → `40001` field `accessToken`。
2. GIVEN token 出现在请求/响应/审计/DB/日志/错误文案扫描 THEN 不得出现；上游错误文案不被原样回显；上游 401/403/404/400/429/5xx、网络错误、超时、重定向、非法响应按 AP8 映射。
3. GIVEN 出站响应超过上限 THEN 中止读取并 `40001`；不跟随重定向；仅访问配置的 Apifox base URL（请求不能指定 URL）。

**Priority**: P0

### REQ-AF5: 配置、兼容与运维（P1）

**User Story**: 作为运维人员，我希望能配置 Apifox 私有化/官方地址、服务端默认令牌和超时，且启动校验保持 fail-closed。

**Acceptance Criteria**:
1. GIVEN 未配置 Apifox 可选 env THEN 默认 `https://api.apifox.com`、无服务端 token、超时 15000ms，原有部署行为不变；GIVEN 配置非法 base URL/超时 THEN 启动校验报错。
2. GIVEN 私有化地址或可选服务端 token WHEN 设置 `MCP_APIFOX_API_BASE_URL`/`MCP_APIFOX_ACCESS_TOKEN`/`MCP_APIFOX_TIMEOUT_MS` THEN 新键被 `EnvProperties` 接受并在 `toString` 中脱敏 token；`.env.example` 与部署文档说明；未知 `MCP_*` 仍拒绝。
3. GIVEN 启用新功能 THEN 既有文件上传/commit/cancel、健康检查、鉴权与 CI 卡口不回归；MySQL/PostgreSQL 测试均通过。

**Priority**: P1

## Success Criteria

- [x] REQ-AF1~REQ-AF5 通过；真实 Apifox 项目 `9191073` 模块 `9120425` 读取 67 条候选并完成本地 commit 验证
- [x] 单测 + 集成测试覆盖，MySQL/PostgreSQL 通过；`./harness/verify-spec.sh` exit 0
- [x] 规格/实现记录/（归档 015 说明）更新；无 token/凭据入库
