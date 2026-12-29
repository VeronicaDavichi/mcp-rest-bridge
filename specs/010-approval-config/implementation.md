# Implementation Notes: 阶段 2 变更审批与分层配置（010）

> [README](./README.md) · [design.md](./design.md) · [requirements.md](./requirements.md) · [tasks.md](./tasks.md)
>
> design 已接近预算，落地口径与验证记录单列本文件（与 006/007/008/009 同法）。

## 0. 文档摘要

| 文件 | 采用点 |
| --- | --- |
| docs/前后端交互接口设计.md | §5.10 变更申请 7 接口（R1~R7、草稿式、敏感掩码、CAS）、§5.12 配置 2 接口与白名单 |
| docs/数据库设计.md | §8.11 `mcp_change_request`（dedup/索引/物理保留）、§8.12 通知、§8.13 `mcp_config`、§12 配置键表、§15 清理 |
| docs/设计决策记录.md | A25（可见性）、C4/C16、B1（CAS） |

## 落地实现

### A. 配置（REQ-A3）

- **`ConfigRegistry`**：11 键的唯一白名单（key/类型/默认值/范围或枚举/Cron/是否允许 TENANT 覆盖）；`ConfigService` 的默认值表直接来自 registry。范围：`auth.console_jwt_ttl_minutes` 5..43200、`mcp.upstream_timeout_ms` 500..19000、`log.retention_days` 1..3650、`notify.retention_days` 1..365、`import.max_file_mb` 1..100、`artifact.size_warn_mb` 1..1024、`artifact.ttl_hours` 1..720、`artifact.url_ttl_minutes` 1..1440；ENUM `access.change_mode` = `SIMPLE|APPROVAL`；`artifact.cleanup_cron` 按 6 段 Spring `CronExpression` 校验。
- **`GET /api/v1/configs`**（ROOT/SUPER_ADMIN，`PermissionService.CONFIG_READ`）：返回 `{items:[{key,valueType,defaultValue,globalValue,tenantValue,effectiveValue,editable}]}`；未配置的 `globalValue/tenantValue=null`，`effectiveValue` 按 TENANT > GLOBAL > default 解析为**类型化 JSON 值**（INT 数字 / BOOL 布尔 / 其余字符串）；`editable = 可写 TENANT 或 GLOBAL`（当前即 ROOT/SUPER_ADMIN）。
- **`PUT /api/v1/configs`**（`CONFIG_WRITE_TENANT`；出现 `scope=GLOBAL` 再要求 `CONFIG_WRITE_GLOBAL`=ROOT）：先做权限判断（SUPER_ADMIN 提 GLOBAL → 40300，优先于值校验），再整批校验后写入；`items` 1..50、key 去重、未知键/类型不符（`"true"`/`"60"` 不算 BOOL/INT）/越界/枚举/cron/空值/scope 非法 → `40001`（field `items[i].value`/`items[i].key`/`items[i].scope`/`items`）；任一项无效整批不落库。合法项在同一事务内按 `uk_config` upsert：GLOBAL 写 `tenant_id=0`、TENANT 写当前租户；`value` 存字符串、`value_type` 写 `INT/BOOL/ENUM/STRING`、版本仅 `version+1`（不做 CAS）、保留 `created_*`。审计一条 `CONFIG_UPDATE`（`detail_json={keys:[...],count}`，无值/无敏感）；提交后（after-commit）失效本地缓存并 `mcp:config:invalidate` 广播；若含 `artifact.cleanup_cron` 同时调用 `ArtifactCleanupScheduler.reschedule()` 热替换下一次执行时间。返回更新后的同一 GET 结构。
- **热生效读取方**：
  - `access.change_mode` → 010 权限判断（`ConfigService.changeMode`）；
  - `auth.console_jwt_ttl_minutes`（009 登录）、`mcp.file_interface_enabled`/`mcp.upstream_timeout_ms`（006/007）、`artifact.size_warn_mb/ttl_hours/url_ttl_minutes/cleanup_cron`（008）沿用既有 `ConfigService` 读取（默认值/范围迁入 registry）；
  - `log.retention_days` → `CleanupScheduler` 调用新增 `CleanupService.cleanupExpiredOperationLogs(now, configService::logRetentionDays)`：按 `mcp_operation_log` 中现有 tenant 分组，逐租户用各自有效保留天数删过期行（旧无参 180 天方法保留给 002 契约测试）；租户覆盖/热生效不会互相影响；
  - `import.max_file_mb` → `ImportService.upload` 按租户有效值校验（消息「文件超过 {n}MB」）；`spring.servlet.multipart` 容器上限调为 100MB/102MB（配置允许的最大值），业务层仍按租户值拒绝；既有 >10MB 用例默认仍 40001；
  - `notify.retention_days` → `ConfigService.notifyRetentionDays`；011 的 `NotificationService` 创建通知时计算 `expire_at`（010 不写通知行，无读者可测）。

**口径**：`artifact.cleanup_cron` 是**唯一仅支持 GLOBAL** 的键（清理跨租户、单一调度，租户级 cron 无意义）；`PUT` 传 `scope=TENANT` → `40001 items[i].scope`。`notify.retention_days` 的通知写入由 011 消费。`ConfigService` 的读者仍对直接写库的越界值回退默认（GET 的 effective 同样回退 default）。

### B. 变更申请（REQ-A1/A2）

- **数据层**：`ChangeRequestEntity` + `ChangeRequestMapper`（BaseMapper + `ChangeRequestMapper.xml`）；`insertRequest` 按 `databaseId` 处理 MySQL JSON / PostgreSQL `CAST(... AS JSONB)`；`casApprove`/`casReject`/`casWithdraw` 单条条件更新并 `version+1`、终态把 `dedup_key` 改为 `D:<id>`。`draft_json` 对 DELETE 存 JSON `null`。
- **提交（R1~R5）**：`POST /api/v1/change-requests` 在 `TransactionTemplate` 内执行：组合校验 → 目标读取/R5 → draft 反序列化与**复用 004/005 校验器**（`ServiceService.validateDraft`/`ToolService.validateDraft`，`***` 按当前参数解析，CREATE 传 `***` 由校验器报 40001）→ R2/R3 → 插入。
  - 组合规则按 A5：CREATE 禁止 `targetId/baseVersion`（SERVICE 还禁止 `parentServiceId`）；UPDATE/DELETE 必填 `targetId/baseVersion`；UPDATE 必有 draft、DELETE 禁止 draft；TOOL CREATE 必带 `parentServiceId` 且 `draft.serviceId==parentServiceId`；TOOL UPDATE/DELETE 父服务由目标推导，显式 `parentServiceId` 必须一致；TOOL UPDATE 的 `draft.serviceId` 省略时由目标父服务补齐，给出则必须一致。`PROMPT/RESOURCE` → 40001「目标类型暂不支持」。
  - `dedup_key`：CREATE `C:<TYPE>:<nameNorm>`、UPDATE/DELETE `P:<TYPE>:<targetId>`；终态 `D:<id>`。R2：同去重键 PENDING → `40002 {existingRequestId}`；R3：TOOL 提交时父 SERVICE 有 PENDING → `40002 {existingRequestId}`；R5：`baseVersion != 当前 version` → `40901 {current:目标详情}`（脱敏视图）；目标不存在/跨租户 → `40401`。
  - **并发提交**：预检查之外依赖 `uk_request_dedup`；捕获 `DuplicateKeyException` 后（事务已回滚）按 dedup_key 查当前 PENDING 行返回 `40002 {existingRequestId}`，在 MySQL/PostgreSQL 上均不会因事务中止而失败。`dedup_key` 由 `target_name_norm` 规范化（≤120）生成。
  - `requester_name` 取 displayName（缺省 username）；`target_name_norm` 按 A3（CREATE 取 draft.name、UPDATE/DELETE 取目标当前名）。
- **批准（R7 + R6）**：`POST /{id}/approve`：
  1. 仅 ADMIN+（`CHANGE_REQUEST_REVIEW`）；`comment` 可选 ≤500；
  2. 先读申请：非 PENDING → `40003`；否则执行 CAS `... WHERE status='PENDING'`（同事务）；影响 0 行 → `40901`；
  3. 复验：UPDATE/DELETE 重新加载目标，目标缺失 → `40901 {current:null}`；版本不等于 `baseVersion` → `40901 {current:当前详情}`；CREATE 若名称已占用 → `40002`（004/005 的重复键 40901 在此映射为 40002）；
  4. 应用：CREATE → `create`（service.enabled 取 draft；tool 新建 `enabled=true`、version=0）；UPDATE → `update`（draft.version 归一为 `baseVersion`；tool 保留原 enabled；`***` 由 004/005 写回）；DELETE → `delete`（工具软删；服务级联并先取 `countActiveTools`）；全部在批准事务内，通过 004/005 领域方法写对象审计；
  5. 回填 `applied_object_id`，写 `REQUEST_APPROVE` 审计（detail `{targetType,action,targetId?,status}`），发布 `REQUEST_APPROVED` + `OBJECT_CREATED/UPDATED/DELETED` 事件；
  6. 任一步异常整体回滚（申请回到 PENDING、dedup 保持、无事件/无部分对象）。
  - **并发批准**：两个事务都先读 PENDING 时，一个 CAS 成功，另一个 CAS 0 行 → `40901`；若第二个在第一个提交后才开始，它读到终态 → `40003`（按错误表「终态后再操作」）。两种情况都只有一次对象写入、一条批准审计、各一条通知事件。重复批准/驳回/撤回终态 → `40003`。
- **驳回/撤回**：驳回 `comment` 必填 1..500，CAS → `REJECTED`，审计 `REQUEST_REJECT`、事件 `REQUEST_REJECTED`（含 comment）；撤回仅 requester 且 PENDING，CAS → `WITHDRAWN`，审计 `REQUEST_WITHDRAW`，不发通知；终态再操作 → `40003`。
- **查询**：
  - `GET /change-requests`：ADMIN+；`status` 默认 PENDING；可按 `targetType/action/requesterId` 过滤；`created_at DESC, id DESC`；分页 A（`PageResult`）；项为 A9 摘要（含 requester/reviewer 名字，reviewer 名由 `mcp_user` 查询）。
  - `GET /change-requests/mine`：当前用户全部状态，可选 `status`；返回摘要分页。
  - `GET /{id}`：requester 或 ADMIN+；返回摘要 + `draft`（敏感值掩码）+ `targetCurrent`（当前目标详情；不存在为 null）+ `targetMissing`。SIMPLE 模式下 USER 调用任何审批接口（提交/我的/详情/撤回）→ `40300`；APPROVAL 模式下 USER 可提交/查看本人/撤回，列表与批准/驳回仅 ADMIN+。
  - **敏感掩码**：SERVICE draft 的 `authParams[].value` 在 `sensitive` 为真/缺省且非空时置 `***`；TOOL draft 的 path/header/cookie/query/body 参数在 `sensitive` 为真/缺省且非空时置 `***`（与 `ToolViews` 缺省敏感规则一致）；已有 `***` 保持。`targetCurrent` 直接取 004/005 详情视图（同样掩码）。审批人同样看不到明文。存储的 draft 仍保留原值供批准写回；`***` 表示「沿用当前值」由 004/005 校验/写回逻辑处理。
- **审计**：`REQUEST_SUBMIT/APPROVE/REJECT/WITHDRAW` 一条，`source=CONSOLE`、actor 为当前操作者、`target_type=CHANGE_REQUEST`、`target_id=申请 id`、detail `{targetType,action,targetId?,status}`，不含 draft/敏感值；`AuditDetails` 白名单补 `action`。

### C. 通知事件与 011 交接（REQ-A2.4 / T-A6）

- 新增 `com.veronicadavichi.mcprestbridge.notifications`：`NotificationEvent`（type/tenantId/actorUserId/actorName/targetType/targetId/targetName/requestId/action/requesterUserId/requesterName/comment/cascadeToolCount/createdAt）、`NotificationPublisher.publish(event)`；010 落地时为临时 `RecordingNotificationPublisher`，**Round 10 起为 011 的 `NotificationService`（唯一 `NotificationPublisher`）+ 有界观察者 `RecordingNotificationPublisher`**。
- 010 发出：提交 → `REQUEST_SUBMITTED`；批准 → `REQUEST_APPROVED` + `OBJECT_CREATED|UPDATED|DELETED`（服务删除仅 1 条 OBJECT_DELETED，带 `cascadeToolCount`，不逐工具发）；驳回 → `REQUEST_REJECTED`（含 comment）；撤回不发。事件在**业务事务内**交给 publisher；默认记录器在 **after-commit** 才记录，故回滚的批准/提交不会产生事件（已测）。
- **交接给 011（Round 10 已落地）**：`NotificationService.publish(event)` 实现 `NotificationPublisher`，after-commit 先让 `RecordingNotificationPublisher` 同步记录（010 事件断言保持），再按 011 N2/N3 异步扇出 500 分块、模板、`notify.retention_days` 的 `expire_at` 落库；收件人（REQUEST_SUBMITTED→ADMIN+/排除申请人；APPROVED/REJECTED→申请人；OBJECT_*→同租户 ACTIVE 除操作者）、幂等/归属/清理与 010 审批事件联调测试见 011 `implementation.md`（`NotificationIntegrationTest`）。

## 口径 / 已知边界

- 终态 vs CAS：显式重复操作（先读到终态）→ `40003`；读到 PENDING 后 CAS 失败 → `40901`。并发场景第二个请求按到达时序可能命中其一；两者均无二次对象写入/通知。
- CREATE 名称占用的错误码在 010 批准路径映射为 `40002`（004/005 直改仍保持既有 `40901` 语义）。
- `targetName`：CREATE/UPDATE 取 draft.name 原文；DELETE 取 `target_name_norm`（DELETE 无 draft）。`targetCurrent` 对 CREATE 为 null、`targetMissing=false`。
- `requesterId` 列表过滤允许 `0`（dev 固定主体 userId=0）；其他 id 必须正数。
- APPROVAL 模式下 USER 直接调用 004/005 写接口仍按原权限 → `40300`；ADMIN+ 两种模式均可直改。
- 配置读取缓存仍为 60s + Redis 广播；`ConfigAdminService` 在提交后失效/广播，GET 直接查库。`artifact.cleanup_cron` 全局唯一并热重排；`notify.retention_days` 已由 011 消费（新通知生效、不回溯）；`import.max_file_mb` 的容器层上限固定 100MB（业务层按租户）。
- 不做：草稿箱服务端存储、审批中对象锁定（仅 R5 兜底）、批准后撤回、多级审批、`PROMPT/RESOURCE` 目标、用户级配置、动态配置键。

## 本轮验证

- 新增 12 个测试（3 个测试类）：
  - `ConfigIntegrationTest`（2）：11 键默认/类型/`editable`；未知键/类型/越界/枚举/cron/空/超 50/重复/scope/混批原子性；GLOBAL 与 TENANT 链、`value_type`、upsert 版本+1、`CONFIG_UPDATE` 审计无值；第二 `ConfigCache` 收到广播后重载；`log.retention_days` 按租户清理、`import.max_file_mb` 实拦上传、`artifact.cleanup_cron` 热重排。
  - `ChangeRequestIntegrationTest`（8）：CREATE SERVICE 的 R1/掩码/审计/事件/批准生效/终态 40003；UPDATE SERVICE/TOOL 的 `***` 保留、enabled 保留、R5 提交与批准双校验及回滚、R4 校验；DELETE SERVICE 级联+单事件+`cascadeToolCount`、DELETE TOOL、DELETE 带 draft 拒绝；R2/R3、驳回必填/撤回/终态/dedup 释放、CREATE TOOL 生效；CREATE 名称冲突回滚重试、targetMissing 40901 current=null；并发批准仅一成功且无重复事件；并发同名提交仅一 PENDING 且 existingRequestId 正确；列表/我的/筛选/分页/详情/非法组合。
  - `ChangeRequestAuthIntegrationTest`（2，JWT 上下文）：GET/PUT 配置的 ROOT/SUPER_ADMIN/ADMIN/USER 权限、GLOBAL 仅 ROOT、TENANT 覆盖与跨租户隔离、审计按角色；SIMPLE 下 USER 审批接口 40300、ADMIN 直改/列表；APPROVAL 下 USER 提交/本人可见/撤回/被驳回/审批人掩码/ADMIN 审批与列表/他人申请不可见/owner 校验/事件 actor+requester 字段。
- **MySQL 与 PostgreSQL 全量回归均 188 tests / 59 suites / 0 errors / 0 failures**。
- `./harness/verify-spec.sh`、`python harness/check_spec.py`、断链检查通过。
