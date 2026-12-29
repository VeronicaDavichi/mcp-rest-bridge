# Derived Requirements: MCP 工具运行时（007-mcp-tool-runtime）

> Related: [design.md](./design.md) · 父 [001](../001-backend-scope/README.md) · 依据：MCP 稿 §5/§6/§7/§8/§9；DB §8.9；决策 D1/D2/D4/D7/M8/M10/M19/M22。

## Derived Requirements

### REQ-RT1: 租户 bundle、能力快照与可见性（P0）

**User Story**: 每个租户/Token 只看到且只能调用自己可见的工具。

**Acceptance Criteria**:
1. GIVEN 租户 A/B 各有工具 WHEN 各自 initialize / `tools/list` THEN 互不串数据；能力按租户 enabled 工具集：空无 `tools` 键、非空 `listChanged:false`；形一已有会话保持旧快照，新请求用新 bundle（写操作后 Redis 失效）。
2. GIVEN Token 仅可见服务 A WHEN `tools/list` THEN 只回 A 的 enabled 工具、顺序 `name_norm ASC,id ASC`；直调 B 工具 → `403/-32003` 且上游调用数 0；停用/删除后列表消失、直调 `-32602`/403。
3. GIVEN 形三 `tools/list` THEN 结果带 `ttlMs:60000,cacheScope:"private",resultType:"complete"`；不分页/cursor；bundle 构建时非法工具名跳过并 ERROR。
4. GIVEN 形三 `tools/call` THEN 结果为 `{content, isError?, resultType:"complete"}`；不输出 `structuredContent`、不声明 `outputSchema`（DSH 真机见 014）。

**Priority**: P0

### REQ-RT2: inputSchema 与参数语义（P0）

**User Story**: 模型按 schema 传参即可调用；固定凭据不进 schema。

**Acceptance Criteria**:
1. GIVEN 工具/服务参数 WHEN 生成 schema THEN 固定 `value` 参数不出现；动态必填进 `required`；pathParams 恒 required；AND 动态 required；OR 动态不进 required；`nonEmpty` → `minLength/minItems`（仅 string/string[]）；`BLOB_*→string`；`additionalProperties:false`；无 `outputSchema`/`structuredContent`。
2. GIVEN `tools/call` WHEN 类型错/缺必填/未知参数/非空为空/OR 全空/AND 有 null → `result.isError:true`（非 JSON-RPC error）；GIVEN 协议形状错或未知/停用工具 → `-32602`。
3. GIVEN 固定值参数 WHEN 调用 THEN 服务端注入且 arguments 中同名的被忽略；动态值取 arguments；`''` 固定空串按空串注入；`required=true` 且动态缺失 → isError。

**Priority**: P0

### REQ-RT3: 上游请求构造、超时与内容映射（P0）

**User Story**: 上游调用要准确、可控、按客户端版本输出内容块。

**Acceptance Criteria**:
1. GIVEN 工具定义 WHEN 调用 THEN URL=`urlPrefix`+展开 `mcpPath`（path 段编码）+ query/header/cookie/body（json/formData）正确；服务级鉴权按 location 注入（HEADER/COOKIE/QUERY/BODY_JSON/BODY_RAW/FORM_DATA）；位置不兼容 → isError；同头服务级优先。
2. GIVEN 上游 2xx/4xx/5xx/超时/网络错误 THEN 2xx 正常；非 2xx/超时/不可达 → `isError:true`，非 2xx 优先 failure 映射，否则 success；默认不跟随重定向；默认超时 15000ms 可租户覆盖；响应 >64MB isError；不自动重试。
3. GIVEN `response.type` × effective 版本 × `mode`：json/xml/html/plainText → text；blob + base64 → image/audio/内嵌 resource（audio 仅 ≥2025-03-26）；blob + uri → ≥2025-06-18 且开关开 → `resource_link`（签名 URL），否则文本 URL；超 `artifact.size_warn_mb` 先加告警 text 块且不截断；`resources/read` 不存在。
4. GIVEN 任一带凭据调用 WHEN 检查日志/审计/异常 THEN 无凭据值/arguments 原文；审计一条 `TOOLS_CALL` 字段齐（token/tool/service/result/duration/requestId），`detail_json` 仅 `httpStatus/isError`；`last_used_at` 异步更新。

**Priority**: P0

### REQ-RT4: 取消、惰性校验与审计边界（P0）

**User Story**: 不探测上游、可尽力取消、问题可追。

**Acceptance Criteria**:
1. GIVEN 保存/导入/启用工具 THEN 不发起上游探测；只有 `tools/call` 与 `test-connection` 外发。
2. GIVEN 形一/二 in-flight 调用收到 `notifications/cancelled` THEN 置取消标记、能中断则中断、不再回响应；`initialize` 忽略取消；形三不保证取消（文档如实声明）。
3. GIVEN bundle 失效事件 THEN 新请求重建并生效；旧形一会话不受影响（握手定格）；多实例通过 Redis 广播同步失效。

**Priority**: P0

## Success Criteria

- [x] REQ-RT1~REQ-RT4 通过；inputSchema 快照、可见性、内容映射矩阵、超时/审计测试全绿
- [x] 与 006 三形态/五版本矩阵联跑通过；`./harness/verify-spec.sh` exit 0
