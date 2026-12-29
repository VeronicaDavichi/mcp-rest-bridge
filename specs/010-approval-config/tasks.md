# Tasks: 阶段 2：变更审批与分层配置（010-approval-config）

> Related: [requirements.md](./requirements.md) · [design.md](./design.md) · 父 [001](../001-backend-scope/README.md)

## Implementation Strategy

- 先 `ConfigService`（11 键/生效链/缓存/审计），再 change-request 提交校验、CAS 批准、各 target×action 应用器、通知事件。
- 复用 004/005 的领域写入方法（同一校验/版本/审计/级联）；`dedup_key` 全程同事务维护。
- 验证：参数化 R1~R7、并发批准（两线程）、六种组合、配置热生效/越界；Testcontainers 双库。

## Phase A1: 配置

- [x] **T-A1** `ConfigRegistry`（11 键：类型/默认/范围/Cron 校验）+ `ConfigService`（生效链、60s 缓存、Redis 失效、类型解析）
  - Test: 全键默认/边界/越界；租户覆盖；热生效；缓存广播双实例
  - Refs: REQ-A3
- [x] **T-A2** `GET/PUT /configs`（权限/事务/upsert/审计/缓存失效）
  - Test: 未知 key/类型/越界/重复 → 40001；GLOBAL 仅 ROOT；审计；两库 upsert
  - Refs: REQ-A3

## Phase A2: 变更申请提交

- [x] **T-A3** `POST /change-requests`：组合校验、draft 复用 004/005 校验、`dedup_key`、R2/R3/R5、权限、错误 data
  - Test: 六种组合；R2/R3→40002+existingRequestId；R5→40901+current；并发提交唯一键只成一个
  - Refs: REQ-A1

## Phase A3: 审批与生效

- [x] **T-A4** 批准 CAS + 复验 + 六种应用器（调用 004/005 领域方法；`***`/enabled/级联/版本）
  - Test: 并发批准仅一成功；重复批准 40901；create 冲突回滚；appliedObjectId；targetMissing
  - Refs: REQ-A2
- [x] **T-A5** 驳回/撤回/终态/审批列表/我的申请/详情（掩码、targetMissing、权限）
  - Test: comment 必填；撤回仅本人；终态 40003；敏感 `***`；mine 仅本人；SIMPLE USER 40300
  - Refs: REQ-A2

## Phase A4: 事件与审计

- [x] **T-A6** 审计 `REQUEST_*`/`CONFIG_UPDATE` + 通知事件（`REQUEST_SUBMITTED/APPROVED/REJECTED`、`OBJECT_*`）→ 011 NotificationService（after-commit 异步）
  - Test: 事件对象/收件人/排除操作者；失败不影响业务；detail_json 无敏感
  - Refs: REQ-A2
  - 现状：`NotificationEvent`/`NotificationPublisher` 契约、事件字段与 after-commit 语义已测；**收件人扇出/`mcp_user_notification` 落库已由 011 T-AD3 的 `NotificationService` 实现并测试**（`RecordingNotificationPublisher` 保留为同步观察者，供 010 断言；见 011 `implementation.md`）。

## Phase A5: 回归

- [x] **T-A7** R1~R7 逐条 + 六组合 + 配置 + 两库回归；与 004/005/009/011 联调
  - Test: 全量用例；`./harness/verify-spec.sh` exit 0
  - Refs: REQ-A1, REQ-A2, REQ-A3

## Verification Checklist

- [x] 9 接口完成；REQ-A1~REQ-A3 通过
- [x] R1~R7、并发 CAS、11 键、热生效、审计全绿；`./harness/verify-spec.sh` exit 0（通知扇出交接见 T-A6/011）
