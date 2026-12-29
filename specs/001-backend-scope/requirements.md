# Derived Requirements: 后端可实施范围与分期（Backend Scope）

> Related: [design.md](./design.md) · Design-First · 仅验收后端；阶段 0 是唯一实现目标，1~3 仅登记；未决见 design.md G/U 表。
> ⚠️ 本文是初版总览（30 核心/62 接口口径，S1/S2/S3=18/9/5）。细粒度验收已拆到 002~015；字段级契约与实现决策以子 spec 为准（**核心 31 / 管理面 67**；S3 = 通知 5 + agent-token 4，管理面 MCP 另计；见 README 子 Spec 地图）。DSH 真机与 Apifox 双路验收见 014/015。

## 0. 项目文档摘要（docs/ 全量扫描）

| 文件 | 要点 |
| --- | --- |
| docs/设计基线.md | 红线、决策索引、U1~U11、DoR |
| docs/前后端交互接口设计.md | 62 接口、5 位码、分期、审批 CAS → REQ-3/6 |
| docs/MCP-Server对外接口设计.md | 三形态、5 版本、SSRF、二进制、15s → REQ-4/5 |
| docs/数据库设计.md | 17 表、租户/软删/RC、env 26 vs page 11、V1~V4 → REQ-1/2/5 |
| docs/数据库兼容性评估.md | 双库差异、禁止清单、Flyway → REQ-7 的 CI |
| docs/设计决策记录.md | A/B/C/D 论证、实测台账 → 回溯依据 |
| docs/管理面MCP设计.md | 阶段 3：/admin/mcp、agent_token、10 工具、审计 → REQ-6（不做） |

> 另：`stack-decision.md` 锁后端栈；`deploy/` 中间件 compose；`ui_design/`、`_work/` 不作依据。

## Derived Requirements

### REQ-1: 工程地基、配置与启动门禁（P0）

**User Story**: 开发者要可重复起停的骨架与启动门禁，配置错误在启动即失败。

**Acceptance Criteria**:
1. GIVEN 缺必需 env（DB/Redis/雪花/密钥/storage 根）、`prod`+`dev` 或 `MCP_STORAGE_BACKEND=s3` WHEN 启动 THEN 拒绝启动（不打印密钥、不回落 local）。
2. GIVEN 空库（MySQL 8.0.30+ / PG 13+）WHEN 启动 THEN Flyway 跑通 `V1~V4`（含默认租户+ROOT 种子）；两库脚本成对；RC 显式；`workerId` 0~31 校验；回拨 >5ms 拒启。

**Priority**: P0

### REQ-2: 多租户与数据一致性底座（P0）

**User Story**: 管理员要租户隔离与并发/软删语义在持久层统一保证。

**Acceptance Criteria**:
1. GIVEN 两租户各有数据 WHEN 列表/按 id 查询 THEN 只返回本租户（跨租户 404/403）；租户条件由插件自动追加。
2. GIVEN 删 A 后建同名 B THEN 查询不 500（`deleted_seq=0` 拦截器强制）；并发 `PUT`/删除版本失配 → `40901` + `data.current`；审批 CAS 影响行 0 → `40901`。
3. GIVEN 名称唯一 6 用例（大小写/尾空格/重音/全角/软删重建/并发）WHEN 两库执行 THEN 结果相同；`mcp_client_token` 无 `token_hash` 全局唯一索引。
4. GIVEN 清理任务 WHEN 到期 THEN 两租户过期行全清、未过期不动（专用 Mapper）；异步写库显式 `tenantId`。

**Priority**: P0

### REQ-3: 管理面阶段 0 的 30 个核心接口（P0）

**User Story**: 控制台用户要配服务/导接口/管工具，把上游 REST 变成 MCP 工具。

**Acceptance Criteria**:
1. GIVEN `auth.mode=dev` WHEN 无凭据调 `/api/v1/**` THEN 固定注入默认租户+dev ROOT（jwt 模式 → `40100`）。
2. GIVEN 服务/导入/标签/工具 WHEN 校验与流程 THEN 重名 `40002`；简称 >8 半角或 URL 非 http(s) `40001`；批量部分失败 `20001`；导入 ≤10MB 按内容探测、commit 幂等、只收变更集、冲突服务端判定；标签统一改名合并；工具名中文/超 128 `40001`；敏感值 `***`/写回保留；curl 预览不出明文；会话 TTL 30 分钟。
3. GIVEN 30 接口 WHEN checklist THEN 字段级契约补齐且符合接口稿 §3.1（当前待补 G4）。

**Priority**: P0

### REQ-4: 对外 MCP 三形态、版本协商与鉴权（P0）

**User Story**: MCP 客户端要任何协议版本都能连上并调用可见工具。

**Acceptance Criteria**:
1. GIVEN `GET /sse` THEN 首事件 `endpoint`；POST `/messages` 仅回 202、响应走 SSE；跨主体 POST → **404** 且流零新增。
2. GIVEN 旧客户端 `POST /mcp` + `initialize` THEN 形态二握手（无会话）；缺 `MCP-Protocol-Version` 按 2025-03-26、非法 400；带 `Mcp-Method` → 形态三：`server/discover`、头不一致 `-32020`、版本不支持 `-32022`。
3. GIVEN 只可见 A 的 Token WHEN `tools/list` THEN 只回 A 且顺序确定；直调 B → 拒绝且不上游（R8）；工具集空 → 无 `tools` 键，非空 `listChanged:false`，按租户、握手定格。
4. GIVEN `resources/*`/`prompts/*`/`subscriptions/listen` → `-32601`；旧形态 `logging/setLevel` 接受不推消息；MCP 端点仅 api-key（忽略 cookie/JWT），401/403；`/api/v1/**` 走 JWT。

**Priority**: P0

### REQ-5: 工具执行链、参数语义与产物/SSRF（P0）

**User Story**: 管理员要工具定义准确映射入参与上游、大产物走签名链接，模型安全调用 REST。

**Acceptance Criteria**:
1. GIVEN 工具定义 WHEN `tools/call` THEN 按 path/query/header/cookie/body 拼上游；路径参数只读派生；固定/动态鉴权注入；`value` 非空不进 `inputSchema`、`NULL` ≠ `''`、`nonEmpty` 仅 string/string[]；上游 4xx/5xx/404/超时 → `isError:true`；默认超时 15s；日志/审计/堆栈/curl 预览无凭据原文、`sessionId` 脱敏。
2. GIVEN `url→blob` 8 用例（localhost/127/169.254.169.254/私网/302→127/rebind/5GB/file://）THEN 全部拒绝；默认不跟随重定向、DNS 全 IP 校验后 IP 直连、端口受 `SSRF_ALLOWED_PORTS`、连接 3s/总 10s、大小上限、不落盘。
3. GIVEN 内容映射 THEN `2024-11-05` 无 `resource_link`/`audio`；`2025-03-26` 无 `resource_link`；≥`2025-06-18` 用 `resource_link`+签名 URL；低版本文本 URL；`base64` 超阈值告警。
4. GIVEN 产物 THEN `LOCAL`、TTL 168h（1~720）、签名 URL 15 分钟（1~1440）；`GET /artifacts/{id}?sig=&exp=` 流式+Range、不套信封，无效/过期/跨租户拒绝；清理按 `storage_type`、先文件后行、幂等、03:30；S3 拒绝启动。
**Priority**: P0

### REQ-6: 阶段 1~3 规划（不在当前实现）

**User Story**: 产品负责人要后续阶段有可验收边界，按 18/9/5 接口逐期推进。

**Acceptance Criteria（S1 · 18 接口，P1）**:
1. GIVEN 登录/用户/api-key THEN 5 次失败 `42301`（15 分钟）；cookie HttpOnly/Secure 按 profile/SameSite=Lax、默认 7 天可配、兼容 Bearer；停用/删除 ≤60 秒后 JWT `40100`；`must_change_password=1` 白名单外 `40003`；api-key 缺省 90 天、永久显式+警告+审计、明文仅一次、存 SHA-256。

**Acceptance Criteria（S2 · 9 接口，P2）**:
2. GIVEN `APPROVAL` 提交 THEN R2/R3 → `40002`、R5 → `40901`、草稿不入对象表（R1）；两审批人 CAS 一成一败 `40901`；撤回限本人 PENDING；`SIMPLE` 普通用户审批 `40300`；`PUT /configs` 白名单外/越界 `40001`、租户覆盖全局、热生效、写日志、仅超管。

**Acceptance Criteria（S3 · 5 接口 + 管理面 MCP，P2）**:
3. GIVEN 通知扇出 THEN 每可见用户一行、排除操作者、dismiss/未读/30 天；`/admin/mcp` 仅形态三 stateless、api-key 与 agent_token 互不通；agent 只写草稿、凭据禁区、删除限草稿、撞名 `40002`、`mcp_agent_audit` 落行；V1~V10 全过（**本期不做**）。

**Priority**: P1/P2

### REQ-7: 运维、审计、测试卡口与部署约束（P0）

**User Story**: 运维/评审者要审计、清理、CI 卡口与部署约束可验收。

**Acceptance Criteria**:
1. GIVEN 管理写操作/工具调用 THEN `mcp_operation_log` 含 source/action/user/token/target/service/tool/result/duration/requestId；异步批量、180 天；清理专用 Mapper 且 `SELECT…LIMIT`+`DELETE IN`。
2. GIVEN CI THEN Mapper 禁词 0（方言走 `databaseId`）；迁移两库成对；env/page 键无交集。
3. GIVEN nginx WHEN 部署 THEN `proxy_pass` 不带路径、透传 `Mcp-*`、`/sse` 关缓冲、读超时放宽、`/mcp` 忽略 cookie、`/artifacts` 可公网直达（D9）。
4. GIVEN harness THEN `verify-spec.sh` exit 0；`verify-e2e.sh`/`verify-visual.sh` 保持 exit 2（不造假）。

**Priority**: P0

## Non-Functional Requirements

- WHEN 上游超 `mcp.upstream_timeout_ms`（默认 15000）THEN 返回 `isError:true`；仅幂等重试；并发 CAS；RC 显式；多实例配置失效走 Redis 广播；形态一会话 Redis/DB/memory（memory 单实例）；协商版本缓存 TTL 24h。

## Success Criteria

- [ ] REQ-1~REQ-5、REQ-7 全部 Acceptance Criteria 通过（阶段 0）；REQ-6 留待各阶段
- [ ] DoR D-1~D-7 全绿；G1~G6 与接口稿待定项有结论并回写
- [ ] DSH 0.4.0-rc.1 真机（014）与 Apifox 两路（015）按各 spec 验收；未执行前不宣称已验证
- [ ] `./harness/verify-spec.sh` 与 `python harness/check_spec.py` exit 0
