# GitHub Actions 真机 CI 证据（T-O7，Round 19）

> 仓库：`VeronicaDavichi/mcp-rest-bridge`（public）；工作流：`.github/workflows/backend-ci.yml`（`Backend CI`，id `472934272`）
> 时间：2026-12-29 20:22–20:35 Asia/Shanghai（12:22–12:35 UTC）
> 分支：`feat/012-deploy-ci-observability` → PR [#1](https://github.com/VeronicaDavichi/mcp-rest-bridge/pull/1)（OPEN，mergeStateStatus=CLEAN，待人工评审/合并）

## 1. 最终绿色运行（head `4a729b5a3f99133c62db9104be757a810d911150`）

| 事件 | Run | 结果 | Gates job | Test (mysql) | Test (postgresql) |
| --- | --- | --- | --- | --- | --- |
| `pull_request` | [52520871428](https://github.com/VeronicaDavichi/mcp-rest-bridge/actions/runs/52520871428) | **success** | success 8s | success 3m37s | success 3m41s |
| `push` | [52520864693](https://github.com/VeronicaDavichi/mcp-rest-bridge/actions/runs/52520864693) | **success** | success 6s | success 4m23s | success 2m49s |

- PR checks 最终全部为 `pass`（两个 run 的 gates/mysql/postgresql 共 6 项）。
- GitHub-hosted `ubuntu-latest` 上实际执行：Python 3.12 gates + `--self-test`、Temurin Java 25、Maven verify + Testcontainers `mysql:8.0.36` / `postgres:16`。
- 本提交为最终绿色验证提交（后续 docs/evidence 提交不改测试或 workflow）。

## 2. 首轮 CI 暴露的顺序依赖 flake 与修复

初始提交 `c970373273aac925c783a92e61ba5cf03e5c3556`：

| 事件 | Run | 结果 | 说明 |
| --- | --- | --- | --- |
| `push` | [52519700725](https://github.com/VeronicaDavichi/mcp-rest-bridge/actions/runs/52519700725) | success | gates + 双库全绿（mysql 3m52s / postgresql 3m25s） |
| `pull_request` | [52519719719](https://github.com/VeronicaDavichi/mcp-rest-bridge/actions/runs/52519719719) | **failure** | mysql 3m18s；postgresql 4m2s 通过；`ApplicationSmokeTest.fullContextBootsWithSeededSchemaAndAllFoundationBeans:47` 失败 |

失败断言（日志取自 run `52519719719`）：

```text
[ERROR] com.mcpbridge.it.ApplicationSmokeTest.fullContextBootsWithSeededSchemaAndAllFoundationBeans -- Time elapsed: 0.008 s <<< FAILURE!
expected: 3
 but was: 0
    at com.mcpbridge.it.ApplicationSmokeTest.fullContextBootsWithSeededSchemaAndAllFoundationBeans(ApplicationSmokeTest.java:47)
```

根因：该测试断言共享库中 `mcp_tag` 的 3 条种子数据仍在，但许多集成测试的 `@BeforeEach` 会执行 `DELETE FROM mcp_tag`；两次运行的 Surefire 测试类顺序不同（push run 中 smoke 在第 38 个类，PR run 中在第 47 个类，紧随清空 tag 的 `DashboardTrafficIntegrationTest`）。

修复：`4a729b5`（`fix(test): 消除 ApplicationSmokeTest 对共享 tag 状态的顺序依赖`）删除该重复且受共享状态污染的断言；种子标签内容仍由 `SchemaMigrationContractTest#assertSeedRows` 在独立干净数据库中严格断言（3 行：示例/内部/公开）。修复后 PR run `52520871428` 与 push run `52520864693` 均全绿。

## 3. 故意违规 PR（门禁红灯）

- PR [#2](https://github.com/VeronicaDavichi/mcp-rest-bridge/pull/2)（`DO NOT MERGE: negative CI gate test (012 T-O7)`；head `a3f4a2957964998812b5496645a7b505b678ee0a`；分支 `test/012-ci-negative`）
- 变更：仅新增一个不成对的 MySQL 迁移 `backend/src/main/resources/db/migration/mysql/V999__ci_negative_sample.sql`
- 结果：两个 run 均 **failure**，且失败发生在 gates job，测试 matrix 被跳过（符合预期）：
  - push run [52519822611](https://github.com/VeronicaDavichi/mcp-rest-bridge/actions/runs/52519822611)：gates failure；Test job skipped
  - pull_request run [52519902225](https://github.com/VeronicaDavichi/mcp-rest-bridge/actions/runs/52519902225)：gates failure；Test job skipped
- 失败日志摘录（run `52519822611`，`Run CI gates` step）：

```text
CI GATES FAILED: 2 violation(s)
[FAIL] sql-migration-pairing: mysql-only migration: V999__ci_negative_sample.sql
[FAIL] sql-migration-pairing: count mismatch: mysql=6 postgresql=5
##[error]Process completed with exit code 1.
```

- 验证后已关闭 PR #2（closedAt `2026-12-29T12:25:08Z`）、删除远端和本地 `test/012-ci-negative` 分支；PR 留下的评论记录了上述两个 run URL 与失败原因。run 记录仍可在 GitHub Actions 查询。

## 4. 本地等价校验

- `python backend/scripts/ci-gates.py --self-test` → `OK: ci-gates self-test passed`
- `python backend/scripts/ci-gates.py` → `OK: all CI gates passed`（含 `harness/check_spec.py`：15/15 spec 通过）
- `harness/verify-spec.sh` 在 WSL 中 exit 0
- `.gitattributes` 已随 `c970373` 提交；`git check-attr` 确认 `harness/verify-spec.sh` 的 `eol: lf`
- 本地验证前把 014 留下的 ignored `deploy/.env` 移至 `backend/target/deploy.env.local-backup`（CI clean checkout 不含 `.env`，提交物不含 `.env`）
