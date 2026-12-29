# Derived Requirements: 阶段 2：变更审批与分层配置（010-approval-config）

> Related: [design.md](./design.md) · 父 [001](../001-backend-scope/README.md) · 依据：接口稿 §5.10/§5.12、DB §5/§8.11/§8.13/§12、A25。

## Derived Requirements

### REQ-A1: 草稿式提交与 R1~R5（P2）

**User Story**: 用户提交变更不会立即生效，审批前旧数据保持不变。

**Acceptance Criteria**:
1. GIVEN `APPROVAL` 模式 + USER WHEN `POST /change-requests` THEN 支持 `SERVICE/TOOL × CREATE/UPDATE/DELETE`；提交时按直改同款校验；草稿不入对象表（R1）。
2. GIVEN 同目标有 PENDING（R2）或父服务有 PENDING（R3）THEN `40002` + `data.existingRequestId`；GIVEN `baseVersion` 与当前不符（R5）THEN `40901` + `data.current`；GIVEN 非法组合/`PROMPT`/`RESOURCE` THEN `40001`。
3. GIVEN `SIMPLE` 模式 WHEN USER 调用审批接口 THEN `40300`；ADMIN+ 可直改；`dedup_key` 按 A3 生成；终态释放为 `D:<id>`。

**Priority**: P2

### REQ-A2: 批准/驳回/撤回与并发（P2）

**User Story**: 两个审批人不能重复生效；批准原子、可回滚。

**Acceptance Criteria**:
1. GIVEN 两审批人同时批准 THEN CAS 仅一个成功；另一个 `40901` 且对象无二次变更、无重复通知；批准先 CAS 再复验 R5/名称占用，失败整体回滚回 PENDING。
2. GIVEN 批准 CREATE/UPDATE/DELETE × SERVICE/TOOL THEN 原子应用（版本+1/新建 version=0/工具保留 enabled/服务级联删除/`***` 保留）；返回 `appliedObjectId/appliedAt`；`targetMissing` 时 `40901`。
3. GIVEN 驳回 THEN `comment` 必填、对象零变更；GIVEN 撤回 THEN 仅 requester 且 PENDING；终态后再操作 `40003`；审批详情对所有人掩码敏感值；`mine` 仅本人、列表仅 ADMIN+。
4. GIVEN 事务提交 THEN 按 A12 产生 `REQUEST_*`/`OBJECT_*` 通知事件（011 异步扇出）；审计 `REQUEST_SUBMIT/APPROVE/REJECT/WITHDRAW`。

**Priority**: P2

### REQ-A3: 11 个配置键、生效链与热生效（P2）

**User Story**: 管理员可安全修改策略配置；租户可覆盖全局；不合法的值被拒。

**Acceptance Criteria**:
1. GIVEN `GET /configs` THEN 返回 11 键的 `{key,valueType,defaultValue,globalValue,tenantValue,effectiveValue,editable}`；仅 ROOT/SUPER_ADMIN；未配置时 effective=default。
2. GIVEN `PUT /configs` WHEN 未知 key/类型不符/越界/空/超 50/重复 THEN `40001`；`scope=GLOBAL` 非 ROOT → `40300`；`scope=TENANT` 需 ROOT/SUPER_ADMIN；整批事务；返回生效值。
3. GIVEN 保存成功 THEN `uk_config` upsert、`value_type` 正确、审计 `CONFIG_UPDATE`、缓存失效 + Redis 广播、热生效（`change_mode`/`file_interface_enabled`/`upstream_timeout_ms`/`artifact.*` 等立即用于新请求）；JWT/通知 expire/产物 expires 不回溯；租户覆盖全局。
4. GIVEN 11 键范围 THEN 与 design 表逐项一致（ttl 5..43200、timeout 500..19000、ttl_hours 1..720、url_ttl 1..1440 等）；`artifact.cleanup_cron` 用 Spring CronExpression 校验。

**Priority**: P2

## Success Criteria

- [ ] REQ-A1~REQ-A3 通过；R1~R7 逐条用例；六种 target×action 组合全覆盖
- [ ] 配置 11 键范围/类型/覆盖/热生效/审计全绿；`./harness/verify-spec.sh` exit 0
