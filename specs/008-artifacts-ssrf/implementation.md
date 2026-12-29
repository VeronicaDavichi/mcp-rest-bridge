# Implementation Notes: 产物与二进制通道（008-artifacts-ssrf）

> [README](./README.md) · [design.md](./design.md) · [requirements.md](./requirements.md) · [tasks.md](./tasks.md)
>
> design 已接近预算，落地口径与验证记录单列本文件（与 006/007/009 同法）。

## 0. 文档摘要

| 文件 | 采用点 |
| --- | --- |
| docs/MCP-Server对外接口设计.md | §8.2 输入侧 url/base64 与 SSRF 8 要求/8 验收、§8.3/8.4 `resource_link`+签名 URL+流下载、§8.6 版本裁剪、§9 调用链 |
| docs/数据库设计.md | §8.15 `mcp_artifact`、§15.1 清理（按 `storage_type` 分派） |
| docs/设计决策记录.md | A3（SSRF 全套）、A23（本机存储/阈值）、M5/M22（uri 方案） |
| docs/设计基线.md | 凭据/内容不进日志；审计白名单 |

## 落地实现

- **产物存储与写入（B9/B10）**：`ArtifactService.create` + `LocalArtifactStorage` + `ArtifactEntity/ArtifactMapper`。
  - 路径 `${MCP_STORAGE_LOCAL_ROOT}/artifacts/{tenantId}/{yyyyMMdd}/{artifactId}`；先写同目录 `.tmp-<uuid>` 再 `ATOMIC_MOVE`（不支持时回退 `REPLACE_EXISTING`）；`storage_key` 相对根；`storage_type=LOCAL`。
  - 行字段：`sha256`（原文 SHA-256）、`size_bytes`、`file_name`（上游 `Content-Disposition` 清洗后优先，否则 `{toolName}_{artifactId}`）、`content_type`（去参数，缺省 `application/octet-stream`）、`expires_at=now+artifact.ttl_hours`、`service_id/tool_id/token_id`、`created_by`（dev 为 0 时落 NULL）。
  - 存储或插行失败 → 删除已写文件（best effort）并抛 `ToolCallException("产物存储失败")` → `tools/call isError`。
- **签名 URL（B11）**：`ArtifactUrlSigner` 用 `MCP_JWT_SECRET` 计算 `hex(HMAC-SHA256(secret, "artifact-url:v1\n{id}\n{tenantId}\n{exp}"))`（常量时间比较）。`base=(prod?https:http)://请求 Host`，Host 经字符白名单校验后取自 `Host` 头（缺省回退 serverName:port）；`exp=now+artifact.url_ttl_minutes`。
- **下载端点（B12）**：`ArtifactController GET /artifacts/{rawId}?exp=&sig=`，位于管理面/MCP 路径之外，`AuthFilter` 直接放行；只认签名。
  - 任何失败（缺/错参数、格式错、签名不符、`now > exp+30s`、行不存在/已过期、storage_type 非 LOCAL、文件缺失）→ **404 空 body**。查行显式 `TenantContext.callUnscoped`，签名用行内 `tenantId` 校验，跨租户签名自然失败。
  - 成功：200 流式，`Accept-Ranges: bytes`、`Content-Length`、`Content-Type`、`Content-Disposition: attachment; filename="..."; filename*=UTF-8''...`、`Cache-Control: no-store`；不套信封。单段 Range（`a-b`/`a-`/`-n`）→ 206 + `Content-Range` + 精确长度；非法/多段/越界 → 416 空 body + `Content-Range: bytes */{size}`；空文件带 Range 视为不可满足（416）。
  - 成功（200/206）后经 `mcpAsync` 异步 `download_count+1`、`last_download_at`（`TenantContext.runAs`）；404/416 不计数。
- **SSRF（B1~B7）**：`SsrfGuard` + `PinnedDns` + `UrlBlobFetcher`（OkHttp 4.12.0，仅此通道新增依赖）。
  - 顺序：长度 ≤2048 → `http/https` → 拒绝 userinfo → 主机名黑名单（`localhost`/`*.localhost`/`metadata`/`metadata.google.internal`，去尾点）→ 端口白名单（显式或默认 80/443，来自 `SSRF_ALLOWED_PORTS`）→ `InetAddress.getAllByName` **一次**解析全部 A/AAAA → 逐 IP 黑名单（IPv4 0/8、10/8、100.64/10、127/8、169.254/16、172.16/12、192.168/16；IPv6 `::`、`::1`、fc00::/7、fe80::/10、多播/链路本地/站点本地；IPv4-mapped 与 IPv4-compatible 递归按 IPv4 段判定）→ OkHttp per-request client + `PinnedDns` 返回已校验列表（不再解析，Host 头/SNI 仍用原主机名）。
  - `followRedirects=false`/`followSslRedirects=false`：3xx → isError「URL 重定向被拒绝」；连接 3s / call 10s（read/write 10s）；无认证头，`User-Agent: mcp-rest-bridge/0.1.0`；响应流式读取，累计 > 生效 `artifact.size_warn_mb` MB → isError「下载内容超过大小上限」，不截断、不落盘、不重试。
  - 失败语义：全部抛 `ToolCallException` → `tools/call isError`；不发起上游业务请求。
  - 测试可注入：`SsrfGuard.allowingLoopbackForTests(ports, resolver)` 仅测试用（跳过私网/主机名黑名单，保留协议/端口/一次性解析）；生产 bean 由 `StartupGuard.properties().ssrfAllowedPorts()` 构造严格策略。
- **BLOB_FETCH 审计（B13）**：每次 URL 下载尝试（成功/失败）经 `AuditBatchWriter` 提交一条 `source=MCP, action=BLOB_FETCH`：`token_id/service_id/tool_id`、`target_type=URL`、`target_name=host+path`（截断 200，无 query/fragment/userinfo）、`method=GET`、`result=SUCCESS|FAIL`、`detail_json={host,path,httpStatus?,bytes?,reason?}`、`request_id`、`client_ip/user_agent`（有请求上下文时）。`AuditDetails` 白名单新增 `host/path/bytes/reason` 四个安全键；不记录 URL 原文/query/内容/凭据。
- **base64 与 BLOB_URL 输入（B8/REQ-B2）**：新增 `BlobResolver`；007 `buildFormData` 改用 `BlobResolver.decodeBase64` / `fetchUrl`。
  - base64：`Base64.getDecoder()` 严格标准字母表（拒绝空白/非法字符），缺省 padding 时补齐一次；解码后 > 生效 `artifact.size_warn_mb` MB → isError；不落盘。
  - BLOB_URL：下载字节交给 007 组 multipart/octet-stream；缺省文件名/类型/字段名仍按 `blobConfig` 缺省规则（`upload.bin`/`application/octet-stream`/原参数名）。
- **与 007 联调（B16）**：`McpToolRuntimeService` 在 `response.success/failure` 为 `blob + mode=uri` 时走 `ArtifactService.create` → `McpContentMapper.mapUri`：
  - `effective >= 2025-06-18` 且 `mcp.file_interface_enabled=true` → 单个 `resource_link` 块（`uri`、`name=file_name`、`mimeType`、`size=原始字节数`，无 `blob`/`content`）。
  - 否则（含 `2024-11-05`/`2025-03-26`，或开关关闭导致 effective 降为 `2025-03-26`）→ 文本块给 URL。
  - 文本/`base64` 路径保持 007 行为；`uri` 模式不再 isError。
- **清理（B14）**：`CleanupMapper` 新增 `selectExpiredArtifacts` / `deleteArtifactsByIds`；`CleanupService.cleanupExpiredArtifacts(now, storages)` 复用 002 的插件无关 SqlSession + `CleanupBatchExecutor`（每批 500、跨租户、只选 `expires_at < now`）。
  - 按 `ArtifactStorage.storageType()` 建 handler 表分派（无 LOCAL 硬编码）；**逐个先删文件、成功后才收集 id，批末删行**；文件不存在视为成功（幂等）；未知 `storage_type` 或删除失败 → 保留该行不阻塞其他行；`storage_key` 由 `LocalArtifactStorage` 重新规范到根内，越界/绝对路径拒绝（行保留，防遍历）。单批无可删文件时停止本轮（下个 cron 重试）。
  - `ArtifactCleanupScheduler` 在 `ApplicationReadyEvent` 后读取 `artifact.cleanup_cron`（GLOBAL 行，缺省 `0 30 3 * * ?`；非法值回落默认）并建立守护单线程调度；清理时用 `Clock` 的当前时刻。
- **配置（B15）**：`ConfigService` 新增 `artifact.ttl_hours`(168，1~720)、`artifact.url_ttl_minutes`(15，1~1440)、`artifact.cleanup_cron`；越界/非法回落默认；`artifact.size_warn_mb` 复用 007 的方法（1~1024，默认 20）。`artifactCleanupCron()` 直接查 GLOBAL 行（清理跨租户，不适用租户覆盖），其余按 TENANT > GLOBAL > default。
- **既有约束**：`MCP_STORAGE_BACKEND=s3` 拒绝启动、`MCP_S3_*` 不读取、`MCP_JWT_SECRET` 全模式必填，均已在 002 `EnvProperties` 实现并有既有测试覆盖。

## 口径 / 已知边界

- **5GB 验收**用「1MB 上限 + 1MB+1 字节流」代表「超限即中断、不截断、不落盘」，避免真实传输 5GB；逻辑同一路径。
- **HTTPS/SNI** 未做真机公网 TLS 测试（离线确定性用测试注入 DNS/本地 HttpServer 覆盖策略与重定向/超时/大小/DNS pin）；OkHttp `PinnedDns` 只改变连接地址，Host 头与 SNI 仍取自 URL 主机名。
- `BLOB_URL` 成功的完整 `tools/call` 路径未用公网主机端到端测试（生产严格策略必然拒绝本机测试服务器）；由 fetcher 测试（测试策略）+ `BLOB_FETCH` 成功审计集成测试（测试策略 fetcher + 真实 DB/audit writer）+ `tools/call` 拒绝路径/请求体构造测试组合覆盖。
- 下载端点仅 GET；仅单段 `Range`（多段按 416）。
- `artifact.cleanup_cron` 只在应用启动（`ApplicationReadyEvent`）读取一次，改配置需重启；且只认 GLOBAL，不按租户拆分清理任务（清理本身跨租户）。
- S3 仅保留 `ArtifactStorage` 分派接口与 `storage_type` 行兼容；无 S3 实现、不读 `MCP_S3_*`，未知 handler 的行保留待二期。
- `resources/read` 不在本期（001/006 已定案）。
- `uri` 输出仍要求上游 2xx；非 2xx 且沿用 blob 规格时按通用映射落产物并标记 `isError`（与 007 失败语义一致，未单独优化）。
- 未实现：产物重新签发接口、配额、多段 Range、断点续传、域名白名单（设计「不做」列表）。

## 本轮验证

- 新增 18 个测试（4 个测试类）：
  - `SsrfGuardTest`（5）：8+ 验收形态与额外（`[::1]`/`0.0.0.0`/8080/userinfo/metadata/localhost.）；IPv4/IPv6/mapped 黑名单矩阵；混合多 IP 全量校验；**DNS 仅解析一次并 pin**（rebind 桩第二次会返回 `127.0.0.1`）；公网 http/https 放行；长度/协议/端口/userinfo 原因码。
  - `UrlBlobFetcherTest`（7）：成功下载（UA、Content-Type/Disposition、只解析一次、审计 SUCCESS 无 query/credential）；302 拒绝且 Location 目标零请求、审计 FAIL；超限不截断、审计 `too_large`；call timeout（测试缩短 400ms、生产 3s/10s）审计 `timeout`；严格策略对 loopback 在 HTTP 前拒绝；userinfo 拒绝且审计无凭据；base64 严格/padding/超限。
  - `ArtifactIntegrationTest`（5，MySQL+PG）：uri 行/文件一致（sha256/size/ttl/来源/路径安全）+ 200 原文 + 三种 Range/416 + 篡改 sig/exp/id/缺参/未知 id/跨租户/过期链接/30s 容差/过期产物 → 404 空 body + 异步 `download_count`/`last_download_at` 且 404/416 不计数；写失败 isError；effective 版本矩阵（`2025-03-26` 文本，`2025-06-18`/`2025-11-25` `resource_link`）、`file_interface_enabled=false` 降级文本、租户 TTL/URL TTL/size 覆盖与越界回落、cron GLOBAL 读取/非法回落；BLOB_BASE64 缺省 padding、blobConfig 字段/文件名/类型、非法/超限 isError 且零上游、BLOB_URL 严格拒绝（loopback/端口）且零上游 + `BLOB_FETCH` FAIL 审计无 query/凭据；清理两租户到期文件+行、未到期保留、缺文件幂等、S3 handler 分派且**删除时行仍存在**（先文件后行）、未知类型/越界 key 保留。
  - `ArtifactBlobFetchIntegrationTest`（1，MySQL+PG）：真实 `AuditBatchWriter`/DB 的成功 `BLOB_FETCH` 行（token/tool/service、host+path、httpStatus/bytes、无 query/凭据；请求 UA 且无 Authorization）。
- **MySQL 与 PostgreSQL 全量回归均 176 tests / 56 suites / 0 errors / 0 failures**（见 `001-backend-scope/README.md` 尺寸/backlog）。
- `./harness/verify-spec.sh`、`python harness/check_spec.py`、断链检查通过。
