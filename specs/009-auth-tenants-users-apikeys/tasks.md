# Tasks: 阶段 1：认证、租户、用户与 api-key（009-auth-tenants-users-apikeys）

> Related: [requirements.md](./requirements.md) · [design.md](./design.md) · 父 [001](../001-backend-scope/README.md)

## Implementation Strategy

- 先 JWT/cookie/AuthFilter/缓存（被所有接口依赖），再租户/用户/api-key，最后权限矩阵与 60s 生效回归。
- `AuthFilter` 的 `dev` 固定主体在阶段 0 即生效；`jwt` 分支随本 spec 落地；MCP api-key 校验接口供 006 调用。
- 验证：MockMvc + Testcontainers 双库；登录/锁定/缓存失效/CSRF 用例；权限矩阵参数化测试。

## Phase U1: 认证基础

- [x] **T-U1** `JwtService`（HS256 自研）、`AuthFilter`（公开路径/dev/jwt）、`AuthContext`、`UserStatusCache`（60s + Redis 广播）
  - Test: 篡改/过期/缺 → 40100；dev 固定主体；缓存失效 ≤60s 生效；不回落默认租户
  - Refs: REQ-U1, REQ-U5
- [x] **T-U2** 登录/登出/me + cookie/CSRF + 锁定逻辑 + 审计
  - Test: Set-Cookie 属性；5 次锁 15 分钟；错误统一 40100；跨源 cookie 写 40300；dev 登录 40003
  - Refs: REQ-U1
- [x] **T-U3** 改密（策略、新旧不同、不含 username、清标志、重签 cookie）+ `must_change_password` 白名单
  - Test: 白名单外 40003；改密后解除；SSO 40003
  - Refs: REQ-U3

## Phase U2: Root 引导与权限

- [x] **T-U4** `RootBootstrapper` + `MCP_ROOT_INIT_PASSWORD`（env 第 27 键；002/DB §12.1.1 登记）
  - Test: 无 ROOT+jwt 缺 env 拒启；创建/已有忽略/dev 跳过；`must_change_password=1`
  - Refs: REQ-U5
- [x] **T-U5** `PermissionService.can` + 权限矩阵；接入 004/005 写接口与 010/011
  - Test: 4 角色 × 矩阵逐格；ADMIN 读 users 可/写不可；`can()` 唯一入口
  - Refs: REQ-U2
  - 状态：`PermissionService.can(Principal, Action, Target)` 为唯一入口；已接入 004/005/013 全部写接口与 test-connection，**010 已接入**配置/变更写接口；011 的 `/admin/mcp` 尚未实现，落地时须调用同一入口（遗留记入 001）。

## Phase U3: 租户

- [x] **T-U6** `/tenants` 4 接口（code 不可改/唯一、name 唯一、expiresAt、带 admin 建号、默认租户不可停）
  - Test: 40002/40300/40901+current；停用后登录/JWT/MCP 40100；审计
  - Refs: REQ-U2

## Phase U4: 用户

- [x] **T-U7** `/users` 5 接口 + 临时密码/强制改密 + 停用联 disable tokens + 缓存失效
  - Test: 角色限制；ROOT 不可操作；自己不可改/停；临时密码仅一次；停用后 JWT≤60s、token 立即 40100；审计
  - Refs: REQ-U3

## Phase U5: api-key

- [x] **T-U8** `/access/api-keys` 5 接口（90 天默认、neverExpires、生成/哈希/前缀、scope=tenant、WHITELIST 校验、整表替换）
  - Test: 过期规则；明文仅一次；禁用/删除立即 40100；跨租户 serviceIds 40003；owner/admin 权限；审计
  - Refs: REQ-U4
- [x] **T-U9** 供 006 使用的 api-key 校验接口（前缀解租户→SHA-256→token/user/tenant 校验→scope）
  - Test: 无效/停用/过期/用户停用/租户停用 → 40100；scope 输出正确
  - Refs: REQ-U4

## Phase U6: 回归与联调

- [x] **T-U10** 18 接口 + 权限矩阵 + 60s 生效 + 双库回归；与 004/005/006 联调权限与 api-key
  - Test: 全量用例；`./harness/verify-spec.sh` exit 0
  - Refs: REQ-U1~REQ-U5
  - 状态：004/005/013 写权限已联调；`ApiKeyAuthenticator` 与 `/mcp` 的 401/403 已测；**006 的完整三形态联调在其实现时覆盖**（AuthFilter 已就绪）。

## Verification Checklist

- [x] 18 接口完成；REQ-U1~REQ-U5 通过
- [x] 权限矩阵/锁定/强改密/api-key/缓存/CSRF 全绿；`./harness/verify-spec.sh` exit 0
