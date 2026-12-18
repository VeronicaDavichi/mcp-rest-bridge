# 会话记录（Exported Sessions）

> 这里存放从 **DeepSeek Harness（DSH）**导出的会话聊天记录，每个会话一个文件夹。
> 导出工具：[`tools/export-session.mjs`](./tools/export-session.mjs)（只读原始会话日志，不改动它）。

## 会话列表

| 会话目录 | 时间范围（UTC+8） | 轮次 | 内容 | 文件 |
| --- | --- | --- | --- | --- |
| [`2026-10-15_2026-12-18_session-358803ce`](./2026-10-15_2026-12-18_session-358803ce/README.md) | 2026-10-15 ~ 2026-12-18 | 52 | **MCP REST Bridge 设计评审与定稿** —— 从首版 4 份设计文档到设计基线 v0.1 定稿、管理面 MCP 设计、表格修复与版本统一的完整对话 | [`chat.md`](./2026-10-15_2026-12-18_session-358803ce/chat.md) · [`chat.jsonl`](./2026-10-15_2026-12-18_session-358803ce/chat.jsonl) |

## 每个会话包含什么

| 文件 | 说明 |
| --- | --- |
| `README.md` | 会话元信息、收录范围、脱敏说明、重新导出方法 |
| `chat.md` | **可读版**：按轮次分节，带时间戳、对话索引、元数据表 |
| `chat.jsonl` | **结构化版**：每行一条消息 `{turn, seq, time, role, text}` |

## 导出约定

- **范围**：只收**人类用户消息**与**助手可见正文**；**不含** reasoning、工具调用与结果、系统/开发者提示、子 Agent 内部消息、上下文压缩摘要、运行时提醒。
- **不是原始日志**：原始 `session.v4.jsonl.zstd` 含完整工具调用与系统提示，**不入库**；入库的只有整理后的聊天正文。
- **隐私**：导出前做高置信度凭据扫描（命中即中止，除非人工确认 `--force`），本机用户名路径默认脱敏为 `C:\Users\<user>`。
- **新增会话**：把导出目录放到 `sessions/<起始日期>_<结束日期>_<session短ID>/`，并在此表登记一行。

## 重新导出 / 导出其他会话

```powershell
# 在仓库根目录执行；Node.js 24+（用到内置 zstd）
node sessions/tools/export-session.mjs --out "sessions\<输出目录>" --title "<标题>"
```

- 在 DSH 会话里运行且未传 `--session` 时，脚本按 `$DSH_HOME`（默认 `%USERPROFILE%\.dsh`）与 `$DSH_SESSION_ID` 自动定位**当前会话**；
- 也可以显式指定：`--session "<会话目录或 session.v4.jsonl.zstd 的路径>"`；
- 脚本先在内存中解压、过滤、脱敏，再写出两个文件，**不修改**原始日志；
- ⚠️ 推送到 GitHub 前请人工过目——扫描只覆盖常见高置信度凭据模式，不等于万无一失。
