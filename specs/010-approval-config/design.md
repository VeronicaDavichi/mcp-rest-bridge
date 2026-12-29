# Design: 阶段 2：变更审批（草稿式）与分层配置（010-approval-config）

> 父 [001](../001-backend-scope/README.md) · 依赖 [004](../004-rest-services-tags/README.md)、[005](../005-rest-tools/README.md)、[009](../009-auth-tenants-users-apikeys/README.md) · 依据：接口稿 §5.10/§5.12、DB §5/§8.11/§8.13/§12、A25/C4/C16。

## 目标与范围

**9 个接口**（变更申请 7 + 配置 2）+ 审批不变量 R1~R7 + 草稿 schema + `dedup_key`/CAS + 11 个 page-managed 键的校验/生效链/缓存失效/审计。权限：`APPROVAL` 模式下 USER 可提交/查看/撤回；ADMIN+ 审批；管理员在两种模式下都可直改（DB §19 #3）。

## 决策（A1~A14）

| # | 决策 |
| --- | --- |
| A1 | 支持 `targetType ∈ {SERVICE, TOOL}`；`PROMPT`/`RESOURCE` 为死值 → `40001`「目标类型暂不支持」；`action ∈ {CREATE, UPDATE, DELETE}`。 |
| A2 | **草稿 schema**：`draft` 对 SERVICE 为 `ServiceInput`（004），对 TOOL 为 `ToolInput`（005）；`DELETE` 无 draft（必须省略/null）。**提交时**按对应直改接口同一校验器校验；PUT 草稿里的 `***` 按目标当前值解析校验（CREATE 传 `***` → `40001`）。 |
| A3 | `dedup_key`：CREATE → `C:<TYPE>:<name_norm>`；UPDATE/DELETE → `P:<TYPE>:<targetId>`；任一终态（APPROVED/REJECTED/WITHDRAWN）→ 同事务改为 `D:<requestId>` 释放唯一键；唯一索引 `uk_request_dedup(tenant_id,dedup_key)`。CREATE 的 `name_norm` 取 draft.name；`target_name_norm` 写入同值；UPDATE/DELETE 写目标当前 `name_norm`。 |
| A4 | **R2**：同目标已有 PENDING → `40002`（`data={existingRequestId}`）；**R3**：TOOL 提交时父 SERVICE 有 PENDING → `40002`（`data={existingRequestId}`）；**R5**：UPDATE/DELETE 的 `baseVersion` 必须等于目标当前 `version` → 否则 `40901`（`data.current` = 目标当前快照）；**R4** 草稿只在提交时校验；**R1** 对象表在批准前不动；**R6** 留痕 + 通知；**R7** 批准 CAS。 |
| A5 | 提交字段：`{targetType, action, targetId?, parentServiceId?, baseVersion?, draft?}`：CREATE → `targetId` 必须缺省、`baseVersion` 必须缺省、TOOL 必带 `parentServiceId` 且 `draft.serviceId==parentServiceId`；UPDATE → `targetId` 必填、`baseVersion` 必填、`draft` 必填且 `draft.serviceId` 对 TOOL 等于目标 serviceId（或 `parentServiceId` 省略由服务端推导，给了必须一致）；DELETE → `targetId`+`baseVersion` 必填、`draft` 省略；TOOL 的 `parentServiceId` 服务端按目标推导，若传则必须一致。非法组合 → `40001`。 |
| A6 | **批准 CAS + 原子**：单事务内先 `UPDATE mcp_change_request SET status='APPROVED', reviewer_user_id=?, reviewed_at=?, review_comment=?, applied_at=?, applied_object_id=NULL, dedup_key='D:<id>' WHERE id=? AND status='PENDING'`；影响行 0 → `40901`（已处理/并发）；随后**复验**（R5 baseVersion 与目标存在性；CREATE 名称仍空闲，否则 `40002`）→ 应用变更（调用 004/005 同款领域方法，含版本+1、唯一/校验、审计）→ 回填 `applied_object_id` → 通知。任一步失败整体回滚（状态回到 PENDING、dedup 保持）。 |
| A7 | 应用语义：CREATE SERVICE/TOOL → 新建（`version=0`、新建工具 `enabled=true`、服务用 draft.enabled）；UPDATE SERVICE/TOOL → 整份替换（工具保留原 `enabled`；服务含 tags/authParams/`***` 语义；`version=baseVersion+1`）；DELETE SERVICE → 级联（004）；DELETE TOOL → 软删。 |
| A8 | 驳回 `{comment}`：comment 1..500 必填；`SIMPLE` 模式普通用户调审批接口 → `40300`；`APPROVAL` 模式 USER 只能读自己的申请（`mine`/`{id}` 本人）与撤回；ADMIN+ 可审批/查看全部。批准 `comment` 可选 ≤500。撤回：仅 requester 且 PENDING → WITHDRAWN + `D:<id>`，否则 `40901`/`40300`。终态不可再变更。 |
| A9 | `GET /change-requests`（审批中心）：ADMIN+；`status` 默认 `PENDING`；`targetType`/`action`/`requesterId` 筛选；分页 A；项摘要 `{id,targetType,action,targetId,parentServiceId,targetName,baseVersion,status,requesterUserId,requesterName,createdAt,reviewedAt,reviewerUserId,reviewerName}`；排序 `created_at DESC,id DESC`。 |
| A10 | `GET /change-requests/mine`：当前用户全部状态（可 `status` 筛选）；`mine` 路径须在 `/{requestId}` 之前匹配；`GET /{requestId}`：requester 本人或 ADMIN+，否则 `40300`；返回摘要 + `draft` + `targetCurrent`（当前目标快照，已删则 null）+ `targetMissing`；**敏感字段（服务鉴权/工具参数）一律 `***`（对审批人也掩码）**；`draft` 中的 `***` 保持 `***`。 |
| A11 | 可见性 A25：`SIMPLE` → 全租户可见；`APPROVAL` → USER 只能看到已批准数据（草稿式天然成立：未批准不在对象表）；审批接口按 A8；对象列表（004/005）无需额外过滤。 |
| A12 | **通知事件**（R6）：`REQUEST_SUBMITTED`（→ 本租户 ADMIN/SUPER_ADMIN/ROOT，排除申请人）、`REQUEST_APPROVED`/`REQUEST_REJECTED`（→ 申请人）；对象变更 `OBJECT_CREATED/UPDATED/DELETED`（→ 同租户可见用户，排除操作者；服务删除时每工具不单独发，仅 1 条服务事件 + 说明级联）。由 011 的 `NotificationService` 在事务提交后异步扇出；失败不回滚业务。 |
| A13 | 配置 **11 键**（表见下）；`GET /configs` 返回 `{items:[{key,valueType,defaultValue,globalValue,tenantValue,effectiveValue,editable}]}`；`PUT /configs` body `{items:[{key,value,scope:"GLOBAL"|"TENANT"}]}`；`items` 1..50、key 不重复；**白名单外 key → `40001`**；值按类型严格校验（JSON bool/number/string；字符串 "true" 不算 bool）→ `40001`；`scope=GLOBAL` 需 ROOT、`scope=TENANT` 需 ROOT/SUPER_ADMIN，否则 `40300`；整批事务、全成功或全失败；`mcp_config` upsert（`uk_config`）；审计 `CONFIG_UPDATE`（每条一项或一条汇总：一条汇总 `detail_json={keys:[...]}`，不含敏感——本表无敏感键）。 |
| A14 | 生效链 `TENANT > GLOBAL(scope=GLOBAL,tenant_id=0) > defaultValue`；`ConfigService.effective(tenantId,key)` 内存缓存 60s + Redis 广播 `mcp:config:invalidate`（002 ConfigCache）；PUT 提交后立即广播；无有效行时用 `defaultValue`；读取方：`access.change_mode`（审批/权限）、`auth.console_jwt_ttl_minutes`（登录时）、`mcp.file_interface_enabled`（006/007）、`mcp.upstream_timeout_ms`（007）、`log.retention_days`（清理）、`notify.retention_days`（写入创建时算 expire_at）、`import.max_file_mb`（005）、`artifact.*`（008）。**修改只影响新操作**（JWT 已签发不回溯、通知 expire_at/产物 expires_at 不回溯；开关类即时生效）。 |

## 配置键表

| key | 类型 | 默认 | 合法范围 / 枚举 | 作用 |
| --- | --- | --- | --- | --- |
| `access.change_mode` | ENUM | `SIMPLE` | `SIMPLE\|APPROVAL` | 审批/可见性（`SIMPLE` 为有意取舍，#21） |
| `auth.console_jwt_ttl_minutes` | INT | `10080` | `5..43200` | 登录 cookie/JWT 有效期（只影响新签发） |
| `mcp.file_interface_enabled` | BOOL | `true` | — | 方言上限 `2025-06-18`/`2025-03-26`（热生效） |
| `mcp.upstream_timeout_ms` | INT | `15000` | `500..19000` | 上游调用总超时（< 客户端 20s 硬上限） |
| `log.retention_days` | INT | `180` | `1..3650` | 调用日志保留（清理按租户生效值） |
| `notify.retention_days` | INT | `30` | `1..365` | 新通知 `expire_at` 计算 |
| `import.max_file_mb` | INT | `10` | `1..100` | 导入上传上限 |
| `artifact.size_warn_mb` | INT | `20` | `1..1024` | base64 告警阈值 + `url→blob` 大小上限（008） |
| `artifact.ttl_hours` | INT | `168` | `1..720` | 新产物 `expires_at` |
| `artifact.url_ttl_minutes` | INT | `15` | `1..1440` | 新签名 URL `exp` |
| `artifact.cleanup_cron` | STRING | `0 30 3 * * ?` | Spring `CronExpression` 合法（6 段） | 产物清理调度 |

- 校验失败字段路径 `items[i].value`；`key` 非白名单 `items[i].key`；`items` 空/超 50/重复 key → `40001`。
- `mcp_config.value` 存字符串（`String.valueOf`）、`value_type` 写 `INT/BOOL/ENUM/STRING`；`scope=GLOBAL` 写 `tenant_id=0`，`scope=TENANT` 写当前租户 id；保留 `created_at/updated_at/version`（version 仅自动 +1，不做 CAS）。
- `GET /configs` 的 `editable`：ROOT/SUPER_ADMIN 且（`GLOBAL` 仅 ROOT 可写）→ 简化：仅 ROOT/SUPER_ADMIN 可读，`editable=true`（GLOBAL 项对 SUPER_ADMIN 实际会 40300；`editable` 仍 true 表示可尝试？→ 定：`editable = 当前用户是 ROOT || SUPER_ADMIN`；GLOBAL 写入仍由 ROOT 限制在 PUT 校验）。
- 未配置时 `globalValue=null`、`tenantValue=null`、`effectiveValue=defaultValue`。`tenantValue` 仅当前租户行；全局行不写进 tenantValue。

## 请求/响应与错误

- `POST /change-requests` → `data={id,status:"PENDING",dedupKey? 不返回,baseVersion,createdAt}`；`40001`（组合/字段）、`40002`（R2/R3 带 `existingRequestId`）、`40901`（R5 带 `current`）、`40300`（USER 在 SIMPLE）、`40401`（目标不存在/跨租户）。
- `approve` → `data={id,status:"APPROVED",appliedObjectId,appliedAt}`；`40901`（CAS 失败/R5 复验失败）；`40002`（CREATE 名称被占）；`40003`（非 PENDING）；`40300`。
- `reject` → `data={id,status:"REJECTED"}`；comment 缺/空 `40001`；`40901`（CAS 0）；`40003`（非 PENDING）。
- `withdraw` → `data={id,status:"WITHDRAWN"}`；非本人 `40300`；非 PENDING `40901`/`40003`（定 `40901`）。
- 终态（APPROVED/REJECTED/WITHDRAWN）后再 approve/reject/withdraw → `40003`「申请已处理」。
- 审计：`REQUEST_SUBMIT/APPROVE/REJECT/WITHDRAW`（`detail_json={targetType,action,targetId,status}` 不含 draft 内容/敏感值）、`CONFIG_UPDATE`。
- 配置读：`GET /configs` 仅 ROOT/SUPER_ADMIN；`PUT` 需 ROOT/SUPER_ADMIN（GLOBAL 仅 ROOT）；`editable` 按上。
- 审批列表/详情在 `SIMPLE` 模式对 USER → `40300`；ADMIN+ 可用。

## 验收

- 不变量逐条：R1（批准前读旧值）；R2（同目标 PENDING → 40002 + existingRequestId）；R3（父服务 PENDING → 40002）；R4（提交才校验）；R5（提交 & 批准双校验 40901+current）；R6（审计+通知事件）；R7（两审批人并发只成功一个，另一个 40901 且无对象变更/无通知）。
- CREATE/UPDATE/DELETE × SERVICE/TOOL 六种组合：提交→批准→生效断言；`***` 保留；工具 enabled 保留；服务级联删除；`targetMissing`（审批前目标已被删 → 40901 或 40401？定：UPDATE/DELETE 批准时目标不存在 → `40901` + current=null）。
- 终态释放 `dedup_key` 后可重新提交；同事务失败回滚后仍可重试；`dedup_key` 唯一索引在并发提交时只有 1 个成功（另一 40002）。
- 配置：11 键非法范围/类型/未知 key → 40001；租户覆盖全局；热生效（7 天内可观察）；JWT/通知/产物不回溯；GLOBAL 仅 ROOT；审计；缓存广播；两库一致。
- 通知事件：提交→ADMIN 行（排除申请人）；批准/驳回→申请人行；对象变更→同租户除操作者；`APPROVAL` 下 USER 看不到未批准数据。

## 不做 / 后续

- 草稿箱服务端存储（前端本地，R4）；审批中对象锁定（仅 R5 兜底）；批准后撤回（Q5=不能）；审批意见模板；多级审批；`PROMPT`/`RESOURCE` 目标；用户级配置作用域；配置键热增减（白名单枚举写死）。
