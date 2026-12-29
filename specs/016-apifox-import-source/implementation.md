# Implementation: Apifox 项目/模块导入源（016-apifox-import-source）

> Related: [design.md](./design.md) · [requirements.md](./requirements.md) · [tasks.md](./tasks.md)

## 背景与方向修正（2026-12-29）

- 用户澄清 Apifox 集成的原意是：**支持从 Apifox 某项目/某模块读出接口，直接作为工具导入**；不是把本系统管理面接口反向导入 Apifox 做验证。
- 015「Apifox 双路真机验证」已归档；其 015 未提交文档改动已按用户要求回退。**Apifox 验证项目 `mcp-rest-bridge-verify`（projectId=9191073）及两个模块/验证数据保留**（用户确认），作为本功能的真实读取源。仓库内无前端源码，本 spec 交付后端能力与接口契约，前端入口由前端团队按 `docs/前后端交互接口设计.md §5.4.4` 接入。
- 按用户后续要求，Java 包根由 `com.mcpbridge` 重命名为 `com.veronicadavichi.mcprestbridge`（`pom.xml` 的 `groupId`/`mainClass`、MyBatis XML namespace/resultType、测试包同步；历史 evidence 日志保留原输出不改写）。

## 实现结果（AP1~AP9）

| 决策 | 落地 |
| --- | --- |
| AP1/AP2 | `ApifoxApiClient` 只调 Apifox 开放 API：`GET /api/v1/user-projects`、`GET /api/v1/projects/{projectId}/modules`、`POST /api/v1/projects/{projectId}/export-openapi`；固定 `Authorization: Bearer`、`X-Apifox-Api-Version: 2026-05-28`、`X-Project-Id`、可选 `X-Branch-Id`；`X-Apifox-Access-Token` 优先、`MCP_APIFOX_ACCESS_TOKEN` 回退。 |
| AP3 | `POST /api/v1/services/{serviceId}/imports/apifox` 导出模块 OpenAPI（`scope.type=ALL`、`moduleId`、`oasVersion=3.0`）→ 现有 `ImportParser` → 返回 `ImportUploadResponse`；空模块拒绝；commit/cancel 完全复用 013。 |
| AP4 | `ApifoxController` 提供 `GET /api/v1/apifox/projects` 与 `GET /api/v1/apifox/projects/{projectId}/modules`；`branchId` 可选，作为 `X-Branch-Id` 透传。 |
| AP5 | 不新增表/迁移；`mcp_import_session.file_name=apifox-<pid>-<mid>[-b<bid>].json`、`file_path` 为 `apifox://projects/...` 虚拟标记；TTL/`fileSize`/`fileSha256`/`duplicateFile` 与 013 相同。 |
| AP6 | `IMPORT_UPLOAD` detail 增加白名单键 `source` / `apifoxProjectId` / `apifoxModuleId` / `apifoxBranchId`；token 不入审计。 |
| AP7 | 所有新接口 `requireWrite()`（控制台认证 + `RESOURCE_WRITE`）；`AUTH` 由现有 `/api/v1/**` 过滤器处理。 |
| AP8 | 401/403/404/400/422 → `40001` 对应字段；429/5xx/网络/超时/重定向/非法响应/大列表 → `50002`；导出超限/空模块 → `40001` field `moduleId`；服务不存在 → `40401`。错误文案为受控中文，不回显上游 body/token。 |
| AP9 | `EnvProperties` 新增 `MCP_APIFOX_API_BASE_URL`（默认 `https://api.apifox.com`，校验绝对 http(s) URL、去尾斜杠、禁 userinfo/query/fragment）、`MCP_APIFOX_ACCESS_TOKEN`（可选 secret）、`MCP_APIFOX_TIMEOUT_MS`（默认 15000，500..60000）；`toString`/启动摘要不含 token；`.env.example` 与 `deploy/README.md` 更新。 |

## 主要文件

新增：

- `backend/src/main/java/com/veronicadavichi/mcprestbridge/modules/apifox/client/ApifoxApiClient.java`
- `backend/src/main/java/com/veronicadavichi/mcprestbridge/modules/apifox/client/ApifoxApiException.java`
- `backend/src/main/java/com/veronicadavichi/mcprestbridge/modules/apifox/service/ApifoxService.java`
- `backend/src/main/java/com/veronicadavichi/mcprestbridge/modules/apifox/controller/ApifoxController.java`
- `backend/src/main/java/com/veronicadavichi/mcprestbridge/modules/apifox/dto/{ApifoxProjectView,ApifoxModuleView,ApifoxImportRequest}.java`
- `backend/src/test/java/com/veronicadavichi/mcprestbridge/modules/apifox/client/ApifoxApiClientTest.java`
- `backend/src/test/java/com/veronicadavichi/mcprestbridge/modules/apifox/service/ApifoxServiceTest.java`
- `backend/src/test/java/com/veronicadavichi/mcprestbridge/it/ApifoxImportIntegrationTest.java`
- `backend/src/test/java/com/veronicadavichi/mcprestbridge/support/MockApifoxServer.java`（共享 mock；`AbstractIntegrationTest` 统一注入其 base URL，避免为 Apifox 测试再起一个 Spring 上下文导致 Redis worker lease 冲突）

修改：

- `backend/src/main/java/com/veronicadavichi/mcprestbridge/modules/imports/{controller/ImportController.java,service/ImportService.java}`（新增 Apifox 导入端点；抽取公共建会话逻辑；commit/cancel 未改）
- `backend/src/main/java/com/veronicadavichi/mcprestbridge/config/{EnvProperties.java,StartupGuard.java}`
- `backend/src/main/java/com/veronicadavichi/mcprestbridge/infra/AuditDetails.java`
- `backend/src/test/java/com/veronicadavichi/mcprestbridge/config/StartupGuardTest.java`
- `backend/src/test/java/com/veronicadavichi/mcprestbridge/it/AuthPermissionIntegrationTest.java`
- `deploy/.env.example`、`deploy/README.md`、`docs/前后端交互接口设计.md`、`README.md`
- 规格：新增 016 目录；更新 `specs/001-backend-scope/README.md`、归档 015（`status: archived`）、修正 012/014 中指向 015 的 Apifox 引用。

## 验证记录

环境：Windows 工作区 + WSL Ubuntu；JDK 25.0.4.1 + Maven 3.9.16；MySQL 8.0.36 / PostgreSQL 16.16 / Redis 7.4（Testcontainers）。测试未修改 Apifox 数据。

### 1. 单元测试

命令（WSL）：

```bash
cd backend
JAVA_HOME=/home/veronica/tools/jdk25 PATH="$JAVA_HOME/bin:$PATH" \
  /home/veronica/tools/apache-maven-3.9.16/bin/mvn -B -ntp \
  -Dtest=StartupGuardTest,ApifoxApiClientTest,ApifoxServiceTest test
```

结果：**20 tests / 0 failures / 0 errors**。

- `StartupGuardTest` 11：Apifox 默认/私有化 URL 归一化/非法值/未知键/token 脱敏。
- `ApifoxApiClientTest` 7：固定头与 URL、导出请求体、状态映射（含 302/429/5xx）、大小上限、非法信封、超时/网络失败。
- `ApifoxServiceTest` 2：请求头 token 优先、env token 回退、缺失/非法 token 不触达上游。

### 2. 集成测试（新功能）

```bash
MCP_TEST_DB=mysql      mvn -B -ntp -Dtest=ApifoxImportIntegrationTest test
MCP_TEST_DB=postgresql mvn -B -ntp -Dtest=ApifoxImportIntegrationTest test
```

- MySQL：**5 tests / 0 failures / 0 errors**
- PostgreSQL：**5 tests / 0 failures / 0 errors**

覆盖：项目/模块真实 HTTP 出站（本地 mock）、导入会话落库/审计、虚拟路径、空模块、10MB 超限、缺 token/无效 ID/缺体、服务 40401、上游 401/403/404/400/500 字段映射、无 token 泄漏、请求头 token 与数字/字符串 ID、导入 commit 落为 2 个 Tool、重复导入 `duplicateFile=true`、cancel。

### 3. 鉴权矩阵

```bash
MCP_TEST_DB=mysql mvn -B -ntp -Dtest=AuthPermissionIntegrationTest test
```

结果：**4 tests / 0 failures**；新增验证：未认证 `GET /api/v1/apifox/projects` → 401/40100；USER 访问 Apifox 发现与导入 → 403/40300（先于上游调用）。

### 4. 真实 Apifox 验证（临时 live 测试，已删除）

临时测试（不提交）通过服务端 `MCP_APIFOX_ACCESS_TOKEN` 读取本机安全存储的令牌，真实调用 Apifox 并把 67 个候选导入 Testcontainers MySQL；Apifox 侧仅只读调用。

实测输出（summary，已脱敏）：

```text
LIVE_PROJECT_COUNT=3
LIVE_PROJECT=9191073 mcp-rest-bridge-verify
LIVE_MODULE_COUNT=3
LIVE_MODULE=9120425 mcp-rest-bridge-apifox-mcp
LIVE_FILE_NAME=apifox-9191073-9120425.json
LIVE_ITEM_TOTAL=67
LIVE_WARNING_COUNT=0
LIVE_SHA256_LEN=64
LIVE_COMMIT_TOTAL=67
LIVE_COMMIT_IMPORTED=67
LIVE_COMMIT_OVERWRITTEN=0
LIVE_COMMIT_FAILED=0
LIVE_DONE=OK
```

说明：真实项目 `9191073`（`mcp-rest-bridge-verify`）模块 `9120425` 含 67 个管理面接口；导出经 `ImportParser` 解析为 67 个 `TOOL` 候选，无警告、无失败；本地 commit 成功创建 67 个工具。临时测试文件随后删除，本地令牌/证据不进入仓库。

### 5. 规格与卡口

- `bash harness/verify-spec.sh`：16 个 spec 全部 PASS（含 015 archived、016 多文件）。
- `python3 backend/scripts/ci-gates.py` 与 `--self-test`：全部通过（迁移配对/方言/DDL/禁词/shell CR/密钥/spec skeleton）。
- 包重命名 `com.mcpbridge` → `com.veronicadavichi.mcprestbridge` 后重新编译、单测、集成测试与双库全量回归均通过。

### 6. 全量双库回归

```bash
MCP_TEST_DB=mysql      mvn -B -ntp verify
MCP_TEST_DB=postgresql mvn -B -ntp verify
```

- MySQL 8.0.36：**251 tests / 0 failures / 0 errors / 0 skipped**，BUILD SUCCESS（2026-12-29 23:08–23:12；含包重命名与 infra/artifacts 分层重构后的最终代码）。
- PostgreSQL 16.16：**251 tests / 0 failures / 0 errors / 0 skipped**，BUILD SUCCESS（2026-12-29 23:13–23:17）。
- 说明：首次全量运行发现新集成测试另起 Spring 上下文时与共享 dev 上下文争用 Redis `SNOWFLAKE_WORKER_ID=1`；已改为共享 `AbstractIntegrationTest` 的 mock Apifox 夹具（`MockApifoxServer`），复用同一上下文后全量通过。日志位于 ignored `backend/target/full-016-{mysql,pg}.log`。

### 7. 后续结构调整（按用户要求）

- **包根重命名**：`com.mcpbridge` → `com.veronicadavichi.mcprestbridge`；`pom.xml` 的 `groupId`/`mainClass`、MyBatis XML namespace/resultType、全部源码/测试包及规格文档同步更新；历史 evidence 日志保留原始输出。
- **`artifacts` 分层**：
  - `controller`: `ArtifactController`
  - `service`: `ArtifactService`、`ArtifactCleanupScheduler`、`ArtifactUrlSigner`、`BlobResolver`
  - `entity`: `ArtifactEntity`；`mapper`: `ArtifactMapper`（原有位置保持）
  - `dto`: `BlobFetchContext`、`FetchedBlob`
  - `security`: `HostResolver`、`PinnedDns`、`SsrfException`、`SsrfGuard`、`UrlBlobFetcher`
  - `storage`: `ArtifactStorage`、`LocalArtifactStorage`；`util`: `ArtifactFileNames`
  - 测试同步迁入 `artifacts.security`（SSRF/UrlBlobFetcher 及其测试保持同包以访问包级构造器）与 `artifacts.service`。
- **`infra` 分层**：
  - `controller`: `HealthController`
  - `service`: `AuditService`、`AuditBatchWriter`、`CleanupService`、`CleanupBatchExecutor`、`CleanupScheduler`、`ReadinessService`、`SnowflakeIdGenerator`、`WorkerLease`、`WorkerLeaseLifecycle`、`ClockStartupValidator`、`DatabaseStartupValidator`
  - `mapper`: `AuditLogMapper`、`CleanupMapper`、`DialectSqlMapper`
  - `dto`: `AuditEvent`；`entity`: `ArtifactCleanupRow`、`TrafficBucketRow`
  - `config`: `CleanupSqlSessionFactory`、`SoftDeleteInnerInterceptor`
  - `util`: `AuditDetails`、`ClockGuard`、`ClockMovedBackwardsException`
  - `context`: `TenantContext`
  - 测试同步迁入对应分层；`@MapperScan` 收敛为 `infra.mapper`；`ArtifactFileNames` 因跨层使用改为 public。
- 上述结构调整后重新编译并通过 MySQL/PostgreSQL 双库全量回归（各 251 tests / 0 failures）；`./harness/verify-spec.sh` 与 `ci-gates.py` 重新通过。

## 限制与后续

- 只读 Apifox：不创建/修改 Apifox 接口、用例或分支；不写回。
- 每次导入固定导出整个模块（`scope=ALL`）；按标签/目录/接口子集筛选未实现。
- 不支持按分支名解析：`branchId` 只接受数字 ID（可选，默认分支），分支名解析后续可加。
- 不持久化 token；无 OAuth/多账号授权管理；服务端 token 为单部署共享的可选回退。
- 无项目/模块列表缓存和分页；每次调用 Apifox。
- 前端来源选择 UI 不在本仓库（无前端源码）；后端 API 已按 `docs/前后端交互接口设计.md §5.4.4` 就绪。
- 验证项目 `mcp-rest-bridge-verify` 的验证模块/用例（含此前 015 创建的 67 接口 ×2、46 测试用例与 1 个探测套件）按用户要求保留在 Apifox，未清理；本功能只读取它们，不依赖其为唯一数据源。
