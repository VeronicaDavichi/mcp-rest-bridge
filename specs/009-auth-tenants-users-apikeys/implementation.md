# Implementation Notes: 阶段 1：认证、租户、用户与 api-key（009）

> [README](./README.md) · [design.md](./design.md) · [requirements.md](./requirements.md) · [tasks.md](./tasks.md)
>
> design 已接近 4,500 token 预算，落地口径与文档摘要单独放在本文件（不改变需求/决策表）。

## 0. 项目文档摘要

> `docs/` 当前为扁平目录；本 spec 采用：

| 文件 | 采用点 |
| --- | --- |
| docs/前后端交互接口设计.md | §5.7 认证与登录（4 接口）、§5.8 租户（4）、§5.9 用户（5）、§5.13 api-key（5）、§3.1 信封/分页、§4.1 权限与强制改密 |
| docs/数据库设计.md | §4 权限模型、§8.1~§8.4（租户/用户/api-key/范围）、§12.3~§12.4 配置缺省最严、§19 口径 |
| docs/设计决策记录.md | A 类 #1 强制改密、A5 密码策略、A6 api-key 格式、#18 验人、#19 cookie、#15/#16 租户与用户 |
| docs/设计基线.md | 错误码（40100/40300/40901/42301）、审计红线、租户隔离与 `***` 约定 |
| docs/MCP-Server对外接口设计.md | §7 api-key 作用域（`WHITELIST`）在 006/007 的消费口径 |

## 实现口径

- 登录与锁定：`tenantCode`/`username` trim 后小写；未知租户、停用/过期租户、未知用户、SSO 无密码均 `40100`；连续失败第 5 次即置 `locked_until=now+15min` 并回 `42301`（第 6 次即使密码正确也 `42301`）；锁过期后计数重算。失败审计与计数在独立事务提交后再抛错；未知租户无从定租户故不写审计。
- JWT：`sub` 为字符串、`tid` 为数值；校验 HS256 签名（constant-time）、`exp`、`sub/tid/role/jti`；**角色、状态、`mustChangePassword` 以 DB/60s 缓存为准**，忽略 token 的 `role`。cookie 优先、Bearer 等价；登出仅清 cookie（无黑名单）。
- 缓存：`UserStatusCache` 60s + Redis `mcp:auth:invalidate`（`{userId,tenantId}`）；用户变更按 userId、租户停用按 tenantId 失效；`UserStatusCache` 读取用户与租户状态。api-key 校验实时查库（token + 用户 + 租户），不依赖该缓存。
- AuthFilter 取代 002 的 `DevAuthFilter`：`dev` 所有路径固定主体；`jwt` 下 `/api/v1/**` 只认 JWT，`/mcp` `/sse` `/messages` 只认 `Authorization: Bearer mcp_...`（cookie/JWT 忽略），失败 401 `-32001`、跨源 `Origin` 403 `-32003`（JSON-RPC 错误体）；`jwt` 下未知路径不鉴权。CSRF 仅针对 **cookie 鉴权**的非安全方法：`Origin`（优先）或 `Referer` 的 authority 必须等于 `Host`，Bearer 免检。`mustChangePassword=true` 仅放行 `GET /auth/me`、`POST /auth/change-password`、`POST /auth/logout`，其余 `40003`。
- 权限：`PermissionService.can(Principal, Action, Target)` 为唯一入口；`RESOURCE_WRITE` 已接入 004/005/013 的全部写接口（服务/标签/工具/导入、test-connection 亦视为写权限）；列表/详情/curl-preview/导出不拦；`/tenants/**` 仅 ROOT；`/users` 读 ROOT/SUPER_ADMIN/ADMIN、写 ROOT/SUPER_ADMIN；api-key 管理他人仅 ADMIN+，本人可管自己的 key。
- 租户：`code` trim+小写后校验；`name` 规范化唯一；`expiresAt` 须晚于当前时间，PUT 显式 `null` 清空；PUT 传 `code` → `40001`；`version` 缺失/失配 → `40901`+`current`；停用默认租户 `40300`；停用触发该租户用户缓存失效；带 `adminUsername+adminPassword` 同事务建 SUPER_ADMIN（`must_change_password=1`）。
- 用户：`username` 规范小写；`role` 仅 ADMIN/USER；未给密码时 12 位 CSPRNG 临时密码只随创建/重置响应返回一次；ROOT 不可改/停/重置；自己改角色或停自己 `40003`；停用同事务禁用其全部 api-key；重置清锁定并置强制改密；SSO 重置/改密 `40003`；用户更新不做 version 校验但每次 `version+1`。
- api-key：缺省 90 天；`neverExpires=true` 与 `expiresAt` 互斥；token = `mcp_<tenantId base36>_<base62(32B)>`，`token_prefix` 为 `mcp_<base36>_`+随机段前 4 字符；库存 SHA-256；列表只返回 `tokenPrefix`。`ALL` 不写范围表且 `serviceIds` 必须为空；`WHITELIST` 整表替换、空允许（无可见服务）、serviceId 必须存在且同租户（否则 `40300`）；删除为软删（`deleted_seq=id` 且 `status=DISABLED`）；`last_used_at/ip` 经 `mcpAsync` 异步更新。
- Root 引导：仅 `jwt` 且无未删 ROOT 时读取 `MCP_ROOT_INIT_PASSWORD`；缺失或不满足密码策略 → 拒启；已有 ROOT 忽略 env；`dev` 跳过。创建 `root`（tenant 1、ROLE、`must_change_password=1`、BCrypt cost 12）。
- 配置读取：本期只实现 `auth.console_jwt_ttl_minutes`（默认 10080）与 `access.change_mode`（默认 SIMPLE）的 `TENANT > GLOBAL > default` 只读解析（复用 002 `ConfigCache`）；配置写入与其余键归 010。
- 已知边界：`/artifacts/**` 签名鉴权在 008；`/mcp` 的协议/路由在 006（本期只提供 AuthFilter 的 api-key 认证与错误形状）；`RESOURCE_WRITE` 在 `APPROVAL` 模式下对 USER 的放行归 010；`access.change_mode` 本期只读展示、不改变权限判定。
- 稳定化：修复 002 `WorkerLease` 在应用上下文关闭/测试上下文暂停、Redis 连接工厂已停止/正在停止（`has been STOPPED` / `is STOPPING`）时的误判（不再将该情形记为租约丢失并触发重复关闭）；`WorkerLeaseLifecycle.destroy()` 先置关闭标记。根因是 Spring Framework 7 测试上下文缓存默认 `ON_CONTEXT_SWITCH` 暂停非活动上下文，共享 dev 上下文的租约在暂停期间无法续期，超过 30s TTL 后恢复即被判定丢失并关闭；测试资源 `spring.properties` 设 `spring.test.context.cache.pause=never` 后两库全量回归全绿。

## 自动化验证

- 新增 `AuthUnitTest`（密码策略/临时密码、api-key 格式/前缀/哈希/租户解析、JWT 签名/篡改/过期/换密钥）、`RootBootstrapperTest`（缺 env/弱密码拒启、已有 ROOT 忽略 env、dev 跳过、创建参数）。
- 新增 JWT 全链路测试：`AuthLoginIntegrationTest`（cookie 属性/登出、锁定与恢复、JWT 缺失/篡改/过期/错租户/角色以 DB 为准、强改密白名单与改密、CSRF、配置 TTL/accessMode）、`AuthPermissionIntegrationTest`（租户 CRUD/超管建号/越权矩阵、用户规则/临时密码/停用联禁 token/SSO、004/005/013 写权限、两个 `UserStatusCache` 实例广播与 TTL 回落）、`ApiKeyIntegrationTest`（90 天/永不过期/明文仅一次、owner/管理员、禁用/删除、WHITELIST 整表替换/跨租户、last_used 异步、MCP 端点仅 api-key）。
- `AuthDevModeIntegrationTest` 在既有 dev 上下文回归固定主体、登录/改密 `40003`、登出清 cookie。
- 全量回归：MySQL 8.0.36 与 PostgreSQL 16 均 **149 tests / 47 suites / 0 errors / 0 failures**（002~013 既有 127 + 009 新增 22）；`./harness/verify-spec.sh` 通过。
