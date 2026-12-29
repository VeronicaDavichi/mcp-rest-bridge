# Spec 模板

本目录的模板是 **LeanSpec 官方版**（来源：`~/.dsh/skills/leanspec-propose/templates/`），
不是手搓的。改之前先确认上游，别把本地魔改变成「事实标准」。

## 用哪个

| 场景 | 模板 | 产出 |
|---|---|---|
| 单文件 spec（五段骨架） | `spec-template.md` | `README.md` |
| 缺陷修复（单文件，含「不变行为」） | `bugfix-template.md` | `README.md`（带 `type: bugfix`） |
| 需求驱动（三件套） | `requirements-template.md` + `design-template.md` + `tasks-template.md` | `requirements.md` / `design.md` / `tasks.md` |
| 设计驱动（先设计后需求） | `design-first-design-template.md` + `design-first-requirements-template.md` + `tasks-template.md` | 同上，顺序反推 |
| 设计驱动的入口说明 | `design-first-template.md` | 参考用 |

## 怎么用（0.3.0 实测，坑很深）

**`--template` 只认绝对路径。** 给模板名、给相对路径、给错路径 —— **全部静默回落到默认
`spec-template`**，不报错、不警告，生成出来的 spec 看起来完全正常，只是章节不对。

```bash
# ✅ 正确：绝对路径
leanspec create my-feature \
  --template "D:/proj/.lean-spec/templates/requirements-template.md"

# ❌ 静默失效（生成的是默认五段模板）
leanspec create my-feature --template requirements-template
leanspec create my-feature --template .lean-spec/templates/requirements-template.md
leanspec create my-feature --template ../.lean-spec/templates/requirements-template.md
leanspec create my-feature --template .lean-spec/templates/do-not-exist.md
```

实测证据（同一目录，六种写法）：

| 写法 | 生成 README | 二级标题 |
|---|---|---|
| `requirements-template` | 628 B | Overview / Design / Plan / Test / Notes（默认） |
| `--template=.lean-spec/templates/requirements-template.md` | 630 B | 同上（默认） |
| `.lean-spec/templates/requirements-template.md` | 629 B | 同上（默认） |
| `../.lean-spec/templates/requirements-template.md` | 630 B | 同上（默认） |
| `.lean-spec/templates/do-not-exist.md` | 629 B | 同上（默认，**不报错**） |
| **绝对路径** | **1402 B** | Overview / **Requirements** / Non-Functional… / Constraints… / Success Criteria / Glossary ✅ |

> 判断「到底用没用上模板」只有一个可靠办法：看生成文件的体积与二级标题，
> 别信命令的 `✓ Created spec`（它永远说成功）。

多文件 spec 的实际做法（`create` 只产出 README）：

```bash
leanspec create my-feature --template "$PWD/.lean-spec/templates/requirements-template.md"
cd specs/NNN-my-feature
cp ../../.lean-spec/templates/design-template.md design.md
cp ../../.lean-spec/templates/tasks-template.md  tasks.md
# 再把 README.md 改写成薄入口（目标 + 导航 + 现状），指向这三份
```

## 占位符

创建时 CLI 会替换：

| 占位符 | 替换为 |
|---|---|
| `{name}` | 标题（kebab 名字转 Title Case） |
| `{date}` | 当天日期 |
| `{status}` | 初始状态（默认 planned） |
| `{priority}` | 优先级（默认 medium） |

## 与 `harness/check_spec.py` 的关系

校验器认两种形态：

| 形态 | 判定 | 要求 |
|---|---|---|
| 单文件 | 只有 `README.md` | frontmatter + 五段（Overview/Design/Plan/Test/Notes） |
| 多文件 | `requirements.md` + `design.md` + `tasks.md` 齐全 | README 薄入口（≥1 个二级标题 + 真实链接指向三份），三份各自非空且有二级标题 |

**注意**：用 `requirements-template` 直接建出来的单文件 spec，正文是
`Overview / Requirements / Non-Functional / …`，**不含 Design/Plan/Test/Notes**，
`check_spec.py` 会判它不合骨架（这是对的 —— 需求驱动本来就是要三件套）。
要么补齐五段，要么补上 `design.md` + `tasks.md` 走多文件形态。

模板里的三件套带 `phase:` frontmatter 是官方约定，校验器只校验 README 的 frontmatter。

## 正文文件的 frontmatter 约定（取舍）

官方模板给三件套带的是**完整 frontmatter**：

```yaml
---
status: planned
created: '{date}'
priority: medium
phase: requirements
---
```

建议只保留 `phase:` 一个字段：

```yaml
---
phase: requirements
---
```

理由：`status` / `created` / `priority` 的**唯一真相在 README**，
复制到正文会产生「README 说 in-progress、tasks.md 还写 planned」这类漂移。
`phase` 是正文文件独有的信息（它标记这是哪一份），保留它有意义。

## 维护约定

- 上游更新时，用 skill 目录里的版本**整体覆盖**本目录，不要逐份改（易漂移）
- `spec-template.md` 是 CLI 内置名，覆盖它会影响 `--template` 不传时的默认行为 —— 改之前先想清楚
- 本目录不参与 spec 校验，但**会被 `leanspec templates list` 注册**，加文件等于加模板名
