# Tasks: Apifox 双路真机验证（015-apifox-verification）

> Related: [requirements.md](./requirements.md) · [design.md](./design.md) · 父 [001](../001-backend-scope/README.md) · 依赖 [004](../004-rest-services-tags/README.md)、[005](../005-rest-tools/README.md)、[009](../009-auth-tenants-users-apikeys/README.md)、[010](../010-approval-config/README.md)、[011](../011-notifications-admin-mcp/README.md)、[012](../012-deploy-ci-observability/README.md)

## Implementation Strategy

- 先等用户环境与许可并冻结共同清单；**两路独立导入到两个验证模块**，最后对比；不在未获许可时写 Apifox 或改 DSH profile。
- 路 A 先读样例再写（MCP 工具模式）；路 B 先 `cli-schema validate` 再写；两路都读回。
- 导入+读回必做；执行按环境能力，如实记录。证据脱敏，测试资产可清理。

## Phase A0: 环境与共同输入

- [ ] **T-A1** 向用户确认 A10：目标项目/区域、两个模块或分支、MCP 连接、CLI token、后端 base URL/租户数据、AI 编辑权限/runner、清理约定；冻结 `docs/apifox/openapi.json`（67 接口）与 `docs/apifox/cases/`（阶段 0 用例清单，含认证/负例代表），核对 method+path 与 002~011 一致
  - Test: 清单 67/67；用例覆盖阶段 0 核心 31 接口；无凭据/无 005 工具导出混入
  - Refs: REQ-A1, REQ-A2, A1/A2/A7/A10

## Phase A1: apifox-mcp 路线

- [ ] **T-A2** 在测试项目建/定位模块，读样例接口；用 Apifox MCP 工具导入 67 接口与阶段 0 用例；逐项回读模块/root/接口/用例 ID 与请求体结构
  - Test: 67/67；用例数=清单；请求体含 examples；模块归属正确；截图/JSON 留证（脱敏）
  - Refs: REQ-A1, REQ-A2, A3/A4/A8

## Phase A2: apifox-cli 路线

- [ ] **T-A3** 经批准安装/登录官方 `apifox-cli`（记录版本）；`import` 导入共同 OpenAPI 到另一模块；按 `cli-schema` 校验后创建用例；回读 67 接口与用例
  - Test: 模块归属/67；用例数=清单；`cli-schema validate` 通过；回读 ID 记录
  - Refs: REQ-A1, REQ-A2, A3/A5/A8

## Phase A3: 对比、执行与收尾

- [ ] **T-A4** 两路对比 67 接口与用例清单；若环境/Runner 可用则跑阶段 0 冒烟并保存报告；否则记录未执行及缺项
  - Test: 对比报告；每项差异有修复/遗留；执行报告或明确 `execution not run`
  - Refs: REQ-A3, REQ-A4, A8/A9/A11
- [ ] **T-A5** 脱敏归档 `docs/apifox/evidence/<日期>/`（用户确认是否入库）；清理/保留由用户决定；更新 001 的 U11 状态与真机记录；`check_spec`/verify 绿
  - Test: 无 token/cookie/密码；无生产改动；重跑幂等；`./harness/verify-spec.sh` exit 0
  - Refs: REQ-A5, A11/A12

## Verification Checklist

- [ ] 用户环境就绪前不执行；当前未写入 Apifox、未安装 CLI
- [ ] T-A1~T-A5 完成后，两路均 67/67 接口、用例清单一致；未执行项不伪装为通过
- [ ] `./harness/verify-spec.sh` exit 0
