# Design: 阶段 1：认证、租户、用户与 api-key（009-auth-tenants-users-apikeys）

> 父 [001](../001-backend-scope/README.md) · 依赖 [002](../002-backend-foundation/README.md)、[003](../003-database-schema/README.md) · 依据：接口稿 §4.1/§5.7~§5.9/§5.13、DB §4/§8.2~§8.4、A1/A5/A6/D8、决策 #1/#15/#16/#18/#19/#20。

## 目标与范围

阶段 1 的 **18 个接口**（登录 4 + 租户 4 + 用户 5 + api-key 5）+ `AuthFilter`（`jwt` 分支）、`AuthContext`/`PermissionService`、`RootBootstrapper`、cookie/JWT/CSRF、登出/强改密。阶段 0 的 `dev` 固定主体也在此定案（`userId=0, username="dev", role=ROOT, tenantId=1`）。

## 决策（U1~U17）

| # | 决策 |
| --- | --- |
| U1 | **JWT 自研 HS256**：`base64url(header).base64url(payload).HMAC-SHA256(MCP_JWT_SECRET)`；claims `{sub:userId字符串, tid, role, iat, exp, jti}`；验签 constant-time；无黑名单；`MCP_JWT_SECRET` 全模式 ≥32（002）。 |
| U2 | Cookie 名 **`mcp_console_jwt`**：`HttpOnly; Path=/; SameSite=Lax; Max-Age=<ttl*60>; Secure=prod`；不设 Domain。登录/改密 `Set-Cookie`、登出 `Max-Age=0` 清空；Bearer 等价接受。 |
| U3 | 登录：`tenantCode`+`username` 均 trim+小写；密码错误统一 `40100`（不区分用户不存在/密码错）；租户不存在/停用/过期 → `40100`；第 5 次连续失败 → `42301` 并锁 15 分钟（`locked_until=now+15min`）；锁定期间即使密码正确 → `42301`；成功清零 `failed_attempts/locked_until` 并更新 `last_login_at/last_login_ip`。 |
| U4 | 密码：BCrypt cost 12；**8..64 位、含字母+数字、无空白**；改密须 ≠ 旧密码且不含 username（忽略大小写）；违反 `40001`。 |
| U5 | **CSRF**：cookie 鉴权 + 非安全方法时，若有 `Origin`/`Referer` 则 authority（host[:port]）须等于 `Host`（忽略 scheme，nginx 已终止 TLS），否则 `40300`；无则放行；Bearer 免检；无 CSRF token。 |
| U6 | `AuthFilter` 路径：公开 = `/api/v1/auth/login`、`/api/v1/auth/logout`、`/healthz`、`/readyz`、`/artifacts/**`（签名，008）、MCP 三端点（006 分流）；其余 `/api/v1/**` 要 JWT（dev 模式固定主体）。**永不因取不到 JWT 回落默认租户**；不合法一律 `40100`。 |
| U7 | **60 秒用户状态缓存**：`UserStatusCache`（键 `userId`；进程内 60s + Redis `mcp:auth:invalidate` 广播；变更即清）缓存 `{status,role,tenantId,tenantStatus,tenantExpiresAt,mustChangePassword}`；每次 JWT 请求校验用户/租户 ACTIVE、未删、未过期；角色以 DB 为准；停用/改角色/改密/租户停用 ≤60s 生效。 |
| U8 | **强制改密**：`must_change_password=1` 时只放行 `GET /auth/me`、`POST /auth/change-password`、`POST /auth/logout`；其余 `/api/v1/**` → `40003`；MCP/api-key 不受该标志影响（只影响控制台）。改密成功清标志、失效 `UserStatusCache`、重新签发 cookie（新 JWT，新 exp）。 |
| U9 | **Root 引导**：`RootBootstrapper`（ApplicationRunner，Flyway 之后）：无未删 `role=ROOT` 用户时，读 **`MCP_ROOT_INIT_PASSWORD`**（新增 env-only，第 27 键）：缺 → `jwt` 模式拒启、`dev` 模式跳过；有 → 创建 `username="root", tenant_id=1, role=ROOT, must_change_password=1, auth_source=LOCAL`（BCrypt）；已有 ROOT 则忽略 env。**V4 不种 ROOT**（003 DB11）。 |
| U10 | 权限唯一入口 `PermissionService.can(userId, action, target)`；禁止散落 `if (role==...)`；`target` 至少含 `tenantId`。ADMIN 可**只读** `/users`，用户写仅 ROOT(本租户)/SUPER_ADMIN（解决接口稿 §5.9.1 与 DB §4.1 的冲突）。 |
| U11 | 租户：`code` 小写 `^[a-z0-9][a-z0-9-]{1,49}$` 创建后不可改；`name` 1..100；`expiresAt` 可选（ISO-8601 instant，必须 > now；null=永久）；默认租户 `id=1` 不可停用（`40300`）；无删除接口。`code`/`name` 唯一冲突 `40002`。 |
| U12 | 用户：`username` 小写 `^[a-z0-9][a-z0-9_.-]{2,63}$`（租户内唯一 `40002`）；`displayName` 1..64；`role` 创建/修改仅 `ADMIN`/`USER`（**不可经 API 产生 SUPER_ADMIN/ROOT**）；ROOT 不可被编辑/停用/重置（`40300`）；不能修改自己的角色（`40003`）；不能停用自己（`40003`）。 |
| U13 | 新建/重置密码：可带 `password`（合策略）；不带则生成 12 位字母+数字临时密码，仅本次响应 `temporaryPassword` 返回一次；两者都置 `must_change_password=1`；重置清锁定；SSO → `40003`。 |
| U14 | 停用用户：`mcp_user.status=DISABLED` + 同事务把该用户全部 `mcp_client_token.status=DISABLED`；重新启用不自动恢复 token。停用/删除用户使其 JWT ≤60s `40100`、api-key **立即** `40100`。 |
| U15 | api-key：`mcp_<tenantId的base36>_<base62(32B CSPRNG)>`；库存 SHA-256 + 前缀 `mcp_<base36>_`+随机前 4 字符；明文只在创建响应出现一次；`scopeMode=ALL`（不写 scope 表）或 `WHITELIST`（`mcp_token_service_scope` 行，空=无可见服务）。 |
| U16 | api-key 有效期：`neverExpires=true` → `expires_at=NULL` + 审计（前端红字警告）；与 `expiresAt` 同给 → `40001`；`expiresAt` 须 > now；两者皆缺 → `now()+90 天`；创建时 `ACTIVE`、owner=当前用户。 |
| U17 | 写审计：`AUTH_LOGIN`（成功/失败，不含密码）、`AUTH_LOGOUT`、`AUTH_CHANGE_PASSWORD`、`TENANT_CREATE/UPDATE/STATUS`、`USER_CREATE/UPDATE/STATUS/PASSWORD_RESET`、`APIKEY_CREATE/STATUS/DELETE/SCOPE`；`detail_json` 不含密码/token。 |

## 权限矩阵（PermissionService；`SIMPLE` 模式）

| 能力 | ROOT | SUPER_ADMIN | ADMIN | USER |
| --- | --- | --- | --- | --- |
| `/tenants/**`（跨租户） | ✅ | ❌ | ❌ | ❌ |
| `/users` 读（本租户） | ✅（本租户） | ✅ | ✅（只读） | ❌ `40300` |
| 用户写（新建/改/停用/重置） | ✅（本租户） | ✅ | ❌ | ❌ |
| 服务/工具/标签写 | ✅ | ✅ | ✅ | ❌（`APPROVAL` 时转 010） |
| 审批（010） | ✅ | ✅ | ✅ | ❌ |
| `PUT /configs`（010） | ✅ | ✅ | ❌ | ❌ |
| api-key 生成 / 自己列表 | ✅ | ✅ | ✅ | ✅ |
| api-key 管理他人 | ✅ | ✅ | ✅ | ❌ `40300` |
| 数据可见性 | 本租户全部 | 全部 | 全部 | SIMPLE 全部 / APPROVAL 仅已批准（010） |

- `PermissionService` 是唯一入口：Controller/Service 不得直接比较 role；越权 `40300`。
- dev 模式：`dev` 固定 ROOT（`userId=0, tenantId=1`），所有权限通过；`/auth/login` → `40003`（dev 模式不支持登录）、`/auth/me` 返回 dev 信息、`change-password` → `40003`。

## 字段契约

**登录/当前用户/改密**

| 接口 | 请求 | 响应 / 行为 |
| --- | --- | --- |
| `POST /auth/login` | `{tenantCode:1..50, username:1..64, password:1..64}` | `data={userId,username,displayName,role,tenantId,tenantCode,mustChangePassword}` + `Set-Cookie`；40001 字段；40100 认证失败；42301 锁定 |
| `POST /auth/logout` | 无 | 公开；清 cookie（`Max-Age=0`）；`20000 data=null`；有主体时审计 |
| `GET /auth/me` | 无 | `{userId,username,displayName,role,tenantId,tenantCode,mustChangePassword,accessChangeMode}`（`accessChangeMode` 读 010 生效值，默认 `SIMPLE`）；dev 返回 dev 信息 |
| `POST /auth/change-password` | `{oldPassword,newPassword}` | 旧密码错 → `40001`（field `oldPassword`）；策略/新旧不同/不含 username（`40001`）；成功：更新 hash、`must_change_password=0`、清锁定、失效缓存、重签 `Set-Cookie`；`data=null`；SSO → `40003` |

**租户（ROOT）**

| 接口 | 请求 | 响应 / 行为 |
| --- | --- | --- |
| `GET /tenants` | `keyword,status,page,pageSize` | 分页 A；项 `{id,code,name,status,expiresAt,version,createdAt,updatedAt}`；`keyword` 匹配 code/name_norm；排序 `created_at DESC,id DESC` |
| `POST /tenants` | `{code,name,expiresAt?,adminUsername?,adminPassword?}` | U11/U12 校验；`adminUsername/adminPassword` 同给或同缺（否则 `40001`）；同事务建 SUPER_ADMIN（`must_change_password=1`）；返回 `{...tenant, adminUserId?}`；`version=0`；审计 |
| `PUT /tenants/{id}` | `{name?,expiresAt?,version}` | `version` 必填（失配 `40901`+current）；`code` 不可改（传 `code` → `40001`）；`expiresAt` 传 `null` 清空；返回租户对象；`version+1`；审计 |
| `PATCH /tenants/{id}/status` | `{status:"ACTIVE"\|"SUSPENDED"}` | 默认租户停用 → `40300`；幂等；变更 `version+1`；失效该租户用户缓存；审计；返回 `{id,status,version}` |

**用户**

| 接口 | 请求 | 响应 / 行为 |
| --- | --- | --- |
| `GET /users` | `keyword,role,status,page,pageSize` | ROOT/SUPER_ADMIN/ADMIN（只读）；分页 A；项 `{id,username,displayName,role,status,email,mustChangePassword,lastLoginAt,createdAt,updatedAt,version}`（不返回 hash）；`keyword` username/displayName/email；排序 `created_at DESC,id DESC` |
| `POST /users` | `{username,displayName,role,email?,password?}` | 规则 U4/U12/U13；`role∈{ADMIN,USER}`；返回 `{...user, temporaryPassword?}`；`must_change_password=1`；`version=0`；审计 |
| `PUT /users/{id}` | `{displayName?,email?,role?}` | 至少一项；ROOT 不可操作/自己角色不可改（`40300`/`40003`）；`role∈{ADMIN,USER}`；`email` 传 null 清空；不校验 version（B2 排除 `mcp_user`）；失效缓存；审计；返回用户对象 |
| `PATCH /users/{id}/status` | `{status:"ACTIVE"\|"DISABLED"}` | 不可 ROOT/自己；DISABLED 同事务禁用其 token；失效缓存；审计；返回 `{id,status,version}` |
| `POST /users/{id}/password/reset` | `{password?}` | 不可 ROOT；SSO → `40003`；U13；失效缓存（旧 JWT 立刻只剩白名单）；返回 `{userId, temporaryPassword?}`；审计 |

**api-key（access）**

| 接口 | 请求 | 响应 / 行为 |
| --- | --- | --- |
| `GET /access/api-keys` | `scope=mine\|tenant, status?, page, pageSize` | 默认 `mine`；`tenant` 需 ADMIN/SUPER_ADMIN/ROOT（否则 `40300`）；分页 A；项 `{id,name,description,tokenPrefix,status,scopeMode,expiresAt,neverExpires,serviceIds,lastUsedAt,lastUsedIp,userId,userDisplayName,createdAt,updatedAt}`；**永不返回 hash/明文** |
| `POST /access/api-keys` | `{name,description?,expiresAt?,neverExpires?}` | U15/U16；返回 `{token:"mcp_...", apiKey:{...上述项}}`；审计（含 `neverExpires` 标志） |
| `PATCH /access/api-keys/{id}/status` | `{status:"ACTIVE"\|"DISABLED"}` | owner 或 ADMIN/SUPER_ADMIN/ROOT；幂等；禁用立即 `40100`（MCP 实时查库）；审计；返回 `{id,status}` |
| `DELETE /access/api-keys/{id}` | — | owner 或管理员；软删；立即失效；审计；`data=null` |
| `PUT /access/api-keys/{id}/services` | `{scopeMode:"ALL"\|"WHITELIST", serviceIds?:[]}` | owner 或管理员；`ALL` 时 `serviceIds` 须空（否则 `40001`）；`WHITELIST`：serviceId 须存在且同租户（否则 `40003`）、去重、整表替换；空允许；审计；返回 `{scopeMode,serviceIds}` |

- 所有 `/access/api-keys` 返回的 `neverExpires = expiresAt == null`；`expiresAt` 为 null 即永不过期（只可能来自显式 `neverExpires=true`）。
- `AuthContext`：`{tenantId,userId,role,username,source:CONSOLE|MCP|DEV, tokenId?, tokenScopeMode?, mustChangePassword?}`；006 的 api-key 校验产出 `source=MCP,tokenId,scopeMode`。

## 验收要点

- 登录：错密码 40100；5 次失败后第 6 次 42301；15 分钟后成功、成功清零；租户停用/过期 40100；`Set-Cookie` 属性正确（prod Secure）；CSRF 跨源 40300、同源/Bearer 通过。
- JWT：篡改/过期/缺 → 40100；停用/删除/改角色/租户停用 ≤60s 生效（角色以 DB 为准）；`must_change_password=1` 白名单外 40003，改密后解除。
- 权限矩阵每格断言；ADMIN 读 users 可、写不可；ROOT 租户接口独有；`code` 不可改/撞名 40002/默认不可停；带 admin 建号；停用租户全拒。
- 用户：ROOT 不可操作；自己不可改角色；DISABLED 用户 JWT≤60s 40100、token 立即 40100；临时密码仅一次；SSO 40003。
- api-key：缺省 90 天、`neverExpires` 冲突 40001、明文仅一次、禁用/删除立即 40100、`WHITELIST` 空、跨租户 40003、`scope=tenant` 权限。
- 审计动作逐条；`detail_json` 无密码/token。

## 不做 / 后续

- SSO 实现（只留三列）、用户组、角色管理页、强制改密 UI（本轮后端白名单已备）、JWT 黑名单、Refresh Token、OAuth、登录 IP 限流、`api-key` 审批、配额、`scope=tenant` 之外跨租户管理（ROOT 的 `tenantId` 仍为默认租户）。
