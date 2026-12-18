#!/usr/bin/env node
/**
 * 把 DeepSeek Harness (DSH) v4 会话日志导出成聊天记录。
 *
 * 输入：<session-dir>/session.v4.jsonl.zstd（zstd 压缩的 JSONL）
 * 输出：<out>/chat.md（可读版）与 <out>/chat.jsonl（结构化版）
 *
 * 只导出「人类用户消息」与「助手可见正文」：
 *   - 用户消息 = user/message 且 source.kind === "user"
 *     （外加只出现在 agent/inbox/spliced、从未送达模型的用户消息，会标注 delivered:false）
 *   - 助手正文 = assistant/message 里的 text 块
 * 不导出：reasoning、tool/call、tool/result、system/developer 消息、
 *         子 Agent 内部消息、上下文压缩摘要、运行时提醒。
 *
 * 安全：默认会把 C:\Users\<name> 这类本机用户名路径脱敏成 C:\Users\<user>，
 *       并在写出前扫描高置信度凭据；一旦命中就中止（除非 --force）。
 *
 * 用法：
 *   node sessions/tools/export-session.mjs \
 *     --session "<session目录或 session.v4.jsonl.zstd 路径>" \
 *     --out "sessions/<输出目录>" \
 *     --title "会话标题"
 *   --session 省略时，按 $DSH_HOME（默认 ~/.dsh）与 $DSH_SESSION_ID 自动定位。
 */

import fs from "node:fs";
import path from "node:path";
import os from "node:os";
import zlib from "node:zlib";
import { fileURLToPath } from "node:url";

const TZ_OFFSET_MS = 8 * 3600 * 1000; // UTC+8（Asia/Shanghai）
const SESSION_FILE = "session.v4.jsonl.zstd";
const USAGE = [
  "用法：node sessions/tools/export-session.mjs [--session <目录|文件>] --out <输出目录> [--title <标题>] [--force]",
  "  --session  会话目录或 session.v4.jsonl.zstd 路径（省略时按 DSH_HOME + DSH_SESSION_ID 自动定位）",
  "  --out      输出目录（会写入 chat.md 与 chat.jsonl）",
  "  --title    chat.md 标题（默认：会话记录）",
  "  --force    凭据扫描命中时仍然写出（默认中止）",
].join("\n");

function fail(message) {
  console.error("导出失败：" + message);
  process.exit(1);
}

function parseArgs(argv) {
  const args = {};
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a === "--session") args.session = argv[++i];
    else if (a === "--out") args.out = argv[++i];
    else if (a === "--title") args.title = argv[++i];
    else if (a === "--force") args.force = true;
    else if (a === "--help" || a === "-h") args.help = true;
    else fail("未知参数 " + a + "\n" + USAGE);
  }
  return args;
}

function resolveSessionFile(arg) {
  if (arg) {
    const abs = path.resolve(arg);
    if (!fs.existsSync(abs)) fail("找不到 " + abs);
    return fs.statSync(abs).isDirectory() ? path.join(abs, SESSION_FILE) : abs;
  }
  const home = process.env.DSH_HOME || path.join(os.homedir(), ".dsh");
  const id = process.env.DSH_SESSION_ID;
  if (!id) fail("未传 --session，且当前环境没有 DSH_SESSION_ID\n" + USAGE);
  const root = path.join(home, "sessions");
  if (!fs.existsSync(root)) fail("找不到会话根目录 " + root);
  for (const dir of fs.readdirSync(root)) {
    const candidate = path.join(root, dir, id, SESSION_FILE);
    if (fs.existsSync(candidate)) return candidate;
  }
  fail("找不到会话 " + id + " 的 " + SESSION_FILE + "（在 " + root + " 下）");
}

function pad(n, width = 2) {
  return String(n).padStart(width, "0");
}

function localParts(ms) {
  const d = new Date(ms + TZ_OFFSET_MS);
  return {
    y: d.getUTCFullYear(),
    mo: pad(d.getUTCMonth() + 1),
    da: pad(d.getUTCDate()),
    hh: pad(d.getUTCHours()),
    mi: pad(d.getUTCMinutes()),
    ss: pad(d.getUTCSeconds()),
  };
}

function isoCst(ms) {
  const p = localParts(ms);
  return `${p.y}-${p.mo}-${p.da}T${p.hh}:${p.mi}:${p.ss}+08:00`;
}

function timeCst(ms) {
  const p = localParts(ms);
  return `${p.hh}:${p.mi}:${p.ss}`;
}

function dateCst(ms) {
  const p = localParts(ms);
  return `${p.y}-${p.mo}-${p.da}`;
}

function dateTimeCst(ms) {
  const p = localParts(ms);
  return `${p.y}-${p.mo}-${p.da} ${p.hh}:${p.mi}:${p.ss}`;
}

/** 把 Markdown 标题降级（代码围栏内不动），避免助手正文的一级标题打乱文档层级。 */
function demoteHeadings(md, shift) {
  let fence = null; // { ch, len }
  return md
    .split("\n")
    .map((line) => {
      const f = line.match(/^ {0,3}(`{3,}|~{3,})(.*)$/);
      if (f) {
        if (!fence) {
          fence = { ch: f[1][0], len: f[1].length };
        } else if (f[1][0] === fence.ch && f[1].length >= fence.len && /^\s*$/.test(f[2])) {
          fence = null;
        }
        return line;
      }
      if (fence) return line;
      const h = line.match(/^(#{1,6})(\s+.*)$/);
      if (!h) return line;
      return "#".repeat(Math.min(6, h[1].length + shift)) + h[2];
    })
    .join("\n");
}

// 高置信度凭据模式（只用于告警/拦截，不用于改写正文）。
const SECRET_PATTERNS = [
  ["sk- 风格密钥", /\bsk-[A-Za-z0-9_-]{16,}\b/g],
  ["Bearer token", /\bBearer\s+[A-Za-z0-9._~+/=-]{16,}/g],
  ["agt_/mcp_ 前缀凭据", /\b(?:agt|mcp)_[a-z0-9]+_[A-Za-z0-9]{12,}\b/g],
  ["AWS Access Key", /\bAKIA[0-9A-Z]{16}\b/g],
  ["Cookie 头", /\b(?:Set-)?Cookie\s*:\s*[^\s;=]+=[^\s;]{6,}/gi],
  ["CSRF token 头", /\bX-CSRF-Token\s*:\s*[A-Za-z0-9._-]{8,}/gi],
  ["私钥块", /-----BEGIN [A-Z ]*PRIVATE KEY-----/g],
  [
    "赋值式密钥",
    /\b(?:password|passwd|secret|api[_-]?key|access[_-]?token|refresh[_-]?token|auth[_-]?token)\b\s*[=:]\s*["'][^"']{6,}["']/gi,
  ],
];

function scanSecrets(text) {
  const hits = [];
  for (const [label, re] of SECRET_PATTERNS) {
    re.lastIndex = 0;
    let m;
    while ((m = re.exec(text)) !== null) {
      const v = m[0];
      const masked = v.length <= 8 ? "…" : v.slice(0, 4) + "…" + v.slice(-2);
      hits.push({ label, preview: masked });
      if (hits.length > 50) return hits;
    }
  }
  return hits;
}

function main() {
  const args = parseArgs(process.argv.slice(2));
  if (args.help) {
    console.log(USAGE);
    return;
  }
  if (!args.out) fail("缺少 --out\n" + USAGE);

  const sessionFile = resolveSessionFile(args.session);
  if (!fs.existsSync(sessionFile)) fail("找不到 " + sessionFile);

  const compressed = fs.readFileSync(sessionFile);
  let text;
  try {
    text = zlib.zstdDecompressSync(compressed).toString("utf8");
  } catch (e) {
    fail("解压 " + sessionFile + " 失败：" + e.message);
  }

  const events = [];
  const rawLines = text.split("\n");
  for (let i = 0; i < rawLines.length; i++) {
    const line = rawLines[i];
    if (!line.trim()) continue;
    try {
      events.push(JSON.parse(line));
    } catch {
      fail("会话日志第 " + (i + 1) + " 行不是合法 JSON");
    }
  }

  const header = events.find((e) => e.type === "session");
  if (!header || header.version !== 4) fail("不是 DSH v4 会话日志（缺少 version=4 的 session 头）");

  // ---- 脱敏：本机用户名路径 ----
  let redactions = 0;
  const redact = (s) =>
    String(s).replace(/\b[A-Za-z]:\\Users\\[^\\\s"'`<>]+/g, (m) => {
      redactions++;
      return m.slice(0, 3) + "Users\\<user>";
    });

  // ---- 遍历事件 ----
  const turns = [];
  let current = null;
  const entries = [];
  const deliveredUserIds = new Set();
  const splicedUsers = [];

  for (const ev of events) {
    switch (ev.type) {
      case "turn/start": {
        current = {
          turn: ev.data.turn,
          startSeq: ev.seq,
          startTime: ev.time,
          endSeq: null,
          endTime: null,
          reason: null,
        };
        turns.push(current);
        break;
      }
      case "turn/end": {
        const t = turns.find((x) => x.turn === ev.data.turn) || current;
        if (t) {
          t.endSeq = ev.seq;
          t.endTime = ev.time;
          t.reason = ev.data.reason || null;
        }
        break;
      }
      case "user/message": {
        if (ev.data?.source?.kind !== "user") break;
        const body = (ev.data.content || [])
          .filter((c) => c.type === "text")
          .map((c) => c.text || "")
          .join("");
        deliveredUserIds.add(ev.data.id);
        entries.push({
          turn: current?.turn ?? null,
          seq: ev.seq,
          time: ev.time,
          role: "user",
          delivered: true,
          text: body,
        });
        break;
      }
      case "assistant/message": {
        const body = (ev.data?.message?.content || [])
          .filter((c) => c.type === "text" && c.text && c.text.trim())
          .map((c) => c.text)
          .join("\n\n");
        if (body) {
          entries.push({
            turn: current?.turn ?? null,
            seq: ev.seq,
            time: ev.time,
            role: "assistant",
            text: body,
          });
        }
        break;
      }
      case "agent/inbox/spliced": {
        for (const m of ev.data?.inserted || []) {
          if (m?.source?.kind !== "user") continue;
          splicedUsers.push({
            seq: ev.seq,
            time: ev.time,
            id: m.id,
            text: (m.content || [])
              .filter((c) => c.type === "text")
              .map((c) => c.text || "")
              .join(""),
          });
        }
        break;
      }
      default:
        break;
    }
  }

  // 只出现在投递队列里的用户消息（本轮可能失败、从未变成 user/message）
  for (const s of splicedUsers) {
    if (deliveredUserIds.has(s.id)) continue;
    const t = turns.find((x) => x.startSeq > s.seq) || turns[turns.length - 1] || null;
    let note;
    if (t?.reason && t.reason.kind !== "completed") {
      const code = t.reason.error?.code || t.reason.kind;
      const msg = t.reason.error?.message || "";
      note = "本轮失败（" + code + (msg ? "：" + msg : "") + "），消息未送达模型，未产生回复。";
    } else if (t && t.endSeq == null) {
      note = "本轮尚未结束（快照时仍在进行中）。";
    } else {
      note = "该消息未出现在 user/message 事件中（仅记录于投递队列）。";
    }
    entries.push({
      turn: t?.turn ?? null,
      seq: s.seq,
      time: s.time,
      role: "user",
      delivered: false,
      note,
      text: s.text,
    });
  }

  entries.sort((a, b) => a.seq - b.seq);

  // 脱敏 + 扫描
  for (const e of entries) e.text = redact(e.text);
  const scanText = entries.map((e) => e.text).join("\n");
  const secretHits = scanSecrets(scanText);
  if (secretHits.length > 0) {
    console.error("⚠️ 凭据扫描命中 " + secretHits.length + " 处，拒绝写出（如确认无误可加 --force）：");
    for (const h of secretHits) console.error("   - " + h.label + " " + h.preview);
    if (!args.force) process.exit(2);
    console.error("已指定 --force，继续写出。");
  }

  const userEntries = entries.filter((e) => e.role === "user");
  const assistantEntries = entries.filter((e) => e.role === "assistant");
  const deliveredCount = userEntries.filter((e) => e.delivered !== false).length;
  const undeliveredCount = userEntries.length - deliveredCount;

  const models = [];
  for (const ev of events) {
    if (ev.type !== "assistant/message") continue;
    const m = ev.data?.message?.source?.model;
    if (m && !models.includes(m)) models.push(m);
  }

  const firstTime = header.createdAt || turns[0]?.startTime || entries[0]?.time;
  const lastTime = Math.max(
    ...entries.map((e) => e.time || 0),
    ...turns.map((t) => t.endTime || 0),
  );
  const lastTurn = turns[turns.length - 1] || null;
  const lastInProgress = !!lastTurn && lastTurn.endSeq == null;
  const nowMs = Date.now();
  const title = args.title || "会话记录";
  const cwd = redact(header.cwd || "");

  const stats = {
    sessionId: header.id,
    agentPreset: header.agentPreset ?? null,
    source: sessionFile,
    outDir: path.resolve(args.out),
    title,
    firstTime: isoCst(firstTime),
    lastTime: isoCst(lastTime),
    exportedAt: isoCst(nowMs),
    turns: turns.length,
    userMessages: userEntries.length,
    userMessagesDelivered: deliveredCount,
    userMessagesUndelivered: undeliveredCount,
    assistantMessages: assistantEntries.length,
    chars: entries.reduce((n, e) => n + e.text.length, 0),
    redactions,
    models,
    lastTurnInProgress: lastInProgress,
    secretHits: secretHits.length,
  };

  // ---- chat.jsonl（原始正文，未降级标题） ----
  const jsonl =
    entries
      .map((e) => {
        const o = { turn: e.turn, seq: e.seq, time: isoCst(e.time), role: e.role };
        if (e.delivered === false) {
          o.delivered = false;
          o.note = e.note;
        }
        o.text = e.text;
        return JSON.stringify(o);
      })
      .join("\n") + "\n";

  // ---- chat.md ----
  const md = [];
  const push = (...lines) => md.push(...lines);

  push(`# ${title}`, "");
  push(
    "> **DeepSeek Harness (DSH) 会话聊天记录 · 自动导出**",
    "> 可读版；结构化版本见同目录 [`chat.jsonl`](./chat.jsonl)。",
    "",
  );
  push("| 项 | 值 |", "| --- | --- |");
  push(`| 会话 ID | \`${header.id}\` |`);
  push(`| 工作目录 | \`${cwd}\` |`);
  push(`| Agent 预设 | ${header.agentPreset ? "`" + header.agentPreset + "`" : "—"} |`);
  push(
    `| 时间范围 | ${dateTimeCst(firstTime)} ~ ${dateTimeCst(lastTime)}（UTC+8） |`,
  );
  push(`| 模型 | ${models.length ? models.map((m) => "`" + m + "`").join(" → ") : "—"} |`);
  push(`| 导出时间 | ${dateTimeCst(nowMs)}（UTC+8） |`);
  push(`| 轮次 | ${stats.turns} |`);
  push(
    `| 用户消息 | ${stats.userMessages}（已送达 ${stats.userMessagesDelivered}${undeliveredCount ? `，未送达 ${undeliveredCount}` : ""}） |`,
  );
  push(`| 助手正文 | ${stats.assistantMessages} 条 |`);
  push(`| 正文字数 | ${stats.chars.toLocaleString("en-US")} 字符 |`);
  push("");
  push(
    "> **导出范围**：仅**人类用户发出的消息**与**助手回复的可见正文**。",
    "> 不包含：推理过程（reasoning）、工具调用与工具返回、系统/开发者提示、子 Agent 内部消息、上下文压缩摘要、运行时的系统提醒。",
    ">",
    "> **脱敏与渲染**：",
    `> - 导出前已扫描高置信度凭据（sk- 密钥 / Bearer / agt_ / mcp_ / Cookie / CSRF / 私钥 / 赋值式密钥）：命中 ${secretHits.length} 处；`,
    `> - 本机用户名路径已脱敏为 \`C:\\Users\\<user>\`（共 ${stats.redactions} 处）；`,
    "> - 助手正文的 Markdown 标题已统一**降 2 级**（代码块内不动），适配本文档层级；正文文字未改动；首尾空白已修剪；",
    "> - 正文中形如 `docs/…` 的链接是对话当时相对**仓库根**的写法，在本文件里不一定能直接跳转，请到仓库对应目录查看。",
    ">",
    `> **重新导出**：\`node sessions/tools/export-session.mjs --session <会话目录> --out <本目录> --title "${title}"\``,
    "",
  );

  // 索引
  push("## 对话索引", "");
  push("| 轮次 | 日期（UTC+8） | 用户消息 | 助手正文 |", "| --- | --- | --- | --- |");
  const cell = (s) => String(s).replace(/\r?\n/g, " ").replace(/\|/g, "\\|").trim();
  const truncate = (s, n) => (s.length > n ? s.slice(0, n) + "…" : s);
  for (const t of turns) {
    const es = entries.filter((e) => e.turn === t.turn);
    const users = es.filter((e) => e.role === "user");
    const assistants = es.filter((e) => e.role === "assistant");
    let userCell;
    if (users.length === 0) {
      userCell = "（无用户消息）";
    } else {
      userCell = users
        .map((u) => (u.delivered === false ? "⚠️ 未送达：" : "") + truncate(cell(u.text), 36))
        .join(" ／ ");
      userCell = cell(userCell);
    }
    push(
      `| [第 ${t.turn} 轮](#turn-${t.turn}) | ${dateCst(t.startTime)} | ${userCell} | ${assistants.length ? assistants.length + " 条" : "—"} |`,
    );
  }
  push("", "---", "");

  // 正文
  for (const t of turns) {
    const es = entries.filter((e) => e.turn === t.turn);
    push(`<a id="turn-${t.turn}"></a>`, `## 第 ${t.turn} 轮 · ${dateCst(t.startTime)}`, "");
    if (es.length === 0) {
      push("（本轮没有记录到用户或助手正文）", "");
    }
    for (const e of es) {
      const body = e.text.replace(/^\s+|\s+$/g, "");
      if (e.role === "user") {
        push(`**🧑 用户** · \`${timeCst(e.time)}\``, "", body, "");
        if (e.delivered === false) push(`> ⚠️ ${e.note}`, "");
      } else {
        push(`**🐋 助手** · \`${timeCst(e.time)}\``, "", demoteHeadings(body, 2), "");
      }
    }
    const hasUndeliveredNote = es.some((e) => e.delivered === false);
    if (t.reason && t.reason.kind !== "completed" && !hasUndeliveredNote) {
      const code = t.reason.error?.code || t.reason.kind;
      const msg = t.reason.error?.message || "";
      push(`> ⚠️ 本轮以错误结束（\`${code}\`${msg ? "：" + msg : ""}）。`, "");
    }
    push("---", "");
  }

  if (lastInProgress) {
    push(
      `> 📌 **快照说明**：导出时第 ${lastTurn.turn} 轮仍在进行中，因此最后一条助手回复不在此文件中。`,
      "",
    );
  } else {
    push("> —— 记录结束 ——", "");
  }

  // ---- 写出 ----
  const outDir = path.resolve(args.out);
  fs.mkdirSync(outDir, { recursive: true });
  fs.writeFileSync(path.join(outDir, "chat.md"), md.join("\n"), "utf8");
  fs.writeFileSync(path.join(outDir, "chat.jsonl"), jsonl, "utf8");

  console.log(JSON.stringify(stats, null, 2));
}

main();
