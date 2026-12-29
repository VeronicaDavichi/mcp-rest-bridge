# Tasks: Apifox 项目/模块导入源（016-apifox-import-source）

> Related: [requirements.md](./requirements.md) · [design.md](./design.md) · 父 [001](../001-backend-scope/README.md) · 依赖 [013](../013-rest-imports/README.md)、[009](../009-auth-tenants-users-apikeys/README.md)

## Implementation Strategy

- 先落地配置与 `ApifoxApiClient`（可单测的真实 HTTP 客户端）→ 发现接口 → 导入会话（复用 013 解析/提交）→ 集成/双库/真机验证。
- 全程只读 Apifox；测试使用本地 HTTP mock，不依赖外部网络；真实 Apifox 验证使用保留的 `mcp-rest-bridge-verify`，token 仅从本机安全来源读取、不归档。
- 不新增数据库迁移；会话字段复用 013 语义（`file_path` 虚拟标记 `apifox://...`）。

## Phase AF1: 配置与 Apifox 客户端

- [x] **T-AF1** `EnvProperties` 增加 `MCP_APIFOX_API_BASE_URL` / `MCP_APIFOX_ACCESS_TOKEN` / `MCP_APIFOX_TIMEOUT_MS`、校验与脱敏；更新 `.env.example`、部署文档与启动校验测试
  - Test: 默认值/非法值/未知 MCP_* 仍拒绝；token 不出现在 toString/日志
  - Refs: REQ-AF5
- [x] **T-AF2** `ApifoxApiClient` 实现项目/模块/导出 API、固定头、超时、禁重定向、流式大小上限与错误分类；单测（JDK HttpServer mock）
  - Test: 成功响应解析；分页/空列表；401/403/404/400/429/5xx；超时/网络；超限；不跟随 3xx；token 只进出站 Authorization
  - Refs: REQ-AF1, REQ-AF2, REQ-AF4

## Phase AF2: 发现与导入接口

- [x] **T-AF3** `ApifoxService`/`ApifoxController` 提供项目/模块列表接口与 RBAC；错误映射与 token 解析
  - Test: 200 列表；缺 token/上游 401/403/50002；无权限/未认证；branchId 透传
  - Refs: REQ-AF1, REQ-AF4
- [x] **T-AF4** 抽取 `ImportService` 公共建会话逻辑；新增 `POST /api/v1/services/{serviceId}/imports/apifox`（导出→解析→候选→TTL/审计/duplicateFile）
  - Test: 候选与上传一致；文件名/虚拟路径；空模块/超限/解析失败；服务 40401；审计含 source 且无 token；重复文件判定
  - Refs: REQ-AF2, REQ-AF4
- [x] **T-AF5** 复用 commit/cancel 的端到端集成测试（mock Apifox）：导入→提交→工具可查；覆盖/重名/幂等；鉴权/权限
  - Test: 全链路；重复 commit；deselected；缺 token；上游异常；token 泄漏扫描
  - Refs: REQ-AF3, REQ-AF4

## Phase AF3: 验证与收尾

- [x] **T-AF6** MySQL/PostgreSQL 双库测试、既有导入回归、真机验证（保留 Apifox 项目 9191073 模块 9120425 读取 67 条并本地 commit）
  - Test: 真机只读验证；本地落库/清理记录；`./harness/verify-spec.sh`、CI 卡口
  - Refs: REQ-AF2, REQ-AF3, REQ-AF5
- [x] **T-AF7** 归档 015 说明、更新 001 索引与实现记录（提交/PR 待用户确认）
  - Refs: Success Criteria

## Verification Checklist

- [x] 所有 Tasks 完成
- [x] REQ-AF1~REQ-AF5 Acceptance Criteria 验证通过
- [x] 无 token/凭据入库；Apifox 无写入副作用；文档与实现一致
