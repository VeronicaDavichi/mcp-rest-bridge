# Design: Apifox 双路真机验证（015-apifox-verification）

> 父 [001](../001-backend-scope/README.md) · 依赖 [004](../004-rest-services-tags/README.md)、[005](../005-rest-tools/README.md)、[009](../009-auth-tenants-users-apikeys/README.md)、[010](../010-approval-config/README.md)、[011](../011-notifications-admin-mcp/README.md)、[012](../012-deploy-ci-observability/README.md) · 用户提供 Apifox 环境。
> 外部参考（2026-12-28 查阅）：[Apifox CLI 文档](https://apifox.com/apiskills/apifox-cli-terminal-api-client/)、[CLI 首次安装引导](https://apifox.com/apifox-cli-installation-guide.md)、[从 MCP 到 CLI+SKILL](https://apifox.com/blog/mcp-cli-skill/)。

## 目标与范围

完成 U11 的 **Apifox 导入 + 真机验证**，且**两条路都必须走通**：

- **路 A（旧）**：`apifox-mcp`——经 Apifox MCP Server 的工具创建/读回接口与用例（DSH 当前已有 `mcp-apifox` 连接）。
- **路 B（新）**：`apifox-cli`——官方 npm CLI（命令 `apifox`），OpenAPI 导入 + CLI 数据模型建用例 + 读回/运行。

两路共同目标：**67 个管理面 REST 接口文档**全部进 Apifox；**阶段 0 冒烟用例**建立并可读回；两路结果可对比；环境允许时执行用例并留证。

## 事实与现状（2026-12-28）

- DSH profile 已有 `mcp-apifox`（Streamable HTTP）连接，Apifox MCP 工具当前可用；**尚未调用任何工具、未确认其账号对目标项目的权限**；凭据不在本 spec 记录/复制。
- 本机 **未发现 `apifox-cli`**（PATH 与 npm 全局均无）；Node.js 已安装。CLI 以 npm 包 `apifox-cli` 发布（命令 `apifox`，Node ≥16）；token 存 `~/.apifox/config.toml` 或 `--access-token` 传入，必须视为密钥。
- 仓库**没有现成的管理面 OpenAPI 文件**；本 spec 要求在真机前生成/冻结共同输入。
- Apifox MCP 已确认的历史坑：`createHttpEndpoint` 的 `folderId` 是**模块根目录 id**（≠ `moduleId`）；POST JSON 的 `requestBody` 是 JSON 字符串，须含 `type:"application/json"`、`jsonSchema`、`required`、`examples`，**缺 `examples` 会导致 UI 请求体空白**。

## 决策（A1~A12）

| # | 决策 |
| --- | --- |
| A1 | **范围 = 67 个管理面 REST**（核心 31 + 阶段 1 的 18 + 阶段 2 的 9 + 阶段 3 的 9，001 口径）。不含 `/admin/mcp`、`/healthz`、`/readyz`、数据面 `/mcp`/`/sse`/`/messages`、产物下载；这些不冒充 REST 接口导入。 |
| A2 | **共同输入**（当前不存在，T-A1 建立）：`docs/apifox/openapi.json`（OpenAPI 3.1，67 个接口/操作）与 `docs/apifox/cases/`（用例清单，含 endpoint、请求、断言）。两路都从这份清单转换，**不各写一套口径**。若 Apifox 导入器对 3.1 有兼容缺口，允许用 3.0 兼容载体，但差异须记录并回读确认。**005 的 `/api/v1/tools/export` 是工具配置导出，不是本系统管理面 OpenAPI，不能拿来当输入。** |
| A3 | **验证-专用目标**：用户提供测试项目；在该项目下建两个独立模块（`mcp-rest-bridge-apifox-mcp`、`mcp-rest-bridge-apifox-cli`）或经用户同意的两个分支/项目；记录 projectId/moduleId/rootFolderId。**不写生产项目、不改现有资产**；两模块用同一套清单，便于对比，互不覆盖。 |
| A4 | **路 A（MCP）**：遵守 `apifox-api-sync` 技能——先 `listAccessibleProjects`/`getProjectSummary` 定位；**先读一个已存在且显示正常的同类接口照抄结构**（目标模块为空则只读参考同项目样本）；模块根目录 id 作 `folderId`；请求体按 A2 清单写入 `jsonSchema/required/examples`；用例按工具 schema 创建（不猜字段）；创建后逐项回读。若现有 `mcp-apifox` 指向非目标账号/项目，由用户提供测试环境 MCP 配置后再验；**不擅自改 profile/凭据**。 |
| A5 | **路 B（CLI）**：只用官方 npm `apifox-cli`（先 `apifox --version`、`--help`，记录版本；勿与同名第三方 Go CLI 混用）。装/登录须用户批准；token 经环境变量/`--access-token`/`login --with-token` 提供，**不回显、不入库、不进日志**。用 `apifox import` 导入 A2 的 OpenAPI 到目标模块（按 `--help` 确认模块映射/冲突策略）；用例按 `cli-schema get` → `cli-schema validate` → 创建的顺序，先验证再写入；`apifox endpoint list/get`、`test-case` 读回。README 示例命令以 `--help` 为准。 |
| A6 | **AI 写入权限**：CLI/MCP 的 AI 写入可能被 Apifox 的「外部 AI 编辑权限」拦截；由用户选择启用权限或使用 AI 分支/合并请求，**不绕过权限控制**。先确认写入范围，再批量写；本次接口名/用例名带 `[verify]` 前缀（或置于专用 `[verify]` 子目录）便于识别与清理。 |
| A7 | **用例范围**：阶段 0 核心 31 接口**每接口至少 1 条**（happy path 或参数校验），另加认证代表（`POST /api/v1/auth/login`/401，按环境与 009 可用性）、403、400、409、幂等代表；总数在 T-A1 冻结。阶段 1~3 的用例本轮只登记 backlog，不阻塞 67 接口文档验收。用专用测试租户；外部上游用 mock/echo，避免真实副作用。 |
| A8 | **读回/对比**：以 `METHOD + path` 为键；两模块都应 67/67、无重复、无缺失。逐类抽检参数、`requestBody`、`required`、`examples`、响应信封/示例、鉴权说明（登录/健康检查例外按 A1/契约）。用例按名称、挂接 endpoint、步骤/断言对比。允许 Apifox 内 ID/排序差异，不允许缺接口/缺用例/请求体空白；差异列明并修复或记录。 |
| A9 | **执行语义**：导入+读回是**必做**；执行用例在“用户提供可达的测试环境（base URL/租户数据/Runner 或 CLI 可运行）”时做。可用 CLI `apifox run`（或 Apifox Runner/其 MCP 执行能力）跑阶段 0 冒烟并取报告。**导入成功 ≠ 用例通过**；若环境不能执行，记录 `import/readback verified, execution not run`，不得写“测试通过”。 |
| A10 | **用户前置**：① Apifox 区域/私有化地址、projectId、建两模块（或分支）的权限；② 目标项目的 MCP 可用性（当前 `mcp-apifox` 是否可用）/测试环境 MCP 配置；③ CLI 的 API token；④ 测试后端可达的 base URL、租户/登录凭据/JWT、种子数据；⑤ 写入/AI 分支/runner/执行窗口许可；⑥ 是否保留验证模块与清理要求。缺项即停在 planned，**不猜环境**。 |
| A11 | **证据**：两路的导入输出/回读清单（脱敏）、模块/根目录/接口/用例 ID、示例接口原始结构、对比报告、执行报告（若有）、环境与 CLI 版本、时间、遗留问题。存 `docs/apifox/evidence/<日期>/`（脱敏后，由用户确认是否入库）；token/cookie/密码一律不出现。 |
| A12 | **可重复/收尾**：相同清单重跑要**更新而非重复创建**（按 method+path/名称先查再写）；失败保留现场并记录 Apifox 请求/错误；验证结束后由用户决定保留/删除两模块；删除仅限本次创建的 `[verify]` 资产，不触碰原有内容。 |

## 用户需提供（环境清单）

| 项 | 具体 | 用途 |
| --- | --- | --- |
| Apifox 目标 | 域名（apifox.com 或私有化）、projectId、可建 2 个模块/分支的权限、目标分支 | A3 |
| 路 A 连接 | 现有 `mcp-apifox` 是否指向该项目/账号；否则提供测试 MCP 配置（经用户批准） | A4 |
| 路 B 凭据 | `apifox-cli` 的 API token（环境变量传递）与安装/登录许可 | A5 |
| 后端测试环境 | 可达 base URL（CLI/Runner 能访问）、租户与登录凭据/JWT、种子数据、mock 上游 | A7/A9 |
| 写入/执行许可 | AI 编辑权限或 AI 分支、runner 是否可用、执行时间窗、清理/保留 | A6/A9/A12 |

## 两路执行步骤

**路 A（apifox-mcp）**

1. 定位 target project/module/root folder；读样例接口确认 `requestBody`/`parameters`/用例结构。
2. 按 A2 清单创建/更新 67 接口；写后回读接口列表与样例，记录 ID。
3. 按清单创建阶段 0 用例（继承刚才的 endpoint id），回读用例。
4. 若提供 Runner/执行能力，跑冒烟；否则只交导入/读回证据。

**路 B（apifox-cli）**

1. 确认版本与登录（`apifox --version`、`whoami`、`project list`）；记录 CLI 版本。
2. `apifox import` 导入 `openapi.json` 到目标模块；检查导入结果/模块归属。
3. 读用例 schema、用 `cli-schema validate` 校验；逐条/批量创建阶段 0 用例；回读。
4. 若环境/runner 可用，`apifox run` 跑冒烟并保存报告；否则只交导入/读回证据。

## 通过判据

- [ ] 两模块各 **67/67** 接口，`METHOD+path` 与 A2 清单完全一致，无重复/缺失/错模块。
- [ ] 两模块用例数一致且等于冻结清单；阶段 0 核心 31 接口每接口 ≥1；用例结构经对应工具的 schema 校验/可读回；无请求体空白。
- [ ] 接口样例回读含 `requestBody` 的 `type/jsonSchema/required/examples`；鉴权与响应信封/示例符合 004/005/009~011。
- [ ] 对比报告列出通过项与差异；两路均完成导入+读回；执行有报告或明确「未执行」。
- [ ] 凭据零泄露、未触碰生产、重跑不重复；证据路径与用户确认记录齐全。

## 不做 / 后续

- 自动发布文档、CI 中自动同步 Apifox、阶段 1~3 全量用例、性能/安全测试、把 MCP 协议方法导入 Apifox、修改业务接口以适配方便导入、为导入新增运行时 OpenAPI 依赖（springdoc 等）、未获用户许可的 profile/项目改动。
