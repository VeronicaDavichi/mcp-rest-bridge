# Derived Requirements: 产物与二进制通道（008-artifacts-ssrf）

> Related: [design.md](./design.md) · 父 [001](../001-backend-scope/README.md) · 依据：MCP 稿 §8、A3/A23/M5/M22、接口稿 §4.1 配套 8、DB §8.15/§15.1。

## Derived Requirements

### REQ-B1: `url→blob` 的 SSRF 全套（P0）

**User Story**: 模型给的 URL 不能拿我们的服务器探内网/打云元数据。

**Acceptance Criteria**:
1. GIVEN 8 条验收 URL（localhost / 127.0.0.1 / 169.254.169.254 / 解析到 10.x / 302→127 / rebind / 5GB / `file://`）WHEN 走 `url→blob` THEN 全部拒绝（isError；**不发起上游调用**）；另拒绝 `[::1]`、`0.0.0.0`、非白名单端口、带 userinfo 的 URL。
2. GIVEN 任一 URL THEN 只允许 http/https；显式端口或默认端口须在 `SSRF_ALLOWED_PORTS`；**一律不跟随重定向**（3xx → isError）；DNS 解析**全部 IP** 过黑名单；用解析出的 IP 直连、保留 Host/SNI（OkHttp pinned Dns，不二次解析）。
3. GIVEN 下载 THEN 连接 3s / 总 10s；累计字节 > 生效 `artifact.size_warn_mb`（默认 20MB）→ isError、不截断；不落盘；失败/成功都写 `BLOB_FETCH` 审计（host+path，无 query/内容/凭据）。

**Priority**: P0

### REQ-B2: `base64→blob`（P0）

**User Story**: 模型传 base64 也能作为文件提交上游。

**Acceptance Criteria**:
1. GIVEN 合法标准 Base64、解码后 ≤ `artifact.size_warn_mb` MB THEN 返回 bytes；GIVEN 非法 base64 或超限 THEN `isError:true`。
2. GIVEN 007 组装 multipart/octet-stream THEN 使用解析后的 bytes、`fileName`/`contentType`/`fieldName` 按 `blobConfig` 缺省规则；不落盘。

**Priority**: P0

### REQ-B3: 产物、签名 URL 与下载（P0）

**User Story**: 大产物用短时签名 URL 交付，不塞进模型上下文。

**Acceptance Criteria**:
1. GIVEN `mode=uri` 的 blob 响应 THEN 写 `mcp_artifact`（`LOCAL`、`sha256`、`size_bytes`、`expires_at=now+ttl_hours`、来源 service/tool/token）与文件 `artifacts/{tenantId}/{yyyyMMdd}/{artifactId}`（原子写、路径不出根）；`storage_type=LOCAL`；写入失败 → isError。
2. GIVEN 有效签名 URL THEN `GET /artifacts/{id}?exp=&sig=` 200 流式（支持单段 Range→206、`Content-Range`、非法 416）；`Content-Type`/`Content-Disposition`/`Accept-Ranges`；不套信封、不要求 cookie/header；签名算法 = HMAC-SHA256(secret, `artifact-url:v1\n{id}\n{tenantId}\n{exp}`)；`exp` 过期（>30s 容差）→ 404。
3. GIVEN 无/错 sig、过期、artifact 不存在、已过期、篡改 exp/id THEN 一律 **404** 空 body（不泄露存在性/租户）；跨租户无法生成有效签名；下载成功异步 `download_count+1`/`last_download_at`，404/416 不计数。
4. GIVEN URL 生成 THEN `base=(prod?https:http)://请求Host`；`exp=now+url_ttl_minutes`；`resource_link` 仅 effective ≥2025-06-18，否则文本 URL。

**Priority**: P0

### REQ-B4: 清理与配置（P0）

**User Story**: 产物到期可回收，配置有安全边界。

**Acceptance Criteria**:
1. GIVEN `artifact.ttl_hours`（1~720，默认 168）/`url_ttl_minutes`（1~1440，默认 15）/`size_warn_mb`（20）/`cleanup_cron`（默认 03:30）THEN 取值来自 ConfigService（租户覆盖），越界由 010 拒 `40001`。
2. GIVEN 清理任务 WHEN 到期 THEN 按 `storage_type` 分派（禁止硬编码 LOCAL）、**先删文件后删行**、文件缺失幂等、跨租户、每批 500；只删 `expires_at < now`；`storage_key` 必须仍在根内（防遍历）。
3. GIVEN `MCP_STORAGE_BACKEND=s3` THEN 拒绝启动；`MCP_S3_*` 本期不读；`mcp.file_interface_enabled=false` 时 `uri` 输出降级为文本 URL。

**Priority**: P0

## Success Criteria

- [ ] REQ-B1~REQ-B4 通过；SSRF 8+ 用例、签名/Range、清理、审计测试全绿
- [ ] `./harness/verify-spec.sh` exit 0
