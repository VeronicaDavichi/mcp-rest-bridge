# MCP REST Bridge

把上游已有的 REST 服务包装成 **MCP Server** 供 AI 客户端调用，并附带中文管理控制台后端。

> 部署（Docker Compose / nginx）、健康检查、备份恢复、多实例与已知限制见 **[deploy/README.md](deploy/README.md)**；设计评审过程见 [`sessions/`](sessions/README.md)。

## 当前状态（2026-12-29 收口）

- ✅ **后端阶段 0~3 已交付**：规格 [001](specs/001-backend-scope/README.md)（总览）与 002~014、016 全部 `complete`；[015](specs/015-apifox-verification/README.md) 已归档（方向由 016 承接）。
- ✅ **管理面 REST 67 个接口**（核心 31 + 阶段 1 的 18 + 阶段 2 的 9 + 阶段 3 的 9）+ Apifox 导入源端点（016）+ `/admin/mcp`（10 工具）。
- ✅ **数据面 MCP**：三形态（`/mcp`、`/sse` + `/messages`）× 5 个协议版本；`2026-07-28` 自研并经 DSH 0.4.0-rc.1 真机验证（014）。
- ✅ **数据与配置**：18 张表；Flyway `V1~V5` 双方言（MySQL 8.0.36 / PostgreSQL 16.16）；env-only 30 键与 `mcp_config` 11 键分层。
- ✅ **真实集成**：DSH 0.4.0-rc.1 真机（014）；Apifox 项目/模块导入源（016，项目 `9191073` / 模块 `9120425` 实测 67 候选 / 67 导入）。
- ✅ **验证**：MySQL 与 PostgreSQL 双库全量各 **251 tests / 0 failures**；`harness/verify-spec.sh`、`backend/scripts/ci-gates.py`、`verify-one.sh 001-backend-scope` 通过；GitHub Actions 双库 matrix 与违规红灯在 012 留证。
- 🎨 **前端**：本仓库**不含前端工程源码**（由前端团队另行建设）；只保留 17 张蓝湖设计图、3 个 PSD 源文件与 14 个 SVG 图标。`deploy/frontend-dist/` 是部署占位页，正式部署替换为前端 dist。

## 快速开始

### Docker Compose 部署

前置：Docker 24+（含 compose v2）。步骤与必改项见 [deploy/README.md](deploy/README.md)。

```bash
cd deploy
cp .env.example .env
# 编辑 .env：至少替换全部 changeme（数据库/Redis 口令、MCP_JWT_SECRET、ROOT 初始口令）
docker compose -p mcp-rest-bridge -f docker-compose.middleware.yaml \
  -f docker-compose.yaml --env-file .env up -d --build
docker compose -p mcp-rest-bridge ps
```

入口：`http://<host>/`（nginx 80）；探活 `/healthz`、`/readyz`；管理面 `/api/v1/**`；MCP `/mcp`、`/sse`、`/messages`；管理面 MCP `/admin/mcp`。

### 本地构建与测试

前置：JDK 25、Maven 3.9.16、Docker（Testcontainers 跑 MySQL/PostgreSQL）。

```bash
cd backend
MCP_TEST_DB=mysql mvn -B -ntp verify
MCP_TEST_DB=postgresql mvn -B -ntp verify
```

### 规格与卡口

```bash
bash harness/verify-spec.sh                 # 全仓 spec 骨架
python3 backend/scripts/ci-gates.py         # CI 卡口（迁移成对/方言/DDL/禁词/密钥等）
bash harness/verify-one.sh 001-backend-scope
```

> `harness/verify-e2e.sh` 与 `harness/verify-visual.sh` 目前是**未集成桩**（exit 2），不参与后端验收，也不得改成 0 冒充通过；详见 [harness/README.md](harness/README.md)。

## 文档地图

| 位置 | 内容 |
| --- | --- |
| [`specs/`](specs/) | **实现真源**：001 总览 + 002~016 子 spec（design / requirements / tasks / implementation 与验收证据） |
| [`docs/`](docs/) | **v0.1 冻结设计基线（2026-10-23，历史设计输入）**：[设计基线](docs/设计基线.md)（红线 19 条 + 决策索引 + DoR）、[前后端交互接口设计](docs/前后端交互接口设计.md)、[MCP-Server对外接口设计](docs/MCP-Server对外接口设计.md)、[数据库设计](docs/数据库设计.md)、[数据库兼容性评估](docs/数据库兼容性评估.md)、[设计决策记录](docs/设计决策记录.md)、[管理面MCP设计](docs/管理面MCP设计.md) |
| [`stack-decision.md`](stack-decision.md) | 技术选型（后端已定案；前端 4 维仍标 `owner: 前端负责人`） |
| [`deploy/README.md`](deploy/README.md) | 部署、nginx 反代、健康检查、备份恢复、多实例、用户手册限制 |
| [`harness/README.md`](harness/README.md) | 验证脚本入口约定（verify-one / verify-spec / verify-e2e / verify-visual） |
| [`sessions/`](sessions/README.md) | 设计评审与定稿会话导出（52 轮） |

> ⚠️ **口径提示**：`docs/` 中部分旧计数/描述（62 接口 / 30 核心、env 27、V1~V4、旧 Apifox 同步方向等）与现状不一致，属于历史稿未全面回写；**实现与验收以 `specs/` 及 `implementation.md` 为准**，真实契约以代码与子 spec 为准。

### 规格索引

| 阶段/主题 | 规格 |
| --- | --- |
| 总览 | [001-backend-scope](specs/001-backend-scope/README.md) |
| 阶段 0 底座与管理面 | [002-backend-foundation](specs/002-backend-foundation/README.md) · [003-database-schema](specs/003-database-schema/README.md) · [004-rest-services-tags](specs/004-rest-services-tags/README.md) · [005-rest-tools](specs/005-rest-tools/README.md) · [013-rest-imports](specs/013-rest-imports/README.md) |
| 阶段 0 MCP 与产物 | [006-mcp-transports](specs/006-mcp-transports/README.md) · [007-mcp-tool-runtime](specs/007-mcp-tool-runtime/README.md) · [008-artifacts-ssrf](specs/008-artifacts-ssrf/README.md) |
| 阶段 1~3 | [009-auth-tenants-users-apikeys](specs/009-auth-tenants-users-apikeys/README.md) · [010-approval-config](specs/010-approval-config/README.md) · [011-notifications-admin-mcp](specs/011-notifications-admin-mcp/README.md) |
| 部署 / 真实客户端 / 导入源 | [012-deploy-ci-observability](specs/012-deploy-ci-observability/README.md) · [014-dsh-mcp-compat](specs/014-dsh-mcp-compat/README.md) · [016-apifox-import-source](specs/016-apifox-import-source/README.md) · [015 已归档](specs/015-apifox-verification/README.md) |

## 原始素材与设计稿

蓝湖项目：[mcp-rest-bridge](https://lanhuapp.com/link/#/invite?sid=qx0jnZtS)

| 位置 | 内容 |
| --- | --- |
| `ui_design/` | 设计稿 PSD 源文件：`首页与服务列表.psd`、`服务的创建与导入.psd`、`工具.psd` |
| `ui_design/svg/` | 14 个设计图图标 SVG（home / server / tools / 导入 / 编辑 / 保存 / 删除等） |
| `_work/lanhu/` | 17 张蓝湖原生图（PNG，1920×1080 或 800×540）+ `manifest.json`（含尺寸与来源 URL） |
| `_work/boards/`、`_work/preview/` | 画板裁剪图与 PSD 预览导出 |
| `_work/*.py` | 蓝湖抓取 / PSD 解析 / 画板裁剪脚本；`_work/spike/` 为技术选型探针（不进入运行时） |

**设计图覆盖**：17 张图对应阶段 0 的首页、服务列表/创建/导入流程、工具列表/编辑/参数/响应体，已全部收官（0 处要改）。校验、错误、失败态不进设计图，规则见 [`docs/设计决策记录.md`](docs/设计决策记录.md) **§6.7**；阶段 1~3 的登录、用户/租户、api-key、配置、审批、通知等页面尚无 mockup（见同稿 **§6.8**）。

## 遗留与不声明（非阻塞）

- **U11 后续**：NFR/SLO、压测、Prometheus/OTel、镜像发布流水线尚未做；012 已交付 health/CI/测试分层/备份/限制。
- **真实客户端**：仅 DSH 0.4.0-rc.1 已验证；Dify/Codex/OpenClaw/WorkBuddy 等后置，不宣称已验证。
- **前端**：前端工程与 UI E2E/视觉验证不在本仓库范围；Apifox 导入源的前端来源选择器由前端按 [`docs/前后端交互接口设计.md`](docs/前后端交互接口设计.md) §5.4.4 接入。
- **明确不做/二期**：`resources`/`prompts`、长连接上游、S3、OAuth/SSO、`stdio`、用户组、站外通知/推送、MRTR。
- **docs 历史稿**：`docs/` 与 `stack-decision.md` 的旧计数/旧待办未全面回写，以 `specs/` 与代码为准。

## 工作约定

1. **规格先行**：新主题先看 `specs/001-backend-scope/README.md` 的地图与相关子 spec；新 spec 用 LeanSpec 维护 frontmatter（状态、依赖、时间戳）。
2. **一个主题只留一个文件**：文件名不带版本号，小版本记在文首变更记录；不手工新建重复文档。
3. **验收不造假**：汇报完成附真实命令日志 + diff/stat + 退出码；`verify-e2e.sh` / `verify-visual.sh` 的 exit 2 保持原样，不能改写成绿。
4. **契约与真源**：实现口径以 `specs/**/design.md` 与 `implementation.md` 为准；`docs/` 为设计输入（v0.1 冻结）。
5. 沟通语言中文；结论先给，取舍直说。

## License

本项目采用 [MIT License](./LICENSE) 开源。

Copyright (c) 2026 wangjie
