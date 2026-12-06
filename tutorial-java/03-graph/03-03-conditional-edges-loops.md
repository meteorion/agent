---
section: "3.3"
title: "条件边与循环：让图会「回头看」"
stage: 3
status: done
depth: L2
difficulty: 3
minutes: 90
milestone: M3
depends_on: ["3.2"]
produces:
  - "src/main/java/com/example/servicedesk/graph/LoopGraph.java"
verifies: "构造「信息不足 → 回检索」循环且不会无限转"
part: null
updated: "2026-12-06"
---

# 3.3 条件边与循环：让图会「回头看」

## 0. 本节导航

**位置**：3.1 只有分叉（单向），本节加**环**。这是"图"和"流程图"的分界：有环才有重试与自纠，也才有"停不下来"的风险。3.4 的断点续跑会依赖本节的一个关键决定——**计数器必须写在 state 里**。

**本节你将获得**

1. 一个可运行的"检索 → 判断 → 换关键词再检索"循环，三种结局全部实测：**2 次命中退出**、**3 次未命中收手**、**写错条件撞迭代上限**。
2. 撞上限时的**真实异常**：`CompletionException` 包着 `IllegalStateException: Maximum number of iterations (8) reached!`——catch 不对就抓不到根因。
3. 三条必须同时成立的纪律：退出条件进 state、每次循环改变输入、上限只做刹车。
4. 为什么"计数器放节点里"会在 3.4 断点续跑时炸（伏笔）。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 3.2 已完成 | `mvn test` | 110 个用例全绿（含本节 4 个） |
| 知道条件边要映射表 | 3.1 | —— |

**难度** ★★★☆☆　**时长** 90 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：环写错了，进程跑到天荒地老。**

条件边永远返回 `refine`，图就一直转。没有上限时**不是报错，是卡住**——比报错更糟：用户等、机器烧、日志里只有一串重复节点名。

**场景二：有上限，但你把它当成正常出口。**

`maxAttempts=3` 和 `recursionLimit=25` 是两回事：前者是**业务决定**（试 3 次就够了），后者是**安全阀**（再转下去一定是 bug）。把安全阀当业务出口，意味着你的"正常流程"要靠异常来结束。

**场景三：循环转了三圈，输入一模一样。**

每轮都拿同一个 query 去检索，当然每次都未命中。**"会回头"不等于"会改进"**——没有进展的循环，转一万次也没用。

**场景四（伏笔）：计数器写在节点里。**

```java
AtomicInteger attempts = new AtomicInteger();   // 节点外的字段
```

本地跑得好好的。3.4 接上 checkpointer、杀掉进程再恢复——**计数器归零，环从头开始**。而 state 里的 `attempts` 会跟着 checkpoint 一起回来。

---

## 2. 核心概念与架构设计

### 2.1 类比：找钥匙

| 找钥匙 | 本节 |
|---|---|
| 在第一个抽屉找 | 第 1 次检索 |
| 没找到 → 换个抽屉 | `refine` 换关键词 |
| 找到 → 走人 | `found=true` → answer |
| 抽屉全翻完还没找到 → 问家人 | `attempts >= max` → answer（未找到） |
| 明知没有还一直翻 | 撞迭代上限（**这是 bug，不是流程**） |

> **这个类比在哪儿失效**：找钥匙的人知道"抽屉只有 5 个"；你的循环**不知道自己有没有进展**。所以"进展"必须由代码显式制造（换关键词），而不是指望下一轮自然不同。

### 2.2 环长什么样

```mermaid
graph TD
    S((START)) --> R[retrieve<br/>attempts+1, 判定 found]
    R -->|found=true| A[answer]
    R -->|attempts >= max| A
    R -->|否则| F[refine<br/>换关键词]
    F --> R
    A --> E((END))
```

三条出边，**两条通向 answer、一条回到环里**。注意：退出判断全部读 state，节点自己不记数。

### 2.3 三条纪律

| 纪律 | 违反的后果 | 本节怎么落实 |
|---|---|---|
| 退出条件写进 state | 恢复/重放后归零，环重开（3.4 炸） | `attempts` / `found` 都是 state 字段 |
| 每轮改变输入 | 原地打转，转到上限才停 | `refine` 给 query 追加"换关键词 #n" |
| 上限只做刹车 | 正常流程靠异常结束，错误被掩盖 | `setMaxIterations(8)` 只用于"写错条件"场景 |

### 2.4 边界：什么时候别用环

- **确定性重试**（网络抖动）归 1.5 的 `ResilientLlmClient`，不必进图——图里的环应该表达**语义上的"再想想"**。
- **环里有副作用**（写库、发通知）时，每轮都会执行一次；必须幂等或把副作用移到环外。
- **环的轮次不确定**且没有可靠判据时，宁可不做环——"试到成功为止"在 LLM 场景等于"烧到没钱为止"。

---

## 3. 环境与版本

**无新依赖**。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

**本节验证过的版本组合**：JDK 21.0.8 / LangGraph4j 1.8.7 / 110 个测试。

---

## 4. 代码实战

### 4.1 `LoopGraph.java`

```java
// file: src/main/java/com/example/servicedesk/graph/LoopGraph.java
package com.example.servicedesk.graph;

import java.util.Map;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphDefinition;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.action.AsyncEdgeAction;
import org.bsc.langgraph4j.action.AsyncNodeAction;
import org.bsc.langgraph4j.state.AgentState;

public final class LoopGraph {

    /** maxAttempts：正常退出阈值；succeedAtAttempt=0 表示"永远检索不到"。 */
    public record Config(int maxAttempts, int succeedAtAttempt) {
        public static Config succeedsAt(int attempt) {
            return new Config(3, attempt);
        }

        public static Config neverSucceeds() {
            return new Config(3, 0);
        }
    }

    private LoopGraph() {
    }

    /**
     * @param respectMaxAttempts false 时故意不给正常退出条件——用来观察"撞上迭代上限"
     */
    public static CompiledGraph<AgentState> build(Config config, int maxIterations,
                                                  boolean respectMaxAttempts) throws GraphStateException {
        var graph = new StateGraph<AgentState>(AgentState::new)
                .addNode("retrieve", AsyncNodeAction.node_async(state -> {
                    int attempt = state.<Integer>value("attempts").orElse(0) + 1;
                    String query = state.value("query", "");
                    // 假检索：只有到第 succeedAtAttempt 次才命中（确定性，便于断言）
                    boolean found = config.succeedAtAttempt() > 0 && attempt >= config.succeedAtAttempt();
                    return Map.of(
                            "attempts", attempt,
                            "found", found,
                            "hit", found ? "知识库命中（第 " + attempt + " 次尝试）：" + query : "未命中");
                }))
                .addNode("refine", AsyncNodeAction.node_async(state -> {
                    int attempt = state.<Integer>value("attempts").orElse(1);
                    // 关键：每次换关键词，保证循环有进展（否则就是原地打转）
                    String next = state.value("question", "") + " 【换关键词 #" + (attempt + 1) + "】";
                    return Map.of("query", next);
                }))
                .addNode("answer", AsyncNodeAction.node_async(state -> {
                    boolean found = state.<Boolean>value("found").orElse(false);
                    int attempts = state.<Integer>value("attempts").orElse(0);
                    return Map.of("answer", found
                            ? "检索成功（共 " + attempts + " 次尝试）：" + state.value("hit", "")
                            : "知识库中未找到依据（已尝试 " + attempts + " 次），建议转人工。");
                }))
                .addEdge(GraphDefinition.START, "retrieve")
                .addConditionalEdges("retrieve",
                        AsyncEdgeAction.edge_async(state -> {
                            boolean found = state.<Boolean>value("found").orElse(false);
                            int attempts = state.<Integer>value("attempts").orElse(0);
                            if (found) {
                                return "answer";
                            }
                            // 正常退出：试够次数就收手
                            if (respectMaxAttempts && attempts >= config.maxAttempts()) {
                                return "answer";
                            }
                            // 否则回头再试
                            return "refine";
                        }),
                        Map.of("answer", "answer", "refine", "refine"))
                .addEdge("refine", "retrieve")
                .addEdge("answer", GraphDefinition.END);

        var compiled = graph.compile();
        compiled.setMaxIterations(maxIterations);
        return compiled;
    }

    public static AgentState run(CompiledGraph<AgentState> graph, String question) {
        return graph.invoke(Map.of("question", question, "query", question))
                .orElseThrow(() -> new IllegalStateException("图没有产出最终状态"));
    }
}
```

### 4.2 测试

`graph/LoopGraphTest` 共 4 个用例：

| 用例 | 断言 |
|---|---|
| `stopsWhenFound` | `attempts=2`、`found=true`、答复含"第 2 次尝试" |
| `stopsAtMaxAttempts` | `attempts=3`、`found=false`、答复含"未找到依据…3 次" |
| `loopMakesProgress` | 最终 `query` 含"换关键词"且 ≠ 原始问题 |
| `runawayLoopHitsIterationLimit` | 抛 `CompletionException`，根因含 `Maximum number of iterations (8) reached` |

---

## 5. 逐块拆解

**① 为什么 `attempts` 存在 state 里，而不是节点里**

因为**它要活过"暂停与恢复"**。节点里的计数器随请求结束而消失；state 里的会跟着 checkpoint 一起回来（3.4）。这条不是风格问题——**把计数放在节点里，等于让断点续跑不可用**。

**② 为什么"退出"和"刹车"分成两个机制**

`maxAttempts` 是**业务判断**（试 3 次够了），走正常出边、给出正常答复；`setMaxIterations` 是**安全阀**（再转必是 bug），走异常。**两者的用户可见行为必须不同**：前者是"查不到，转人工"，后者是"系统出错了"。

**③ 为什么 `refine` 一定要改 `query`**

因为"会回头"必须伴随"变聪明"。如果每轮输入一样，检索结果必然一样——环在**逻辑上**已经是死循环，只是被刹车停住了。本节把它写进测试（`loopMakesProgress`），而不是靠注释提醒。

**④ 为什么条件边的三条出边要写全映射表**

`Map.of("answer","answer","refine","refine")` 里没有 `found` 这个键——因为分支判断在函数里完成，映射表只负责"值 → 节点名"。**漏一个值，执行到它时直接报错**（3.1 实验 B），不会静默走默认。

**⑤ 为什么撞上限抛的是 `CompletionException`**

因为 LangGraph4j 的执行是异步的（节点返回 `CompletableFuture`），超限异常在 `join/get` 时被包了一层。**你的 `catch (RuntimeException e)` 只能看到外包装**——必须 `getCause()` 或 `rootCause()` 才能拿到 `IllegalStateException: Maximum number of iterations (8) reached!`。这个坑本节实测过（§7 输出），也写进 §8 坑 1。

**⑥ 为什么测试里要专门构造一个"会转飞"的图**

因为**刹车只在真绕圈时才起作用**。正常路径的测试永远碰不到上限；只有 `respectMaxAttempts=false` 才能证明"上限真的会拦"。**没有失败用例的刹车，等于没装。**

---

## 6. 「故意改坏它」对照实验

### 实验 A：`refine` 不改 query

把 `refine` 的返回改成 `Map.of("query", state.value("question",""))`。跑"永不成功"场景：仍然会在 `attempts=3` 收手（因为退出条件看次数，不看进展）——**但三轮检索的是同一句话，等于白烧两次**。如果 `maxAttempts` 设成 100，就是 100 次无意义的检索。

### 实验 B：把 `attempts` 换成节点里的 `AtomicInteger`

```java
private static final AtomicInteger ATTEMPTS = new AtomicInteger();   // 错误
```

本地三种场景看起来全一样（因为进程只跑一次）。但 3.4 的"杀进程重启"一到：计数归零 → 环从头开始 → **checkpoint 里明明有 2 次尝试，恢复后却又从第 1 次算起**。届时你会在日志里看到 attempts 跳回 1。

### 实验 C：把 `setMaxIterations` 设成 2

正常路径（第 2 次命中）需要 4 个节点步：retrieve → refine → retrieve → answer。上限 2 会**在正确答案出现前就掐掉**。**刹车太紧，正常流程也会误伤**——这就是为什么它要跟业务阈值分开设。

---

## 7. 验证与预期输出

```powershell
mvn -q clean compile
mvn -q dependency:build-classpath "-Dmdep.outputFile=target/cp.txt"
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.LoopDemo
```

实测输出（原文，完整）：

```
=== ① 循环有进展、且能正常退出（第 2 次命中）===
attempts: 2
found   : true
query   : VPN 密码怎么重置 【换关键词 #2】
answer  : 检索成功（共 2 次尝试）：知识库命中（第 2 次尝试）：VPN 密码怎么重置 【换关键词 #2】

=== ② 一直检索不到：靠 state 里的 maxAttempts 收手 ===
attempts: 3
found   : false
query   : 食堂几点开饭 【换关键词 #3】
answer  : 知识库中未找到依据（已尝试 3 次），建议转人工。

=== ③ 删掉正常退出条件：只能撞迭代上限 ===
抛出: java.util.concurrent.CompletionException
消息: java.lang.IllegalStateException: Maximum number of iterations (8) reached!
结论：迭代上限是**刹车**，不是退出机制；撞上它说明循环条件写错了。
```

**四个读数**

| 读数 | 含义 |
|---|---|
| ① `attempts=2` | 命中即退出，不多烧一轮 |
| ② `attempts=3`、答复"转人工" | 未命中是**正常结局**，不是异常 |
| ③ `CompletionException` | 真实异常被包了一层，catch 要看 cause |
| `Maximum number of iterations (8)` | 括号里是**你设的值**——排查时一眼对上 |

跑测试：

```
[INFO] Tests run: 4 ... LoopGraphTest
[INFO] Tests run: 110, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：catch 了 `RuntimeException` 却打不出真正原因

**现象**：日志只有一行 `java.util.concurrent.CompletionException`，没有"为什么"。

**根因**：异步执行把根因包进了 cause，`e.getMessage()` 可能是 `null`。

**修法**：统一打 `e` 与 `e.getCause()`（或用本项目的 `LlmFailure` 思路，在边界处解包）。**日志里没有根因，等于没有日志。**

### 坑 2：把 `maxAttempts` 写在节点里，恢复后环重开

**现象**：断点续跑之后，同一个请求试了 6 次（预期 3 次）。

**根因**：计数器是节点内状态，没进 state，没进 checkpoint。

**修法**：所有"决定流程走向"的变量都必须进 state（本节 §5①）。3.4 会用 `attempts` 是否一致来做验收。

### 坑 3：循环里带副作用，重试就重复执行

**现象**：一次"未找到 → 换关键词"的循环，工单系统里出现了 3 条记录。

**根因**：写操作放在了 `retrieve`/`refine` 节点里，环每转一圈写一次。

**修法**：副作用移出环（放到 `answer` 之后或单独的 finalize 节点），并带幂等键。**环里只做"读与算"。**

---

## 9. 自检与作业

**Q1：为什么"未找到"要走 `answer` 节点，而不是直接 `END`？**

<details><summary>答案</summary>

因为**用户要一句明确的话**。"未找到依据，建议转人工"是正常答复，必须由答案节点统一产出（1.8 的证据门也是同一思路：兜底话术由代码给，不由模型编）。直接 `END` 会让调用方拿到没有 `answer` 的状态，前端只能显示空白。

</details>

**Q2：`maxAttempts` 该由谁定？**

<details><summary>答案</summary>

业务/产品定，不是工程师拍脑袋。它等价于"我愿意为这个问题多花几次检索钱"。检索便宜可以给 5，调用大模型就只给 1–2（每轮都是一次模型调用的话，3 轮就是 3 倍账单）。

</details>

**Q3：为什么本节不引入真正的检索，而用"假检索"？**

<details><summary>答案</summary>

因为本节的变量是**循环控制**，不是检索质量。假检索让"第 2 次命中"可确定复现，才能写稳定断言。真检索（1.7）的随机性会把"循环逻辑对不对"和"检索准不准"混在一起——**排查时你会不知道该修哪边**。

</details>

**动手任务（做到这步算通过）**

给循环加一个**新退出条件：连续两轮结果相同就退出**（避免原地打转）。

通过标准：

- 在 state 里加 `lastHit`（覆盖）与 `sameCount`（覆盖）；
- `retrieve` 比较本次 `hit` 与 `lastHit`，相同则 `sameCount+1`；
- 条件边：`sameCount >= 2` → answer（答复里注明"检索无进展"）；
- 用 `mvn test` 断言：`succeedAt=0`、`maxAttempts=10` 时，实际 `attempts` 远小于 10。

**拓展挑战**

把 `LoopGraph` 的 `maxAttempts` 改成**从图外部传入**（`RunnableConfig` 或 state 初值），然后回答：**这个值该不该允许"每次请求不同"？**（提示：不同用户/不同问题类型的预算不同，但"可配置"也意味着"可被客户端篡改"。）

---

## 10. 本节小结与延伸

**三行回顾**

1. **退出条件必须进 state**（`attempts`/`found`）：节点里的计数器活不过断点续跑，3.4 会当场验证这一点。
2. **循环必须制造进展**：每轮换关键词，并写成测试；否则环在逻辑上已经是死循环，只是被刹车停住。
3. **`maxAttempts` 与 `setMaxIterations` 是两件事**：前者是业务出口（正常答复），后者是安全阀（异常）。撞上限抛的是 `CompletionException`，根因在 cause 里。

**延伸阅读**

- LangGraph 的循环与递归上限（Python 版对照）：<https://langchain-ai.github.io/langgraph/concepts/low_level/#recursion-limit>
- LangGraph4j 的 `setMaxIterations` 与 `CompileConfig`：<https://github.com/langgraph4j/langgraph4j>
- 重试预算与退避（与环的区别）：回到 1.5 的 `ResilientLlmClient`

**下一节预告**：3.4 接上 **checkpointer**——把 state 落到磁盘，然后**真的杀掉进程**，再恢复。你会看到本节那个 `attempts` 为什么必须进 state：恢复后它会从 2 继续，而不是从 1 重来。

---

## 修订记录

- 2026-12-06 初稿（实测：2 次命中退出 / 3 次收手 / 撞上限 8 抛 CompletionException；110 个测试）
