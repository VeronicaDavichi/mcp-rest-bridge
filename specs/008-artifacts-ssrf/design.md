# Design: 产物与二进制通道：本机存储、签名下载、SSRF 防护（008-artifacts-ssrf）

> 父 [001](../001-backend-scope/README.md) · 依赖 [002](../002-backend-foundation/README.md)、[003](../003-database-schema/README.md)、[007](../007-mcp-tool-runtime/README.md) · 依据：MCP 稿 §8/§9.2、A3/A23/M5/M22、接口稿 §4.1 配套 8、DB §8.15/§15.1。

## 目标与范围

输入侧 `url→blob` / `base64→blob`；输出侧 `base64` 内嵌 / `uri` 产物 + 短 TTL 签名 URL；`GET /artifacts/{id}` 下载；`mcp_artifact` 元数据、TTL、清理；SSRF 全套与 8 条验收；`BLOB_FETCH` 审计。

## 决策（B1~B16）

| # | 决策 |
| --- | --- |
| B1 | **SSRF 范围**：仅 `url→blob`（URL 来自模型，不可信）走全套防护；管理员配置的服务转发（007）与管理员发起的 `test-connection`（004）**不做私网黑名单**。 |
| B2 | **协议**：仅 `http`/`https`；拒绝含 userinfo 的 URL；拒绝非标准端口 —— URL 的**显式端口或 scheme 默认端口**必须在 `SSRF_ALLOWED_PORTS`（默认 `80,443`）内，否则 isError。 |
| B3 | **重定向**：默认且本期**一律不跟随**（不提供管理员开启开关；`follow_redirects` 列与开关不在本期）。收到 3xx → isError「URL 重定向被拒绝」。 |
| B4 | **DNS 防重绑定**：用 OkHttp（仅此通道，新增依赖 `com.squareup.okhttp3:okhttp:4.12.0`）per-request client + 自定义 `Dns`：先解析 `InetAddress.getAllByName(host)`（含全部 A/AAAA），**逐 IP** 过黑名单，任一命中即拒绝；把校验后的列表作为 `dns` 回调返回（OkHttp 不再自行解析）→ **用解析到的 IP 直连**，保留 `Host` 与 TLS SNI。 |
| B5 | **黑名单**：IPv4 `0.0.0.0/8`、`10.0.0.0/8`、`100.64.0.0/10`、`127.0.0.0/8`、`169.254.0.0/16`、`172.16.0.0/12`、`192.168.0.0/16`、`169.254.169.254`、`100.100.100.200`；IPv6 `::/128`、`::1/128`、`fc00::/7`、`fe80::/10`、IPv4-mapped 的上述段；主机名 `localhost`、`*.localhost`、`metadata.google.internal`、`metadata`。**全部 IP 校验**（含混合 A/AAAA）。 |
| B6 | **超时/大小**：连接 3s + 总超时 10s（`callTimeout`）；下载字节数上限 = 生效 `artifact.size_warn_mb`（默认 20）MB —— 超过 → isError「下载内容超过大小上限」，**不截断**；**流式丢弃、不落盘**（成功结果保存在内存供 007 组 multipart）。 |
| B7 | 失败语义：任何 SSRF/超时/大小/协议拒绝 → `tools/call` 的 `isError:true`（模型可读文案）；**不发起上游调用**；写一条 `BLOB_FETCH` 审计（见 B12）。 |
| B8 | `base64→blob`：标准 Base64（`Base64.getDecoder()`，容忍缺省 padding）；解码失败或解码后 > `artifact.size_warn_mb` MB → isError；不落盘。 |
| B9 | **产物生成时机**：仅当 `tools/call` 响应为 `blob` 且 `mode=uri`（005/007）时生成 `mcp_artifact` + 本机文件；`base64` 内嵌不落产物。写入失败 → isError「产物存储失败」。 |
| B10 | **存储布局**：`${MCP_STORAGE_LOCAL_ROOT}/artifacts/{tenantId}/{yyyyMMdd}/{artifactId}`；`storage_key` = 相对 `MCP_STORAGE_LOCAL_ROOT` 的上述路径；先写 `.tmp` 再原子 move；`storage_type=LOCAL`（S3 本期拒启，仅留分派接口）；`sha256` 原文；`size_bytes` 原始字节数；`file_name` 优先上游 `Content-Disposition`（清洗，≤255、去路径），否则 `{toolName}_{artifactId}`；`content_type` 上游去参数、缺省 `application/octet-stream`；`expires_at = now + artifact.ttl_hours`（默认 168h，范围 1~720）；`service_id/tool_id/token_id` 记录来源。 |
| B11 | **签名 URL**：`{base}/artifacts/{artifactId}?exp={unixSeconds}&sig={hex}`；`sig = hex(HMAC-SHA256(secret, "artifact-url:v1\n" + artifactId + "\n" + tenantId + "\n" + exp))`；`exp = now + artifact.url_ttl_minutes`（默认 15，范围 1~1440）；`secret = MCP_JWT_SECRET`（域分隔标签；**002 改为所有模式必填**）；`base = (prod ? "https://" : "http://") + 请求 Host`（nginx 必须透传 Host；非 prod 本地 http 便于联调）。 |
| B12 | **下载端点** `GET /artifacts/{id}?exp=&sig=`：`AuthFilter` 显式放行（不在 `/api/v1` 下）；**只认签名**；`sig/exp` 缺失/格式错/签名不符/`exp` 过期（`now > exp + 30s` 容差）→ 一律 **404** 空 body（不泄露存在性/租户）；artifact 不存在/已过期/跨租户 → 404；成功 → 流式 200（支持单段 `Range` → 206 + `Content-Range`，非法 416；`Accept-Ranges: bytes`、`Content-Length`、`Content-Type`、`Content-Disposition: attachment; filename=...; filename*=UTF-8''...`）；**不套信封**；成功下载异步 `download_count+1`、`last_download_at`；404/416 不计数。 |
| B13 | **审计 `BLOB_FETCH`**：`source=MCP, action=BLOB_FETCH`，记录 `token_id/tool_id/service_id`、`target_type=URL`、`target_name=host+path`（**不含 query/fragment**，防凭据落日志）、`result=SUCCESS|FAIL`、`detail_json={host,path,httpStatus?,bytes?,reason?}`；不记 URL 原文 query、不记内容。 |
| B14 | **清理**：复用 002 的 `CleanupMapper` + `artifact.cleanup_cron`（默认 `0 30 3 * * ?`）；按 `storage_type` 分派（`LOCAL` 删文件、`S3` 二期；**禁止硬编码 LOCAL**）；**先删文件后删行**；文件不存在视为成功（幂等）；`storage_key` 解析后必须仍在 `MCP_STORAGE_LOCAL_ROOT` 内（防遍历）；每批 500；跨租户。 |
| B15 | **配置**（读 010 的 ConfigService，租户覆盖）：`artifact.size_warn_mb`(20)、`artifact.ttl_hours`(168，1~720)、`artifact.url_ttl_minutes`(15，1~1440)、`artifact.cleanup_cron`；`MCP_STORAGE_BACKEND=local`、`MCP_STORAGE_LOCAL_ROOT`、`MCP_JWT_SECRET` 来自 env。 |
| B16 | **版本/方言**：`uri` 模式返回 `resource_link` 仅当 `effective` ≥ `2025-06-18` 且 `mcp.file_interface_enabled=true`（本条件已由 effective 推导）；否则 `text` 块给 URL；`base64` 模式按 007 RT14（image/audio/内嵌 resource）。`resources/read` 不存在（本期兜底缺失，如实）。 |

## `url→blob` 处理顺序（命中即 isError）

1. 解析 URL（语法/协议/userinfo/长度 ≤2048）→ 2. 端口白名单 → 3. 主机名黑名单 → 4. DNS 解析全部 IP → 逐 IP 黑名单 → 5. 构造 pinned OkHttp client（不重定向、connect 3s、call 10s）→ 6. 发 GET（无认证头；`User-Agent: mcp-rest-bridge/0.1.0`）→ 7. 3xx 拒绝 → 8. 流式读取，累计 > 上限立即中断 → 9. 成功返回 bytes/mime/filename；失败写审计。

**8 条验收（全部必须被拒）**：`http://localhost:8080/`；`http://127.0.0.1/`；`http://169.254.169.254/latest/meta-data/`；解析到 `10.x` 的内网域名；302 跳 `127.0.0.1`；首次公网/二次 `127.0.0.1` 的 rebind 域名；返回 5GB（isError，不截断）；`file:///etc/passwd`。另加：`http://[::1]/`、`http://0.0.0.0/`、显式端口 8080（不在白名单）、userinfo URL。

## 数据与清理

- `mcp_artifact`：按 003；`storage_type` 只会写 `LOCAL`；`sha256`、`size_bytes`、`expires_at`、`download_count` 默认 0。
- 产物 TTL 与签名 URL TTL 是两件事：文件存活 `artifact.ttl_hours`；链接 `artifact.url_ttl_minutes`；链接到期文件仍在（可重新生成，但**无重新签发接口**，本期只随调用产生）。
- 清理不按 "过期链接" 删文件；按 `expires_at < now` 删；先文件后行；缺失幂等。

## 验收

- SSRF 8+ 用例全拒；正常公网 URL（测试 WireMock 绑定 0.0.0.0 的临时端口会被端口白名单挡住 → 白名单测试用临时 `SSRF_ALLOWED_PORTS` 含该端口 + 非私网地址？测试可用 `SSRF_ALLOWED_PORTS` 放开并将 host 映射到公网 IP/容器；或对 DNS 解析注入测试桩）；DNS pin 断言（rebind 不二次解析）；5GB/超上限不截断。
- `base64→blob`：合法/非法 padding/超限。
- 产物：`mcp_artifact` 行 + 文件路径安全；`storage_key` 不含 `..`；写入原子；TTL 边界。
- 签名：签/验一致；篡改 exp/sig/id → 404；过期 → 404；跨租户签名（用 A 的 id + B 的租户签名无法生成；改 tenant 无效）；30s 容差；Range 合法/非法；无信封。
- 清理：两租户过期文件+行全清；未过期不动；缺文件成功；`storage_type` 分派可测试（S3 用假实现/二期）。
- 审计：`BLOB_FETCH` 含 host/path 无 query；无凭据/内容。
- 与 007 联测：`uri` 仅 ≥2025-06-18 + 开关开返回 `resource_link`；否则文本 URL；`base64` 告警阈值。

## 不做 / 后续

- S3 实现（只留 `storage_type` 分派与 6 个 env 预留键）；`resources/read` 兜底；重定向可配置；域名白名单（A3 可选第 8 条）本期不做；`Range` 多段/断点续传（仅单段）；产物重新签发接口；下载鉴权扩展；产物配额；`file://` / 自定义 scheme。
