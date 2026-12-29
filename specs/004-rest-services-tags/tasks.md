# Tasks: 管理面 REST：首页、服务、服务批量、标签（004-rest-services-tags）

> Related: [requirements.md](./requirements.md) · [design.md](./design.md) · 父 [001](../001-backend-scope/README.md)

## Implementation Strategy

- 方法：按 DTO → Mapper → Service → Controller 的顺序 TDD；字段校验与错误码对照 design.md。
- 所有写操作走 design.md R1~R10；权限在 009 接入（本 spec 先按 dev 固定主体跑通）。
- 验证：MockMvc/RestAssured 集成测试，MySQL 8.0.36 + PG 16；审计断言；软删/租户/乐观锁复用 002/003 固件。

## Phase S1: 首页

- [x] **T-S1** overview + traffic（含方言时间桶 SQL、空桶补 0、范围校验）
  - Test: 默认 7 天；边界 7d/90d；非法 `40001`；两库结果一致
  - Refs: REQ-S1

## Phase S2: 服务

- [x] **T-S2** `ServiceInput/AuthParamInput` 校验（名称/简称半角单位/URL/标签/鉴权参数），`@Sensitive` 出参
  - Test: 各字段非法 `40001` 列全；重名 `40002`；`***` 读回与写回保留；`NULL`/`''` 区分
  - Refs: REQ-S2
- [x] **T-S3** `POST/GET/PUT/DELETE/PATCH` 服务 + options + 级联删除
  - Test: version 乐观锁 `40901`+current；PUT 整表替换 authParams；DELETE 级联工具/参数/关联；服务 URL 改动不影响工具
  - Refs: REQ-S2
- [x] **T-S4** `test-connection`（GET 外发、Cookie/Header/Query 注入、`***` 解析、5s、不跟随、4KB 预览）
  - Test: 200/204/4xx/5xx 均 reachable；超时/DNS `reachable:false`；不产生日志密文
  - Refs: REQ-S2

## Phase S3: 批量

- [x] **T-S5** `batch/enable|disable|delete|tags`（逐项独立事务、20001、`items[{id,version}]`、汇总审计）
  - Test: 部分成功形状；版本失配 `currentVersion`；空/超 200；`add` 幂等
  - Refs: REQ-S3

## Phase S4: 标签

- [x] **T-S6** 标签 CRUD + serviceCount + version + 删除解绑
  - Test: 重名 `40002`；版本失配 `40901`；删除后关联清空、服务版本 +1
  - Refs: REQ-S4
- [x] **T-S7** `tags/rename` 合并算法（空/非空 tagIds、新名已存在/不存在、新建分支）
  - Test: 返回 `{tag,created,mergedTagIds,affectedServiceCount}`；无重复关联；冲突回滚；两库一致
  - Refs: REQ-S4

## Phase S5: 审计与回归

- [x] **T-S8** 审计动作接线（R9）+ 汇总审计 + `detail_json` 白名单；test-connection 不落敏感
  - Test: 每个写接口一条审计；批量一条汇总；无鉴权值/URL 凭据
  - Refs: REQ-S2, REQ-S3, REQ-S4

## Verification Checklist

- [x] 19 个接口均实现，字段与错误码逐条对照 design.md
- [x] 所有 tasks 完成；REQ-S1~REQ-S4 通过；`./harness/verify-spec.sh` exit 0
