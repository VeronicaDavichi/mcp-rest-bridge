# Tasks: 管理面 REST：导入会话（013-rest-imports）

> Related: [requirements.md](./requirements.md) · [design.md](./design.md) · 父 [001](../001-backend-scope/README.md) · 依赖 [005](../005-rest-tools/README.md)

## Implementation Strategy

- 先上传/解析器（3 版本 × 2 格式 + 参数/响应提取）→ 会话落库/TTL → commit 变更集与幂等 → DELETE 状态机。
- 复用 005 的 `ToolInput` 校验器与写入器；commit 的 CAS 闸门与事务必须一次写通。
- 验证：Testcontainers 双库 + 真实 multipart；并发 commit 两线程；005 导出文件往返。

## Phase I1: 上传与解析

- [x] **T-I1** multipart 上传 + 内容探测/解析（JSON/YAML、Swagger 2.0/3.0/3.1、安全 YAML、7 方法）
  - Test: 6 组合；不支持版本 `40001` 回显版本；>10MB/扩展名；非法内容
  - Refs: REQ-I1
- [x] **T-I2** 候选/参数/响应提取（名称清洗去重、candidateId、conflict/duplicatePathMethod、类型映射）
  - Test: 候选字段逐项；名称冲突/同服务 path-method；path params 派生规则；BLOB/JSON/formData 提取
  - Refs: REQ-I1
- [x] **T-I3** 会话落库 + 临时文件删除 + 30min TTL + `duplicateFile` + 审计
  - Test: 行/字段；文件已删；TTL 边界；审计只计数
  - Refs: REQ-I1

## Phase I2: commit

- [x] **T-I4** commit 变更集 + 校验 + 名称冲突（覆盖/失败/新建）+ 结果统计
  - Test: deselected/overrides；同服务覆盖保留 enabled/他服务 40002；failedItems；imported 含 overwritten
  - Refs: REQ-I2
- [x] **T-I5** CAS 幂等/并发 + 重放 + `commitResult` + 审计
  - Test: 重复/并发只落一次；回滚可重试；COMMITTED 重放；CANCELLED/EXPIRED/过期 40003
  - Refs: REQ-I2

## Phase I3: 放弃与往返

- [x] **T-I6** DELETE 状态机/幂等 + 导出→导入往返 + 双库回归
  - Test: PARSED→CANCELLED；重复删除 20000；COMMITTED 40003；005 导出文件往返还原
  - Refs: REQ-I3

## Verification Checklist

- [x] 3 接口完成；REQ-I1~REQ-I3 通过
- [x] 解析矩阵/幂等并发/往返/双库全绿；`./harness/verify-spec.sh` exit 0
