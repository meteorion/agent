---
name: agent-tutorial-java
description: Use when the user wants to continue, start, check, or jump within the on-disk Java tutorial 《2026 AI Agent 实战教程 · Java 版》 — phrases like 继续 Java 教程, Java 教程进度, 下一节 Java, 从 1.3 开始 Java 版, 重写 1.4 Java. Reads tutorial-java/.state/progress.json so the session resumes at the exact section instead of guessing, and writes each section under tutorial-java/ with runnable code landed in servicedesk-agent-java/. Not for the Python edition (use agent-tutorial).
---

# Java 版教程断点续跑

教程的**唯一真相在磁盘**，不在聊天记录里：

- `tutorial-java/00-plan.md` —— 技术选型与范围（人读，改了要同步本章）
- `tutorial-java/00-index.md` —— 目录与进度表
- `tutorial-java/.state/progress.json` —— 机器读状态（本 skill 的锚点）
- 每章 frontmatter —— 节级明细

**永远不要问"我们讲到哪了"，先跑 `status`。**

## 五步工作流

1. **定位根目录**：`status` 会从 cwd 向上找含 `tutorial-java/` 的目录，找不到就用 cwd。也可 `--root <dir>` 指定。
2. **读状态**：`status` 给出完成度、下一节、缺失文件告警。没有 `tutorial-java/` 时先 `init`。
3. **解析目标**：用户给了编号就用它；没给就用 `next`；说"重写"则保留其 `status` 但重新生成正文。
4. **生成或覆盖**：严格按 `references/doc-contract.md` 的命名、frontmatter、10 段式模板写文件。**先落盘，再汇报。**
5. **收尾**：`set <编号> done`（脚本会同步 `00-index.md`），再跑一次 `status` 复核，报告下一节。

## 命令

| 目的 | 命令 |
|---|---|
| 建骨架（幂等，不覆盖已有文件） | `python .dsh/skills/agent-tutorial-java/scripts/tutorial.py init` |
| 看进度与下一节 | `... status` |
| 摘出某节任务卡 | `... start 1.3` |
| 拿下一节任务卡 | `... next` |
| 更新状态并同步索引 | `... set 1.3 done` |
| 只打印应写入的路径 | `... path 1.3` |
| 一致性检查（有错退出码 1） | `... verify` |

状态四值：`planned → drafted → verified → done`。**没跑过代码不许报 `verified`/`done`。**

### 环境提示（Windows 实测）

- `python` 可能是 Microsoft Store 占位别名。改用：
  `uv run --no-project python .dsh/skills/agent-tutorial-java/scripts/tutorial.py status`
- 中文乱码时先设 `$env:PYTHONIOENCODING = 'utf-8'`。数据没坏。
- **JDK 必须是 21**：本机默认 `JAVA_HOME` 指向 17，每节跑构建前先
  `$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'`，否则 Spring Boot 4.2 / Spring AI 2.1 解析失败。
- 脚本只用标准库，不装依赖。

## 技术基线（写代码前必读）

| 组件 | 版本 | 备注 |
|---|---|---|
| JDK | 21.0.8 LTS | 虚拟线程正式可用；Spring Boot 4.2 基线 17+ |
| Maven | 3.8.1 | 本机已装，无 wrapper |
| Spring Boot | 4.2.0 | 父 POM，Jakarta 命名空间 |
| Spring AI | 2.1.0 | BOM 导入；构建于 Boot 4.2 |
| LangGraph4j | 1.8.7 | 阶段三才用，但 `pom.xml` 一次成型 |
| 测试 | JUnit 5 + AssertJ + Awaitility | 每节至少 1 个失败用例 |

**版本只写在 `pom.xml` 的 BOM/properties 里，正文代码不写版本。** 未实测的 API 名一律标 `⚠️ 待核实`，禁止编造。

## 硬性规则

- **一节一次**。不要一口气生成多节来"补齐进度"，那必然摊薄深度。
- **覆盖不新增**：同一节重写就覆盖原文件，绝不产生 `-v2.md`；重写前先读旧文件，保留仍成立的部分。
- **代码是真文件**：代码写进 `servicedesk-agent-java/`，章节里引用路径；不要只在 md 里贴片段。
- **先落盘再汇报**：对话里只给变更清单、3 行摘要、验收命令、下一节建议。用户明确要求才内联正文。
- **前置缺失不拒绝**：目标节的前置未 `done` 时，先给 3 行「前置补丁」，再讲本节。
- **状态机诚实**：只写了正文 → `drafted`；跑通并粘回真实输出 → `verified`；过 16 项自检 → `done`。
- **Java 原生，不翻译**：`async/await` → 虚拟线程 + `CompletableFuture`；`pydantic` → `record` + Jackson + Validation；`uv` → Maven 生命周期。逐句翻译 Python 版视为不合格。
- **进度是提交点**：`set` 必须在一节真正完成之后执行，顺序错了会造成"文档说完成、文件不存在"。

## 每节的 10 段式

0 导航 · 1 痛点先行 · 2 概念与架构（类比+图+失效边界）· 3 环境与版本 · 4 完整代码 · 5 逐块拆解 · 6 故意改坏它 · 7 验证与预期输出 · 8 生产踩坑（现象→定位→根因→修法）· 9 自检与作业 · 10 小结与延伸。

## 出错时

- `未知小节` → 编号必须与 `assets/toc.json` 一致；先 `status` 看合法编号。
- `文件缺失` 告警 → 状态被提前置为 `verified/done`，把该节 `set` 回 `drafted` 再补写。
- `frontmatter 与 progress 不一致` → 以 `progress.json` 为准，改 frontmatter；不要反过来改状态迁就文件。
- 想新增一节 → 先改 `assets/toc.json`（唯一来源），再 `init` 补齐目录，最后 `set`。
- 依赖解析失败 → 先确认 `JAVA_HOME` 是 21，再看是不是没走 BOM 写了单版本号。

## 读下一份

需要命名细则、frontmatter 字段、修订记录格式时读 `references/doc-contract.md`。不要凭记忆猜格式。
