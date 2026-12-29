# Derived Requirements: 阶段 1：认证、租户、用户与 api-key（009-auth-tenants-users-apikeys）

> Related: [design.md](./design.md) · 父 [001](../001-backend-scope/README.md) · 依据：接口稿 §4.1/§5.7~§5.9/§5.13、DB §4/§8.2~§8.4、A1/A5/A6/D8。

## 0. 项目文档摘要

> 文档映射与落地口径移到 [implementation.md](./implementation.md)（design 预算原因），需求与验收见下。

## Derived Requirements

### REQ-U1: 登录、JWT/cookie、锁账号与 CSRF（P1）

**User Story**: 用户通过租户编码+用户名+密码登录，安全地保持会话。

**Acceptance Criteria**:
1. GIVEN 连续 5 次登录失败 WHEN 第 6 次（密码正确）THEN `42301`；15 分钟后正确密码可登录；成功清零；失败统一 `40100`（不区分用户/租户）；租户停用/过期 → `40100`。
2. GIVEN 登录成功 THEN `Set-Cookie: mcp_console_jwt`（HttpOnly/Path=/ /SameSite=Lax/Max-Age=ttl*60/Secure=prod）；响应体只返回用户信息；JWT 自研 HS256、claims/验签/过期校验；Bearer 等价可用；登出清 cookie 且无黑名单。
3. GIVEN cookie 鉴权的非安全请求带跨源 `Origin/Referer` THEN `40300`；同源/无 Origin 通过；Bearer 免检。
4. GIVEN 缺/坏 JWT THEN `40100`，**绝不回落默认租户**；dev 模式 `/auth/login`、`change-password` → `40003`；`/auth/me` 返回 dev 主体。

**Priority**: P1

### REQ-U2: 权限矩阵与租户管理（P1）

**User Story**: 角色边界清晰；ROOT 管租户。

**Acceptance Criteria**:
1. GIVEN 任意接口 WHEN 调用 THEN 只经 `PermissionService.can` 判定；权限矩阵每格有测试（ROOT/SUPER_ADMIN/ADMIN/USER）；越权 `40300`；ADMIN 读 `/users` 可、写不可。
2. GIVEN ROOT 调用 `/tenants/**` THEN 可 list/create/update/status；非 ROOT `40300`；`code` 不可改、小写唯一 `40002`；`name` 唯一 `40002`；默认租户不可停 `40300`。
3. GIVEN 创建租户带 `adminUsername+adminPassword` THEN 同事务建 SUPER_ADMIN（`must_change_password=1`）；只给一个 → `40001`；停用租户后其登录/既有 JWT/MCP 全部 `40100`（≤60s）。

**Priority**: P1

### REQ-U3: 用户管理、强制改密与 60s 生效（P1）

**User Story**: 超管能管人；停用/改密立刻生效；首次登录强制改密。

**Acceptance Criteria**:
1. GIVEN 用户 CRUD THEN `username` 规则+CSPRNG 临时密码（仅返回一次）/`password` 可选；`role` 仅 ADMIN/USER；ROOT 不可被改/停/重置（`40300`）；自己角色不可改、不可停自己（`40003`）；停用同事务禁用其 api-key。
2. GIVEN 用户被停用/删除/改角色/重置密码 WHEN ≤60 秒 THEN JWT 请求 `40100`/新角色生效；角色以 DB 为准；`UserStatusCache` 失效生效。
3. GIVEN `must_change_password=1` THEN 仅 `/auth/me`、`/auth/change-password`、`/auth/logout` 放行，其余 `40003`；改密校验旧密码+策略+不得同旧/含用户名，成功清标志、失效缓存、重签 cookie；SSO 用户重置/改密 `40003`。
4. GIVEN 重置/新建未给密码 THEN `temporaryPassword` 仅出现一次且强制改密；重置清 `failed_attempts/locked_until`。

**Priority**: P1

### REQ-U4: api-key 生命周期与可见范围（P1）

**User Story**: 用户自助生成/管理 api-key，管理员能管本租户；过期与范围安全。

**Acceptance Criteria**:
1. GIVEN 创建 api-key WHEN 未传 `expiresAt` 且非 `neverExpires` THEN `expires_at=now+90d`；`neverExpires=true` → NULL + 审计；两者同给 → `40001`；`expiresAt≤now` → `40001`。
2. GIVEN 生成 THEN 明文 `mcp_<tenantBase36>_<base62>` 仅响应一次；库仅 SHA-256 + `token_prefix`；响应 `neverExpires` 派生；列表/详情永不返回明文/hash；禁用/删除立即 `40100`。
3. GIVEN `scope=tenant` THEN 需 ADMIN/SUPER_ADMIN/ROOT（否则 `40300`）；owner 或管理员可 status/delete/services；`WHITELIST` 空允许（无可见服务）；跨租户/不存在 serviceIds → `40003`；`ALL` 带 serviceIds → `40001`；整表替换；审计。
4. GIVEN 用户停用/删除 THEN 其全部 key 立即失效；`last_used_at/last_used_ip` 异步更新；`/auth/me` 的 `accessChangeMode` 读 010 生效值。

**Priority**: P1

### REQ-U5: Root 引导与缓存一致性（P1）

**User Story**: 首次启动能安全创建 ROOT；多实例缓存一致。

**Acceptance Criteria**:
1. GIVEN 无 ROOT 用户 WHEN jwt 模式启动 THEN 必须 `MCP_ROOT_INIT_PASSWORD`（符合策略）→ 创建 `root`（`must_change_password=1`、BCrypt）；缺失 → 拒启；已有 ROOT 忽略 env；dev 模式跳过。
2. GIVEN 用户/租户/角色/密码变更 THEN 本地缓存失效 + Redis `mcp:auth:invalidate` 广播清其他实例；60s TTL 兜底；测试覆盖多实例（两个 `UserStatusCache` 实例）。

**Priority**: P1

## Success Criteria

- [x] REQ-U1~REQ-U5 通过；18 接口字段级契约与 design.md 一致
- [x] 权限矩阵、锁账号、强改密白名单、api-key 过期/范围、60s 生效、CSRF 全有自动化用例
- [x] `./harness/verify-spec.sh` exit 0
