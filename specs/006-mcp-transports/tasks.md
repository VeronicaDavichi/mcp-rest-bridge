# Tasks: MCP 数据面：三形态、EraRouter、版本协商与鉴权（006-mcp-transports）

> Related: [requirements.md](./requirements.md) · [design.md](./design.md) · 父 [001](../001-backend-scope/README.md)

## Implementation Strategy

- 先骨架 Servlet + Router + 鉴权（dev/jwt），再逐一接形态一/二/三，最后做版本矩阵与 A1/Origin/取消。
- 形态一/二复用 SDK 传输（per-tenant bundle，见 007）；形态三自研 `ModernMcpHandler`；工具行为调用 007 的 `ToolRuntime`。
- 验证：以原始 HTTP（Java HttpClient/curl）逐格验证协议细节；SDK 客户端只做形一/二 happy path。DSH 真机见 014（不算自测通过）。
- 进度、SDK 偏离与未完成项见 [implementation.md](./implementation.md)；只勾选已完整验证的任务。

## Phase M1: 端点与路由

- [x] **T-M1** `EraRouterServlet` 挂 `/mcp`（POST 分流；GET 405；DELETE 204/405）、`GET /sse`、`POST /messages` 网关
  - Test: M2/M3 每条判据；`[ROUTER]` 日志；context-path 下路径仍以 `/mcp` 结尾
  - Refs: REQ-M1
- [x] **T-M2** 鉴权分流（`AuthFilter` 接入；dev 固定主体；jwt api-key 校验 API 由 009 提供）；Origin 同源校验
  - Test: dev 免凭据；jwt cookie-only → 401；跨源 Origin → 403；无 Origin 放行
  - Refs: REQ-M4

## Phase M2: 形态一（SSE）+ A1

- [x] **T-M3** SDK SSE provider 接入（per-tenant bundle）+ session store（redis/db/memory）+ `endpoint` 事件 + 202
  - Test: 首事件 endpoint；POST 202；SSE message；TTL 滑动；断开清理
  - Refs: REQ-M1, REQ-M2
- [x] **T-M4** A1 主体绑定（404/-32004、零写入、不终止、10 次终止）+ sessionId 日志脱敏 + 生成 24B base64url
  - Test: 两 token 一条流；第二 token POST → 404 且流无新增；10 次后终止
  - Refs: REQ-M2

## Phase M3: 形态二（SDK）

- [x] **T-M5** per-tenant `HttpServletStreamableServerTransportProvider` 手动 `init()` + Router `service()`；无会话；notification 202；不接受批处理/响应体
  - Test: initialize 各版本；缺头按缓存/2025-03-26；非法头 400；`Mcp-Session-Id` 忽略
  - Refs: REQ-M1, REQ-M3

## Phase M4: 形态三（自研）

- [x] **T-M6** `ModernMcpHandler`：解析/`_meta` 信封/头校验/`server/discover`/响应形状/`resultType`/错误码；`Accept` 校验
  - Test: 信封缺键 `-32602`(HTTP 400)；头缺失/不一致 `-32020`；版本 `-32022`；`server/discover` 为 `supportedVersions/ttlMs/cacheScope/resultType` 且无 `protocolVersions`/顶层 `serverInfo`；`initialize`/`ping`/`logging/setLevel` → 404/-32601
  - Refs: REQ-M3, REQ-M4

## Phase M5: 版本/方法矩阵与杂项

- [x] **T-M7** 版本协商 + 有效版本 `min(协商,方言上限)` + 协商缓存（Redis/DB 回退）+ `X-MCP-Effective-Version`
  - Test: 方言开关热生效；缓存缺头不误降级；TTL 到期回落
  - Refs: REQ-M3
- [x] **T-M8** 方法矩阵（表逐格）：`ping`、`logging/setLevel`、未知方法、通知 202、`notifications/cancelled`、`initialize` 不可取消
  - Test: 三形态 × 5 版本矩阵全绿；取消在形一/二 in-flight 生效（尽力）
  - Refs: REQ-M4
  - 已完成：`McpVersionMatrixIntegrationTest`（形一方法矩阵 + 版本）、`McpCancellationIntegrationTest`（形一/二在途取消、`initialize` 不可取消、预取消零上游）；curl 实跑见 [evidence/version-method-matrix.md](./evidence/version-method-matrix.md)
- [x] **T-M9** 错误/HTTP 映射统一 + 协议层响应封装（`-32001/-32003/-32004/-32020/-32022/...`）
  - Test: 每条错误码 + HTTP 状态；工具层错误（007）不被误判为协议错误
  - Refs: REQ-M4

## Phase M6: 回归与文档

- [x] **T-M10** 三形态 × 五版本回归套件 + curl 证据归档；记录 M23 人工项与 U10 已知未覆盖；DSH 真机证据见 014
  - Test: 矩阵报告；`server/discover` 自测；DSH 证据引用 014；未验证范围如实记录
  - Refs: REQ-M1~REQ-M4
  - 已完成：矩阵 + curl 证据 + 未覆盖清单见 evidence；SDK 2.1.0 客户端形一/二 happy path（`McpSdkClientIntegrationTest`）；DSH 证据引用 014；M23（Dify/Codex/OpenClaw/WorkBuddy）未验证、U10 不做项如实记录

## Verification Checklist

- [x] 所有 tasks 完成；REQ-M1~REQ-M4 通过
- [x] 三形态/五版本矩阵 + A1 + Origin + 鉴权 全绿；`./harness/verify-spec.sh` exit 0
