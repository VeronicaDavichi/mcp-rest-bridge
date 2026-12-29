# Tasks: 产物与二进制通道（008-artifacts-ssrf）

> Related: [requirements.md](./requirements.md) · [design.md](./design.md) · 父 [001](../001-backend-scope/README.md)

## Implementation Strategy

- 先 SSRF 取数器（可独立测）→ base64 → 产物存储/签名 → 下载 Range → 清理 → 与 007 联调内容输出。
- SSRF 用 OkHttp + pinned Dns（仅本通道）；其它上游仍用 007 的 java.net.http。
- 验证：本地测试域名/测试 DNS 桩覆盖 rebind；WireMock 用白名单端口；Testcontainers 双库。

## Phase B1: SSRF 下载器

- [x] **T-B1** URL 校验器（协议/端口/黑名单/主机名/userinfo）+ 端口白名单
  - Test: 8 条验收 + `[::1]`/`0.0.0.0`/8080/userinfo 全拒
  - Refs: REQ-B1
- [x] **T-B2** OkHttp pinned-Dns 下载（全 IP 校验、IP 直连、Host/SNI、不重定向、3s/10s、20MB 上限、流式丢弃）
  - Test: rebind 桩不二次解析；302 拒绝；5GB 拒绝不截断；超时不落盘
  - Refs: REQ-B1
- [x] **T-B3** `BLOB_FETCH` 审计（host+path 无 query、无内容）+ 失败语义 isError
  - Test: 成功/失败各一条；URL query 不出现
  - Refs: REQ-B1

## Phase B2: base64 与产物写入

- [x] **T-B4** `base64→blob` 解码/上限/isError + `BlobResolver` 接口（供 007 组 multipart）
  - Test: 合法/非法 padding/超限；filename/contentType 缺省
  - Refs: REQ-B2
- [x] **T-B5** 产物写：`mcp_artifact` 行 + 原子文件写 + 路径安全 + `sha256/size/expires_at` + 存储失败 isError
  - Test: 行/文件一致；越界 storage_key 拒；模拟写失败
  - Refs: REQ-B3

## Phase B3: 签名与下载

- [x] **T-B6** HMAC 签名生成/校验 + `GET /artifacts/{id}`（AuthFilter 放行、404 不泄露、Range 206/416、Content-* 头、无信封）
  - Test: 篡改/过期/跨租户/不存在 → 404；Range 三形态；30s 容差；download_count 异步
  - Refs: REQ-B3

## Phase B4: 清理与联调

- [x] **T-B7** 产物清理（storage_type 分派、先文件后行、幂等、跨租户、cron/配置）
  - Test: 两租户过期全清、未过期不动；缺文件成功；S3 分派桩
  - Refs: REQ-B4
- [x] **T-B8** 与 007 联调：`uri` 版本门槛/文本降级/`resource_link`、`base64` 告警阈值、config 值生效
  - Test: effective 版本矩阵；开关热生效；租户覆盖
  - Refs: REQ-B3, REQ-B4

## Verification Checklist

- [x] 所有 tasks 完成；REQ-B1~REQ-B4 通过
- [x] SSRF 8+、签名/Range、清理、审计全绿；`./harness/verify-spec.sh` exit 0
