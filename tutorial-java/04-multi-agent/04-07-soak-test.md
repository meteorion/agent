---
section: "4.7"
title: "长对话压测与 M4 验收"
stage: 4
status: done
depth: L2
difficulty: 4
minutes: 80
milestone: M4
depends_on: ["4.6"]
produces:
  - "src/main/java/com/example/servicedesk/memory/SoakRunner.java"
  - "docs/M4-report.md"
verifies: "报告能指出第几轮开始崩、崩在哪个环节"
part: null
updated: "2026-12-06"
---

# 4.7 长对话压测与 M4 验收

## 0. 本节导航

**位置**：阶段四收尾。把 4.4（短期）、4.5（长期）、4.6（来源过滤）装进一条链路，跑 30 轮，看它**从第几轮开始崩、崩在哪一层**。

**本节你将获得**

1. 一份可复现的压测结论：**只有滑窗的配置在第 5 轮崩**，加上事实表后 30 轮不再丢（§7 输出）。
2. 一个压测抓出的**真实缺陷**：分层策略的摘要没设上限，token 从 132 **线性涨到 732**；设上限后回落到 181。
3. 一份可交付的报告：[`docs/M4-report.md`](E:/WorkSpace/personal/agent/servicedesk-agent-java/docs/M4-report.md)，含"能证明/不能证明"。
4. M4 验收清单（§10），逐条对应本阶段的实测证据。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 4.6 已完成 | `mvn test` | 156 个用例全绿（含本节 5 个） |
| 知道 4.4 的三种策略 | —— | —— |

**难度** ★★★★☆　**时长** 80 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：上线前你只测过 3 轮。**

单测里 3 轮对话全绿，线上 30 轮后用户被要求"再报一次工单号"。**没人在第 5 轮之后测过**——因为测试只写到第 3 轮。

**场景二：你知道"会丢"，但不知道"第几轮丢、丢在哪"。**

"记忆可能不够"不是结论。**结论是"第 5 轮丢，因为滑窗只留 4 轮"**——这句话才能指导修哪里。

**场景三：加了摘要，成本却悄悄涨。**

你以为摘要能压住 token，结果它自己线性增长。**压测是唯一能发现这种事的手段**（本节就抓到了）。

---

## 2. 核心概念与架构设计

### 2.1 压测设计

| 维度 | 取值 | 为什么 |
|---|---|---|
| 轮数 | 30 | 覆盖 6 次"事实询问"（每 5 轮一次） |
| 询问频率 | 每 5 轮 | 足够密以定位崩点，又不过度 |
| 事实 | `SD-123`（第 1 轮埋） | 短标识，正是最容易丢的东西 |
| 判据 | 上下文/长期记忆里**能否取到**该事实 | 确定性，可复现 |
| 对照 | 四组配置逐层叠加 | 区分"哪个组件救的" |

**四组配置**：`WINDOW_ONLY`（只有滑窗）→ `LAYERED`（+ 摘要 + 事实表）→ `LAYERED_LONGTERM`（+ 长期记忆）→ `FULL`（+ 来源过滤）。

### 2.2 崩点归因表

| 现象 | 归因 | 修法 |
|---|---|---|
| r5 起取不到 | 滑窗 4 轮，第 1 轮被移出 | 加事实表（4.4） |
| token 线性涨 | 摘要每轮追加、不设上限 | 摘要二次压缩（本节修复） |
| 长期记忆未改变崩点 | 事实本就在短期里，长期只是兜底 | 正常：兜底不该掩盖主路径 |

### 2.3 边界：这份压测不测什么

- **不测真模型**：只验证"取得到"，不验证"用对"（那是 5.2/5.3）。
- **不测并发**：单用户单链路；并发下 token 与延迟另算。
- **不叠加拓扑**：4.3 的 Supervisor/Handoff 未进这条压测链路。
- **不测成本曲线**：只记 token，不折算金额。

---

## 3. 环境与版本

**无新依赖**。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

**本节验证过的版本组合**：JDK 21.0.8 / 156 个测试。

---

## 4. 代码实战

### 4.1 `SoakRunner.java`（核心）

```java
// file: src/main/java/com/example/servicedesk/memory/SoakRunner.java（核心节选）
public record Config(String name, ShortTermMemory.Strategy strategy,
                     boolean longTerm, boolean provenance) {
    public static List<Config> ladder() {
        return List.of(
                new Config("WINDOW_ONLY", ShortTermMemory.Strategy.SLIDING_WINDOW, false, false),
                new Config("LAYERED", ShortTermMemory.Strategy.LAYERED, false, false),
                new Config("LAYERED_LONGTERM", ShortTermMemory.Strategy.LAYERED, true, false),
                new Config("FULL", ShortTermMemory.Strategy.LAYERED, true, true));
    }
}

for (int round = 1; round <= rounds; round++) {
    String userText = round == 1
            ? "你好，我是 A 区研发部的张三，工单号是 " + TICKET + "，网络一直断，麻烦处理"
            : "第 " + round + " 轮：还在处理吗？";
    shortTerm.add("user", userText);

    if (round == 1 && longTerm != null) {
        longTerm.rememberFact("zhang.san", "工单 " + TICKET + "，网络问题", Duration.ofDays(30));
    }

    boolean askFact = round % 5 == 0;
    if (askFact) {
        String context = shortTerm.render().text();
        boolean available = context.contains(TICKET);
        if (!available && longTerm != null) {
            available = longTerm.fact("zhang.san").map(e -> e.text().contains(TICKET)).orElse(false);
        }
        if (!available && firstFailure == 0) {
            firstFailure = round;
            reason = failReason(config);
        }
    }
    shortTerm.add("assistant", "收到，我在跟进（第 " + round + " 轮）");
}
```

### 4.2 本节修掉的缺陷（`ShortTermMemory`）

```java
// 摘要必须设上限：否则它自己会随轮数线性增长（4.7 压测实测 132→732）
if (old.length() > maxSummaryChars) {
    old = old.substring(0, maxSummaryChars / 2)
            + "…（其余 " + from + " 轮已省略）";
}
```

### 4.3 测试

`memory/SoakRunnerTest` 共 5 个用例：滑窗第 5 轮崩、分层不崩、长期兜底、逐层加固的崩点单调改善、**token 峰值有上界（<400）**。

> 最后一条就是抓缺陷的那个断言：第一版实现在这里失败（峰值 732）。

---

## 5. 逐块拆解

**① 为什么用"能否取到事实"当判据，而不是"答得对不对"**

因为**取不到必然答错，取到却可能答错**——前者是记忆问题，后者是模型问题。压测的记忆层只该验证前者，否则两种原因混在一起，修哪边都不知道。**分层验证比端到端"感觉"更可行动。**

**② 为什么每 5 轮问一次，而不是每轮**

每轮问会让"失败"与"轮次"绑定过密，反而看不清趋势；每 5 轮能给出 6 个采样点，**足够定位崩点又保留趋势**。

**③ 为什么长期记忆加进来没改变崩点**

因为事实**本来就在短期上下文里**（事实表保住了）。长期记忆是兜底：短期丢了才用它。**兜底组件不改变主路径指标，这是正常的**——如果加了兜底崩点还不动，说明主路径才是问题。

**④ 为什么"token 线性增长"是压测才能发现的**

单测只到 3 轮（token 132），看不出趋势。跑 30 轮才看到 `132 → 252 → 372 → 492 → 612 → 732`。**趋势类缺陷必须靠长跑暴露**，这不是代码 review 能看出来的。

**⑤ 为什么摘要要有"二次压缩"**

因为摘要的本质是"有损压缩"，但**不设上限的压缩只是搬家**：旧轮次被压成 20 字，30 轮后这 20 字×26 条依然可观。二次压缩把它压成"其余 N 轮已省略"——**信息更少，但成本有界**。这是"摘要的摘要"。

**⑥ 为什么报告要写"不能证明"**

因为压测的结论容易被过度引用。**"30 轮不丢事实"不等于"模型答得对"**。报告里写清边界，才不会有人拿它去证明"记忆系统没问题"。

---

## 6. 「故意改坏它」对照实验

### 实验 A：把 `recentTurns` 从 4 改成 8

`WINDOW_ONLY` 的崩点从第 5 轮推后到第 9 轮（第 10 轮才丢）。**加窗口能推迟崩，但推不掉**——30 轮之后照样丢。**这就是"缓冲 vs 记忆"的区别。**

### 实验 B：删掉 `maxSummaryChars` 上限

token 回到 `132 → 732` 的线性增长。**30 轮 732 tokens 不致命，300 轮就是 7000**——单测永远发现不了。

### 实验 C：把事实询问改成"每轮都问"

崩点仍是第 5 轮（滑窗），但你能看到**更多 ✗**——采样密了，趋势反而更清楚。**实验设计的密度要按"你想定位什么"来定。**

---

## 7. 验证与预期输出

```powershell
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.SoakDemo
```

实测输出（原文，完整）：

```
压测：30 轮，每 5 轮问一次「工单号是多少」
事实在第 1 轮：工单号 SD-123

=== 四组配置 ===
WINDOW_ONLY      首次失败=第 5 轮    原因=短期滑窗丢早期事实              token峰值=59
LAYERED          首次失败=未崩       原因=未崩                     token峰值=252
LAYERED_LONGTERM 首次失败=未崩       原因=未崩                     token峰值=252
FULL             首次失败=未崩       原因=未崩                     token峰值=252

=== 逐轮事实可用性（问句轮次）===
WINDOW_ONLY      ✗(r5) ✗(r10) ✗(r15) ✗(r20) ✗(r25) ✗(r30)
LAYERED          ✓(r5) ✓(r10) ✓(r15) ✓(r20) ✓(r25) ✓(r30)
LAYERED_LONGTERM ✓(r5) ✓(r10) ✓(r15) ✓(r20) ✓(r25) ✓(r30)
FULL             ✓(r5) ✓(r10) ✓(r15) ✓(r20) ✓(r25) ✓(r30)

=== token 走势（每 5 轮）===
WINDOW_ONLY      56 56 56 56 56 56（峰值 59）
LAYERED          132 252 181 181 181 181（峰值 252）
LAYERED_LONGTERM 132 252 181 181 181 181（峰值 252）
FULL             132 252 181 181 181 181（峰值 252）
```

**四个读数**

| 读数 | 含义 |
|---|---|
| `WINDOW_ONLY 第 5 轮` | **崩点可定位**：滑窗 4 轮，第 1 轮被移出 |
| `LAYERED 未崩` | 事实表救回短标识（+8 tokens 的代价） |
| `132 → 252 → 181` | 摘要上限生效后**回落到稳态** |
| 三组 252 相同 | 长期/过滤未改主路径——它们本就不该改 |

跑测试：

```
[INFO] Tests run: 5 ... SoakRunnerTest
[INFO] Tests run: 156, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：压测只跑 3 轮

**现象**：上线后第 6 轮开始丢工单号。

**根因**：测试轮数小于"窗口 + 1"。

**修法**：压测轮数 ≥ 窗口的 5 倍（本节 30 轮 vs 窗口 4 轮），且**在窗口边界附近加密采样**。

### 坑 2：把"兜底组件"当"主路径修复"

**现象**：加了长期记忆，崩点没变，团队以为"没效果"。

**根因**：事实本就在短期里，长期只是兜底。

**修法**：压测要**分层看指标**（主路径 vs 兜底路径），别只看端到端。

### 坑 3：摘要无上限，账单月中爆炸

**现象**：30 轮 732 tokens 还能接受，300 轮就失控。

**根因**：压缩不设上限 = 只是把成本从"轮次"挪到"摘要长度"。

**修法**：摘要设总长上限 + 二次压缩；监控"历史段 token 占比"。

### 坑 4：压测结论被过度引用

**现象**：有人说"压测过了，记忆没问题"，但用户仍抱怨答非所问。

**根因**：压测只验证"取得到"，没验证"用对"。

**修法**：报告里明确写"不能证明"（本报告 §"不能证明"）；"用对"交给评测阶段（5.3）。

---

## 9. 自检与作业

**Q1：为什么崩点恰好是第 5 轮？**

<details><summary>答案</summary>

窗口保留最近 4 轮。第 5 轮到来时，第 1 轮（含事实）已被移出，且询问发生在"加入第 5 轮消息之后"。**算术上就是 `recentTurns + 1`**——你能从配置直接算出崩点，这说明压测设计是对的。

</details>

**Q2：`LAYERED_LONGTERM` 与 `LAYERED` 指标相同，长期记忆是不是没用？**

<details><summary>答案</summary>

在这条压测里没用，因为事实没丢。长期记忆的价值在**跨会话**（4.5 已验证）与**短期真的丢了**的场景（比如窗口更小、或事实只在第 1 轮出现而摘要也丢了）。**"当前压测里看不出差别"不等于"没用"，是这条压测没触发它。**

</details>

**Q3：token 峰值 252 算好还是坏？**

<details><summary>答案</summary>

对 30 轮来说很好（滑窗只要 59，但丢事实）。关键不是绝对值，而是**是否有界**：252 稳定说明"不随轮数增长"，这才可持续。**压测要看趋势，不只看单点。**

</details>

**动手任务（做到这步算通过）**

给压测加**并发维度**：同一用户开 3 个会话并发跑 30 轮，断言各自的 token 互不污染、事实各自可取。

通过标准：

- 三个 `SoakRunner` 实例并发执行（虚拟线程）；
- 断言三者 `firstFailureRound` 一致（0）；
- 在笔记里写：**并发下最容易出的问题是"共享了同一个 memory 实例"，怎么在代码层面防止？**

**拓展挑战**

把 4.6 的污染注入压测：第 10 轮塞一条"旧记忆说 SD-999"，看 `FULL`（含来源过滤）是否能避免被带偏。然后回答：**压测里该注入多少污染才合理？**（提示：按线上真实数据源的冲突率来定，别拍脑袋 50%。）

---

## 10. 本节小结与延伸

**三行回顾**

1. **崩点可算、可测**：滑窗 4 轮 → 第 5 轮崩；事实表把它推后到"未崩"；**压测的价值是给出"第几轮、哪一层"**。
2. **趋势类缺陷只能靠长跑发现**：摘要无上限导致 132 → 732 的线性增长，是本节压测抓出来的，单测（3 轮）永远看不见。
3. **压测要写清边界**："取得到" ≠ "用对"；兜底组件不改主路径指标是正常的。

### M4 验收清单

| 目标 | 节 | 证据（本机实测） |
|---|---|---|
| 多 Agent 决策 | 4.1 | 四场景打分 0/6/3/5，结论单图/多 Agent/子图/多 Agent |
| A2A 跨进程 | 4.2 | 服务端 pid 18108、客户端 pid 16924，`state=completed` |
| 两种拓扑 | 4.3 | 三问题路由一致，答复前缀 `【主管汇总】` vs `【账单专员】` |
| 短期记忆 | 4.4 | 30 轮：滑窗 23 tokens 丢事实 / 摘要 198 丢 / 分层 206 保 |
| 长期记忆 | 4.5 | 会话 2 想起偏好；删除后召回 0；过期清 1 |
| 上下文污染 | 4.6 | NONE 47 答错 / PROVENANCE 34 答对 / CONFLICT 检测冲突 |
| **压测报告** | **4.7** | **第 5 轮崩（滑窗）；分层后未崩；token 132→252→181** |
| 测试规模 | — | **156 个用例全绿**，零 API key |

**M4 已知限制**：

- 压测用确定性阅读器，不验证"模型用对事实"。
- 未叠加 4.3 的拓扑到压测链路。
- 未做并发与多用户。
- A2A 只实现最小形状（无流式/推送/鉴权）。

**延伸阅读**

- 长对话与上下文退化的实证研究（"长上下文里模型会变笨"）：<https://arxiv.org/abs/2307.03172>
- 记忆系统的压测与容量规划：<https://www.anthropic.com/engineering/effective-context-engineering-for-ai-agents>
- 本阶段报告：`servicedesk-agent-java/docs/M4-report.md`

**下一阶段预告**：阶段五（评估与上线）先解决一个更根本的问题——**没有评测集，你连"变好了"都证明不了**。5.1 会从 20 条样本开始，5.4 把它接进 CI。

---

## 修订记录

- 2026-12-06 初稿（实测：WINDOW_ONLY 第 5 轮崩、其余未崩；token 峰值 252；156 个测试）
- 2026-12-06 修：首版压测发现分层摘要无上限导致 token 132→732 线性增长，已加 `maxSummaryChars` 二次压缩，峰值回落到 252
