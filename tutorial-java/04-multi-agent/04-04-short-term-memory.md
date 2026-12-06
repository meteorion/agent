---
section: "4.4"
title: "双层记忆（一）：短期会话与压缩"
stage: 4
status: done
depth: L2
difficulty: 3
minutes: 90
milestone: M4
depends_on: ["3.7"]
produces:
  - "src/main/java/com/example/servicedesk/memory/ShortTermMemory.java"
verifies: "30 轮对话压进窗口，仍答得出第 2 轮的关键事实"
part: null
updated: "2026-12-06"
---

# 4.4 双层记忆（一）：短期会话与压缩

## 0. 本节导航

**位置**：4.3 留下的问题——**上下文越来越长**。本节只解决"这一次会话内"的记忆（短期），4.5 解决跨会话（长期），4.7 会用 30 轮压测把两者一起验。

**本节你将获得**

1. 一次 30 轮对话的对照实验：**滑窗丢事实、截断式摘要也丢事实、只有"摘要 + 独立事实表"能保住**（实测输出见 §7）。
2. 一个反直觉结论：**摘要 ≠ 保真**。摘要有损，且损失取决于"事实出现在句子的第几个字"——这正是它危险的地方。
3. 三个可配置参数（预算 / 策略 / 最近轮数）与它们在 token 上的真实代价（23 / 198 / 206）。
4. 一张"三种策略各丢什么"的对照表，以及为什么生产里默认选分层。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 3.7 已完成 | `mvn test` | 140 个用例全绿（含本节 4 个） |
| 会用 `Tokens.count` | 1.3b | —— |

**难度** ★★★☆☆　**时长** 90 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：30 轮之后，模型忘了工单号。**

用户在**第 1 轮**说过"工单号 SD-123"。第 30 轮问"进度怎么样了"，模型回"请提供工单号"。**用户不是没说过，是你把它丢了。**

**场景二：你加了摘要，还是丢。**

摘要把旧轮次压成"你好，我是 A 区 3 楼研发部的同事，…"——**工单号在省略号里**。摘要只保留前 20 个字，而事实出现在第 22 个字。**摘要的可靠性取决于事实出现的位置**，这是它最阴险的地方。

**场景三：为了不丢，你把历史全留着。**

30 轮、每轮 40 tokens → 1200 tokens 历史，加上工具定义与检索结果，8k 窗口很快见底。**"全留"不是记忆策略，是欠债。**

---

## 2. 核心概念与架构设计

### 2.1 类比：会议纪要 vs 白板

| | 白板（滑窗） | 纪要（摘要） | 纪要 + 关键信息栏（分层） |
|---|---|---|---|
| 保留 | 最近几笔 | 全部大意 | 大意 + **必记项** |
| 丢失 | 早期内容 | 细节（可能含关键事实） | 少 |
| 成本 | 最低 | 中 | 中（多一段事实表） |

> **这个类比在哪儿失效**：会议纪要由人写，人会判断"工单号必须记"；**摘要由模型/规则生成，它不知道哪个是工单号**。所以"必记项"必须**由代码单独抽取**（本节的 `FACT` 正则），不能指望摘要保住。

### 2.2 三种策略

```
30 轮历史
   │
   ├─ 滑窗        → 最近 4 轮（23 tokens）        ← 早期事实全丢
   ├─ 摘要        → 前 26 轮各取 20 字 + 最近 4 轮（198 tokens） ← 事实在句尾就丢
   └─ 分层        → 【关键事实】SD-123 + 摘要 + 最近 4 轮（206 tokens） ← 保真
```

**分层的三段缺一不可**：
1. **事实表**：不可压缩的短标识（工单号、资产号、错误码）；
2. **摘要**：让模型知道"聊过什么"；
3. **最近窗口**：保证语气与指代连贯（"刚才那个"）。

### 2.3 三种策略的取舍

| 策略 | token 成本 | 保住早期事实 | 适合 |
|---|---|---|---|
| 滑窗 | 最低（23） | ❌ | 短会话、无实体引用 |
| 摘要 | 中（198） | ❌（位置敏感） | 纯闲聊、无短标识 |
| 分层 | 中（206） | ✅ | **生产默认**：工单/资产/错误码场景 |

**注意 198 与 206 只差 8 个 token**——事实表的成本几乎可以忽略，但它是唯一保真的手段。

### 2.4 边界：本节不做什么

- **不做语义压缩**（把 N 轮合并成一段通顺摘要）：那需要模型调用，且结果不确定；本节用截断式摘要，**正是为了暴露"摘要会丢"**。
- **不做长期记忆**：跨会话的偏好、历史工单在 4.5。
- **不做 token 精确预算**：`budgetTokens` 只用于展示，实际裁剪靠"保留最近 N 轮"。
- **不解决 4.6 的上下文污染**：记忆是"留什么"，污染是"留错了什么"。

---

## 3. 环境与版本

**无新依赖**。用 1.3b 的 `Tokens` 统计与 1.6 的 `truncate` 思路。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

**本节验证过的版本组合**：JDK 21.0.8 / 140 个测试。

---

## 4. 代码实战

### 4.1 `ShortTermMemory.java`

```java
// file: src/main/java/com/example/servicedesk/memory/ShortTermMemory.java
package com.example.servicedesk.memory;

import com.example.servicedesk.llm.Tokens;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class ShortTermMemory {

    /** 压缩策略。 */
    public enum Strategy {
        /** 只保留最近 N 轮。 */
        SLIDING_WINDOW,
        /** 旧轮次压成一行摘录（每轮只留前若干字符）。 */
        SUMMARY,
        /** 摘要 + 独立事实表 + 最近窗口。 */
        LAYERED
    }

    public record Turn(String role, String text) {
    }

    public record Rendered(String text, int tokens, int turnsKept, boolean keptFact) {
    }

    /** 事实：工单号/资产号这类"必须原样记住"的短标识。 */
    private static final Pattern FACT = Pattern.compile("\\b[A-Z]{2}-\\d{3,6}\\b");

    private final int budgetTokens;
    private final Strategy strategy;
    private final int recentTurns;
    private final int summaryCharsPerTurn = 20;

    private final List<Turn> turns = new ArrayList<>();
    private final Set<String> facts = new LinkedHashSet<>();

    public ShortTermMemory(int budgetTokens, Strategy strategy, int recentTurns) {
        this.budgetTokens = budgetTokens;
        this.strategy = strategy;
        this.recentTurns = recentTurns;
    }

    public void add(String role, String text) {
        turns.add(new Turn(role, text));
        Matcher matcher = FACT.matcher(text);
        while (matcher.find()) {
            facts.add(matcher.group());
        }
    }

    public int turnCount() {
        return turns.size();
    }

    /** 渲染成 prompt 里的"历史"段。 */
    public Rendered render() {
        String text = switch (strategy) {
            case SLIDING_WINDOW -> window();
            case SUMMARY -> summaryOnly();
            case LAYERED -> factsBlock() + summaryOnly();
        };
        boolean kept = facts.stream().allMatch(text::contains);
        return new Rendered(text, Tokens.count(text), Math.min(turns.size(), recentTurns), kept);
    }

    /** 只保留最近 N 轮。 */
    private String window() {
        int from = Math.max(0, turns.size() - recentTurns);
        return turns.subList(from, turns.size()).stream()
                .map(t -> t.role() + ": " + t.text())
                .collect(Collectors.joining("\n"));
    }

    /** 旧轮次截断成摘录 + 最近窗口。 */
    private String summaryOnly() {
        int from = Math.max(0, turns.size() - recentTurns);
        String old = turns.subList(0, from).stream()
                .map(t -> t.text().length() <= summaryCharsPerTurn
                        ? t.text()
                        : t.text().substring(0, summaryCharsPerTurn) + "…")
                .collect(Collectors.joining("；"));
        return (old.isBlank() ? "" : "【摘要】" + old + "\n") + window();
    }

    /** 事实表：**不可压缩**，原样保留。 */
    private String factsBlock() {
        return facts.isEmpty() ? "" : "【关键事实】" + String.join("、", facts) + "\n";
    }

    public String describe() {
        return "%s（预算 %d tokens，保留最近 %d 轮）".formatted(strategy, budgetTokens, recentTurns);
    }
}
```

### 4.2 测试

`memory/ShortTermMemoryTest` 共 4 个用例：滑窗丢事实、截断摘要丢事实、分层保事实、三种策略都在预算内。

---

## 5. 逐块拆解

**① 为什么事实要用正则单独抽，而不是靠摘要**

因为**摘要不知道什么重要**。它是压缩算法，不是信息判断器。工单号、资产号、错误码、金额——这些"原样必须对"的字段只能由**确定性规则**保住。**正则便宜且可测，模型摘要既贵又不可测**（同一输入两次摘要可能不同）。

**② 为什么 `keptFact` 要作为返回值的一部分**

因为"记忆是否保真"必须是**可断言**的，而不是"看输出感觉像"。有了这个布尔值，测试能直接卡住"摘要丢了事实"（本节 3 个失败用例都靠它），4.7 压测也能用它出报告。

**③ 为什么 `turnsKept` 取 `min(轮数, 最近轮数)`**

因为它表达"这次渲染实际保留了几轮"，是**成本与保真的中间量**。30 轮只保留 4 轮时，你能一眼看到"丢了多少"，而不是只知道 token 数。

**④ 为什么摘录用"每轮前 20 字"而不是"取前 N 轮"**

两者都叫摘要，但**丢的东西不同**：前者丢"每轮的结尾"，后者丢"早期的轮次"。本节用前者，是为了让"事实出现在第 22 个字"这种情况**必然复现**——**测试要能稳定复现 bug，才叫测试**。

**⑤ 为什么分层只多 8 个 token**

`【关键事实】SD-123` 就 8 个 token。**保真的代价被严重高估了**——很多人以为"得上一套向量库"，其实一个正则 + 一段事实表就够（跨会话的长期记忆才需要 4.5）。

**⑥ 为什么 `budgetTokens` 字段没被真正使用**

因为本节的裁剪是"保留最近 N 轮"（确定性、可测），预算只做展示与告警。真实生产里要么按 token 动态裁（`Tokens.count` 循环），要么用模型摘要——**前者确定但生硬，后者自然但不可测**。作业② 会让你把预算真正接上。

---

## 6. 「故意改坏它」对照实验

### 实验 A：把事实挪到第 5 个字

把第 1 轮改成 `"SD-123 的网络断了"`。**摘要策略突然就"记得"了**——不是因为它更聪明，而是因为事实恰好在截断点之前。**这就是"摘要保真"的假象：换个语序就失效。**

### 实验 B：把 `recentTurns` 设成 1

滑窗只剩最后 1 轮（`user: 收到`），模型连"在聊什么"都不知道。**窗口太小的代价不是丢事实，是丢上下文**——用户说"那个问题"时无所指。

### 实验 C：去掉事实表，只保留摘要 + 窗口

分层退化成摘要，`keptFact` 从 `true` 变 `false`。**8 个 token 换一次保真，没有理由省。**

---

## 7. 验证与预期输出

```powershell
mvn -q clean compile
mvn -q dependency:build-classpath "-Dmdep.outputFile=target/cp.txt"
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.MemoryDemo
```

实测输出（原文，完整）：

```
=== SLIDING_WINDOW（预算 600 tokens，保留最近 4 轮） ===
轮数=30，渲染 token=23，保住事实=false
渲染结果（节选）：
  assistant: 还在处理中 ⏎ user: 好的 ⏎ assistant: 麻烦快一点 ⏎ user: 收到

=== SUMMARY（预算 600 tokens，保留最近 4 轮） ===
轮数=30，渲染 token=198，保住事实=false
渲染结果（节选）：
  【摘要】你好，我是 A 区 3 楼研发部的同事，…；好的，我先看下工单状态；请问是哪个办公区；A 区 3 楼；收到，我查一下交换机；最近有做过网络调整吗；没有，从昨天开始就不稳定；明白，我这边看到一些丢包；大概什么时候能好；我先升级到网络组；需要我做什么吗；暂时不用，保持在线即可；好的；有进展了吗；正在处理，请稍等；大…

=== LAYERED（预算 600 tokens，保留最近 4 轮） ===
轮数=30，渲染 token=206，保住事实=true
渲染结果（节选）：
  【关键事实】SD-123 ⏎ 【摘要】你好，我是 A 区 3 楼研发部的同事，…；好的，我先看下工单状态；请问是哪个办公区；A 区 3 楼；收到，我查一下交换机；最近有做过网络调整吗；没有，从昨天开始就不稳定；明白，我这边看到一些丢包；大概什么时候能好；我先升级到网络组；需要我做什么吗；暂时不用，保持在线即可；好的；有…

=== 结论 ===
滑窗 : 只留最近 4 轮 → 第 1 轮的 SD-123 丢了
摘要 : 旧轮次截断成 20 字 → 事实在句尾时仍然丢（摘要≠保真）
分层 : 摘要 + 独立事实表 → SD-123 原样保留
```

**四个读数**

| 读数 | 含义 |
|---|---|
| 23 / 198 / 206 tokens | 三种策略的成本；**摘要与分层只差 8** |
| 滑窗 `keptFact=false` | 早期事实全丢（但窗口最新） |
| 摘要 `keptFact=false` | 事实在省略号里——**换个语序就会"记得"** |
| 分层 `keptFact=true` | 事实表原样保留，摘要仍提供"聊过什么" |

跑测试：

```
[INFO] Tests run: 4 ... ShortTermMemoryTest
[INFO] Tests run: 140, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：以为"上了摘要就不会丢"

**现象**：加了摘要，用户仍被要求重复工单号。

**根因**：摘要只保大意，短标识在句子中间时会被截断。

**修法**：独立事实表（本节）；或让摘要 prompt 明确"必须原样保留所有编号"。**后者依赖模型，前者依赖代码——生产选前者。**

### 坑 2：滑窗窗口太小，指代失效

**现象**：用户说"那个问题解决了"，模型问"哪个问题"。

**根因**：`recentTurns` 太小（本节实验 B 设成 1 就复现）。

**修法**：窗口至少 4–6 轮；并用摘要补"更早聊了什么"。**滑窗不是记忆，只是缓冲。**

### 坑 3：把整段历史塞进 prompt，成本悄悄爆炸

**现象**：30 轮后单次请求成本是首轮的 8 倍，账单在月中超支。

**根因**：没有预算，只做"全量拼接"。

**修法**：`budgetTokens` + 动态裁剪（作业②）；监控"历史段 token 占比"，超过 40% 就告警。

### 坑 4：事实表无上限

**现象**：事实表越攒越长（每个工单号都进去），最后比摘要还大。

**根因**：只加不减。

**修法**：事实表按"最近 N 个"或"未关闭工单"过滤；关闭后从表里移除（4.5 的遗忘机制）。

---

## 9. 自检与作业

**Q1：为什么不用"向量检索历史"来做短期记忆？**

<details><summary>答案</summary>

单次会话内，**顺序与完整性**比"语义相似"重要（"刚才那个"依赖邻近）。向量检索会打乱顺序、漏掉指代。短期记忆用**窗口 + 摘要 + 事实表**；跨会话的偏好检索才用向量（4.5）。

</details>

**Q2：摘要用模型生成还是规则截断？**

<details><summary>答案</summary>

**都要**：规则截断保证确定性（可测、可复现），模型摘要保证可读性（长会话更自然）。本节只用截断，是为了让"丢事实"稳定复现；生产里可以两者结合——规则事实表 + 模型摘要，但**事实表永远是规则**。

</details>

**Q3：`keptFact` 只能检查"有没有出现过"，能检查"有没有被正确使用"吗？**

<details><summary>答案</summary>

不能。它只能证明事实在上下文里，不能证明模型用了它。要验证"用对"，需要评测集与 LLM 判分（5.2/5.3 的内容）。**本节先保证"不丢"，再谈"用对"。**

</details>

**动手任务（做到这步算通过）**

把 `budgetTokens` 真正接上：渲染时从最近轮次往前加，直到超预算为止（事实表**永远优先保留**）。

通过标准：

- 预算 120 时，保留轮数明显少于 4；
- 事实表仍在（`keptFact=true`）；
- `mvn test` 断言：预算越小，`turnsKept` 越小，但 `keptFact` 恒为 true。

**拓展挑战**

给摘要加"**未关闭工单**"这一维度：从历史里抽出所有工单号及其状态（open/closed），只保留 open 的。然后回答：**"关闭后遗忘"该由谁触发？**（提示：工单系统的事件回调 vs 定时清理——前者实时但需要集成，后者简单但会延迟。）

---

## 10. 本节小结与延伸

**三行回顾**

1. **三种策略的成本是 23 / 198 / 206 tokens，但只有分层保真**：事实表只多 8 个 token，却是唯一能保证"工单号不丢"的手段。
2. **摘要 ≠ 保真**：摘要的损失取决于事实出现的位置（第 22 个字就丢）；换语序就会"记得"，这种不确定性比丢失更危险。
3. **短期记忆 = 事实表 + 摘要 + 最近窗口**，三段缺一不可；滑窗只是缓冲，不是记忆。

**延伸阅读**

- 上下文工程（context engineering）的实践综述：<https://www.anthropic.com/engineering/effective-context-engineering-for-ai-agents>
- 会话压缩与摘要的工程权衡（LangChain memory 的演进）：<https://python.langchain.com/docs/versions/migrating_memory/>
- 我们的 token 统计：回到 1.3b 的 `Tokens.count`

**下一节预告**：4.5 从"这次会话"跨到"下次会话"——**长期语义 + 情景记忆与遗忘**。你会看到"第二次来还记得我上次说的偏好"需要什么，以及"记住"和"忘掉"为什么必须成对设计。

---

## 修订记录

- 2026-12-06 初稿（实测：滑窗 23 tokens 丢事实 / 摘要 198 丢事实 / 分层 206 保事实；140 个测试）
- 2026-12-06 修：事实原先放在第 1 轮前 20 字内，摘要策略"意外保住"；把事实挪到截断点之后，才稳定复现"摘要丢事实"
