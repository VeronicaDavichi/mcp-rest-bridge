# Derived Requirements: Apifox 双路真机验证（015-apifox-verification）

> Related: [design.md](./design.md) · 父 [001](../001-backend-scope/README.md) · 依赖 [004](../004-rest-services-tags/requirements.md)、[005](../005-rest-tools/requirements.md)、[009](../009-auth-tenants-users-apikeys/requirements.md)、[010](../010-approval-config/requirements.md)、[011](../011-notifications-admin-mcp/requirements.md)

## Derived Requirements

### REQ-A1: 两路导入 67 个管理面 REST 接口（P0）

**User Story**: 无论走旧 MCP 还是新 CLI，Apifox 里都能看到完整、可读的管理面接口文档。

**Acceptance Criteria**:
1. GIVEN 用户提供测试项目/权限与共同清单 WHEN 完成路 A 与路 B THEN 两模块各含 67 个管理面 REST 接口（核心 31 + 阶段 1 的 18 + 阶段 2 的 9 + 阶段 3 的 9），`METHOD+path` 无缺失/重复/错模块。
2. GIVEN 回读接口 THEN 模块根目录正确；POST/PUT JSON 的 `requestBody` 为 JSON 字符串且含 `type:"application/json"`、`jsonSchema`、`required`、`examples`；抽样鉴权、分页/信封、错误码说明与 004/005/009~011 一致。
3. GIVEN 使用 005 的工具配置导出 WHEN 导入 THEN 不得作为管理面 67 接口的输入（A2 定案）。

**Priority**: P0

### REQ-A2: 两路建立阶段 0 冒烟用例（P0）

**User Story**: 接口文档之外，两路都能把同一批用例写进 Apifox 并可读回。

**Acceptance Criteria**:
1. GIVEN 冻结的阶段 0 用例清单 WHEN 两路创建 THEN 各模块用例数一致；阶段 0 核心 31 接口每接口 ≥1 条，含认证/401、403、400、409、幂等代表用例；名称带 `[verify]` 前缀。
2. GIVEN 路 A WHEN 建用例 THEN 使用 Apifox MCP 工具 schema，不猜字段；GIVEN 路 B WHEN 建用例 THEN 先 `cli-schema` 校验再创建；两路回读的挂接 endpoint、步骤/断言与清单一致。
3. GIVEN Apifox AI 写入被权限拦截 THEN 按 A6 由用户启用 AI 编辑权限或改用 AI 分支，不绕过控制；受阻时记录原因而非伪造通过。

**Priority**: P0

### REQ-A3: 两路结果一致且可对比（P0）

**User Story**: 两条导入路径产生同一份契约，不出现“一路全、一路缺”。

**Acceptance Criteria**:
1. GIVEN 两模块读回 THEN 以 `METHOD+path` 对比 67/67 一致；用例按清单对比无缺失；允许 ID/排序差异。
2. GIVEN 对比发现差异 WHEN 收尾 THEN 每项有修复记录或明确遗留（原因、影响、负责人）；样例接口已回读且请求体/参数/示例非空。
3. GIVEN 证据归档 THEN 含两路读回清单、模块/root/接口/用例 ID、对比报告；可复核。

**Priority**: P0

### REQ-A4: 真机执行与如实汇报（P1）

**User Story**: 环境允许时用 Apifox 真正跑用例；做不到时不虚报。

**Acceptance Criteria**:
1. GIVEN 测试后端可达且有 runner/CLI 执行能力 WHEN 执行 THEN 跑阶段 0 冒烟并保存报告；通过/失败如实记录，失败附原因与请求证据。
2. GIVEN 环境不能执行（缺 base URL/数据/runner 等） WHEN 汇报 THEN 写明 `import/readback verified, execution not run` 及缺项，不得写“测试通过”。
3. GIVEN 仅导入完成 WHEN 更新 001 THEN 记录实际状态与下一步，不以“已导入”冒充“已执行”。

**Priority**: P1

### REQ-A5: 安全、可重复与清理（P0）

**User Story**: 真机验证不把 token 写进仓库，也不污染用户现有 Apifox 资产。

**Acceptance Criteria**:
1. GIVEN 使用 DSH 的 apifox 连接/CLI token WHEN 执行与取证 THEN 凭据只经环境/登录态，不出现在仓库、日志、报告或 spec；报告中的 `Authorization`/cookie 脱敏。
2. GIVEN 只在用户批准的测试项目/模块写入 WHEN 操作 THEN 不触碰生产/原有资产；重跑按 method+path/名称更新，不重复创建；AI 编辑权限/分支按 A6。
3. GIVEN 验证结束 WHEN 收尾 THEN 保留或删除由用户决定；只清理本次 `[verify]` 资产，记录 module/endpoint/case ID 与清理结果。

**Priority**: P0

## Success Criteria

- [ ] 用户已提供 A10 环境；未提供前不执行、不调用 Apifox 写入、状态保持 planned
- [ ] REQ-A1~REQ-A5 通过；两路 67/67 接口与用例清单读回一致，证据脱敏；`./harness/verify-spec.sh` exit 0
