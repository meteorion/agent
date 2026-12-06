---
section: "3.5"
title: "用 interrupt 做人工审批门禁"
stage: 3
status: done
depth: L2
difficulty: 4
minutes: 100
milestone: M3
depends_on: ["3.4"]
produces:
  - "src/main/java/com/example/servicedesk/graph/ApprovalGraph.java"
verifies: "演示拒绝后走降级路径，重复恢复同一 thread 不重复执行副作用"
part: null
updated: "2026-12-06"
---

# 3.5 用 interrupt 做人工审批门禁

## 0. 本节导航

**位置**：3.4 让图能"停下来再接着走"，本节让它在**该停的地方停**——高危操作之前，等人点头。这是 M3 最后两块拼图之一（3.6 流式、3.7 子图收尾）。

**本节你将获得**

1. 一个真门禁：**批准 → 执行一次副作用；拒绝 → 走降级路径、副作用 0 次**（两个分支都实测）。
2. 一条关键证据：**重复恢复已完成的会话，`actCount` 仍是 1**——副作用不会重复执行。
3. 看清 interrupt 的本质：它**就是 3.4 的"检查点 + 不给输入"**，只是多了一个"在哪个节点前停"的声明。
4. 审批输入必须由**宿主/用户**注入，不能由模型决定（2.6 的"自我批准"在阶段三的复现）。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 3.4 已完成 | `mvn test` | 117 个用例全绿（含本节 4 个） |
| 知道 `resume` 不给新输入 | 3.4 | —— |

**难度** ★★★★☆　**时长** 100 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：高危操作，自动流程自己批了。**

模型判断"这个工单应该重置密码"，图就一路执行到底。**审批不在链路上**——它只存在于"我们的 SOP 说要有审批"这句话里。出事时你会发现：**流程没有门，只有文档有门。**

**场景二：审批靠聊天，拒绝后没有下一步。**

你在群里问"这个能重置吗"，有人说"不行"。然后呢？图已经跑完了。**拒绝必须有代码路径**（降级、转人工、写原因），而不是一句口头答复。

**场景三：审批完重启，又执行了一次。**

3.4 的坑在审批场景更致命：恢复一次、重跑一次 `act` → **重置了两次密码**。本节要用测试证明它只执行一次。

---

## 2. 核心概念与架构设计

### 2.1 类比：银行大额转账

| 银行 | 本节 |
|---|---|
| 柜员录单，**不直接执行** | `draft` 节点准备好提案 |
| 系统挂起，等主管授权 | `interruptBefore("approve")` 暂停 |
| 主管批准 → 执行；拒绝 → 退回 | `resume(approved=true/false)` 两个分支 |
| 同一笔交易只能执行一次 | 已完成会话重复恢复不重跑 `act` |

> **这个类比在哪儿失效**：银行柜员会核对"批准人有没有权限"；你的图只会读 `approved` 这个布尔值。**审批人身份校验**必须自己加（作业②，2.6 的作用域可以复用）。

### 2.2 形状

```mermaid
graph TD
    S((START)) --> D[draft<br/>准备提案]
    D --> I{{⏸ interruptBefore approve<br/>落检查点，等人}}
    I -->|approved=true| A[act<br/>执行副作用]
    I -->|approved=false| F[fallback<br/>取消 + 转人工]
    A --> G[finish]
    F --> G
    G --> E((END))
```

**注意暂停点在 `approve` 之前**：图跑完 `draft` 就停，`approve` 节点还没执行——此时 state 里没有 `decision`。

### 2.3 interrupt 与 3.4 的关系

| 3.4 的 resume | 3.5 的 interrupt |
|---|---|
| 你**主动**选一个时刻停（崩溃/超时） | 图**按配置**在指定节点前停 |
| 恢复时没有输入可用 | 恢复时**注入**审批结论 |
| 目的是"不丢进度" | 目的是"不越权" |

**本质相同**：都依赖"检查点 + `GraphInput.resume`"。这也是为什么 3.4 必须先讲。

### 2.4 边界：门禁不解决什么

- **审批人是谁**：本节只读布尔值，没校验"谁批的、有没有权"。生产必须校验（2.6 的 scope + 审批人 ID）。
- **审批超时**：没人处理就一直挂着。要有 TTL + 超时兜底（默认拒绝）。
- **审批与状态一致性**：暂停期间业务数据可能变了（提案里的资产已转手）。恢复时要**重新校验**提案前提。
- **多实例**：同一 thread 只能有一个实例在恢复（3.4 坑 3）。

---

## 3. 环境与版本

**无新依赖**。用 `CompileConfig.interruptBefore(...)` + 3.4 的 `FileSystemSaver`。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

**本节验证过的版本组合**：JDK 21.0.8 / LangGraph4j 1.8.7 / 117 个测试。

---

## 4. 代码实战

### 4.1 `ApprovalGraph.java`

```java
// file: src/main/java/com/example/servicedesk/graph/ApprovalGraph.java
package com.example.servicedesk.graph;

import java.nio.file.Path;
import java.util.Map;
import org.bsc.langgraph4j.CompileConfig;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphDefinition;
import org.bsc.langgraph4j.GraphInput;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.action.AsyncEdgeAction;
import org.bsc.langgraph4j.action.AsyncNodeAction;
import org.bsc.langgraph4j.checkpoint.FileSystemSaver;
import org.bsc.langgraph4j.serializer.std.ObjectStreamStateSerializer;
import org.bsc.langgraph4j.state.AgentState;

public final class ApprovalGraph {

    public static final String PAUSE_BEFORE = "approve";

    private ApprovalGraph() {
    }

    public static CompiledGraph<AgentState> build(Path checkpointDir, Runnable beforeAct)
            throws GraphStateException {
        FileSystemSaver saver = new FileSystemSaver(checkpointDir,
                new ObjectStreamStateSerializer<AgentState>(AgentState::new));

        CompileConfig config = CompileConfig.builder()
                .checkpointSaver(saver)
                .interruptBefore(PAUSE_BEFORE)     // ← 门禁：执行 approve 之前停下
                .recursionLimit(10)
                .build();

        return new StateGraph<AgentState>(AgentState::new)
                .addNode("draft", AsyncNodeAction.node_async(
                        state -> Map.of("step", "draft", "proposal", "为 zhang.san 重置 VPN 凭据")))
                // approve 节点只做一件事：把审批输入翻译成 decision
                .addNode(PAUSE_BEFORE, AsyncNodeAction.node_async(state -> {
                    boolean approved = state.<Boolean>value("approved").orElse(false);
                    return Map.of("step", "approve", "decision", approved ? "approved" : "rejected");
                }))
                .addNode("act", AsyncNodeAction.node_async(state -> {
                    beforeAct.run();
                    int count = state.<Integer>value("actCount").orElse(0) + 1;
                    return Map.of("step", "act", "actCount", count, "result", "已提交重置 RST-0001");
                }))
                .addNode("fallback", AsyncNodeAction.node_async(
                        state -> Map.of("step", "fallback", "result", "已取消，转人工复核")))
                .addNode("finish", AsyncNodeAction.node_async(
                        state -> Map.of("step", "finish", "answer", "完成：可回复用户")))
                .addEdge(GraphDefinition.START, "draft")
                .addEdge("draft", PAUSE_BEFORE)
                .addConditionalEdges(PAUSE_BEFORE,
                        AsyncEdgeAction.edge_async(state -> state.value("decision", "rejected")),
                        Map.of("approved", "act", "rejected", "fallback"))
                .addEdge("act", "finish")
                .addEdge("fallback", "finish")
                .addEdge("finish", GraphDefinition.END)
                .compile(config);
    }

    public static RunnableConfig config(String threadId) {
        return RunnableConfig.builder().threadId(threadId).build();
    }

    /** 跑到审批点就停。 */
    public static AgentState start(CompiledGraph<AgentState> graph, String threadId) {
        return graph.invoke(Map.of("request", "重置 zhang.san 的 VPN 凭据"), config(threadId))
                .orElseThrow(() -> new IllegalStateException("没有产出状态"));
    }

    /** 注入审批结论并继续。 */
    public static AgentState approve(CompiledGraph<AgentState> graph, String threadId, boolean approved) {
        return graph.invoke(GraphInput.resume(Map.of("approved", approved)), config(threadId))
                .orElseThrow(() -> new IllegalStateException("没有产出状态"));
    }
}
```

### 4.2 测试

`graph/ApprovalGraphTest` 共 4 个用例：

| 用例 | 断言 |
|---|---|
| `pausesBeforeApproval` | `step=draft`、`answer` 空、`decision` 空、检查点已落盘 |
| `approvalRunsSideEffectOnce` | `actCount=1`、`result` 含 `RST-0001`、外部副作用计数 `=1` |
| `rejectionSkipsSideEffect` | `result` 含「取消/人工复核」、`actCount=0`、副作用计数 `=0` |
| `resumingCompletedThreadDoesNotRerun` | 再恢复一次，`actCount` 仍 `1`、副作用仍 `1` |

---

## 5. 逐块拆解

**① 为什么暂停点写在 `CompileConfig` 而不是节点里**

因为"哪里该停下来等审批"是**流程配置**，不是某个节点的业务逻辑。写在 config 里，可以按环境切换（开发环境不打扰、生产环境必停），节点代码不用改。**门禁的位置属于编排层，不属于节点层。**

**② 为什么 `approve` 节点只做"翻译"**

它把 `approved`（布尔输入）翻译成 `decision`（路由值），不执行任何业务。这样：路由逻辑集中在 conditional edge 的映射表里，节点本身可以被测试（给 `approved=true/false` 断言输出）。

**③ 为什么拒绝要走 `fallback` 而不是抛异常**

因为"用户拒绝了"是**正常业务结果**，不是错误。抛异常会让调用方看到 500、让监控把拒绝计入错误率（1.8 的"不可采信"也是同一原则：正常分支不该走异常通道）。

**④ 为什么恢复时要 `GraphInput.resume(Map)` 而不是 `invoke(Map)`**

`resume` 表示"接着上次的检查点走，并把这些值合并进状态"；`invoke` 表示"开始一次新运行"。用错了，图会从 `draft` 重新开始——**审批白等**。

**⑤ 为什么重复恢复不会重跑 `act`**

因为 `act` 的检查点已经写入（它跑完了），恢复点在 `finish` 之后 / `END` 之前。本节实测：第二次 `approve` 后 `actCount` 仍是 1、外部副作用仍是 1。**这是 3.4"检查点是节点完成后写入"的直接推论**——只有未完成的节点才会重跑。

**⑥ 为什么审批结论必须从外部注入**

因为模型会"猜一个批准"（2.6 的自我批准）。审批是**人的决定**：CLI/前端把点击结果作为 `approved` 传进来；模型只能描述"需要审批"，不能提供"已批准"。

---

## 6. 「故意改坏它」对照实验

### 实验 A：把 `interruptBefore` 删掉

```java
CompileConfig config = CompileConfig.builder().checkpointSaver(saver).build();
```

图会一路跑到 `finish`：`approved` 从来没被设置 → `approve` 节点读到 `false` → 走 fallback。**结果看起来"安全"（拒绝了），但其实是"门根本没装"**——只要有人在 state 里预置 `approved=true`，就会直接执行。

### 实验 B：拒绝时抛异常

```java
.addNode("fallback", node_async(state -> { throw new IllegalStateException("用户拒绝"); }))
```

调用方拿到 500，而不是"已取消，转人工"。**用户拒绝了，系统却报错**——这不是门禁，是故障。

### 实验 C：恢复时新开一个 threadId

```java
ApprovalGraph.approve(graph, "t-other", true);   // 错误：t-other 没有检查点
```

恢复会失败（无检查点）或从 START 重跑（取决于实现）。**审批结论落不到原会话上**，原会话永远挂着。

---

## 7. 验证与预期输出

```powershell
mvn -q clean compile
mvn -q dependency:build-classpath "-Dmdep.outputFile=target/cp.txt"
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.ApprovalDemo
```

实测输出（原文，完整）：

```
=== ① 跑到审批点：图停住了 ===
step      : draft
proposal  : 为 zhang.san 重置 VPN 凭据
有 answer 吗: false

=== ② 批准：注入 approved=true 并继续 ===
step   : finish
result : 已提交重置 RST-0001
actCount: 1

=== ③ 拒绝：另一个会话，走降级路径 ===
step   : finish
result : 已取消，转人工复核
actCount: 0（拒绝时不执行副作用）

=== ④ 重复恢复已完成的会话：副作用不重复 ===
step   : finish
actCount: 1（与 ② 相同）
模板元数据: {threads=2 个（t-approve / t-reject）}
```

**四个读数**

| 读数 | 含义 |
|---|---|
| ① `step=draft`、`answer` 空 | 暂停是**真的停了**，不是"跑完了但没返回" |
| ② `actCount=1` | 批准后副作用执行**一**次 |
| ③ `actCount=0` | 拒绝**完全不碰**副作用，走 fallback |
| ④ 仍为 `1` | **重复恢复不重跑已完成节点**（本节的 `verifies`） |

跑测试：

```
[INFO] Tests run: 4 ... ApprovalGraphTest
[INFO] Tests run: 117, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：审批人由模型填，形成"自我批准"

**现象**：审计发现高危操作的审批人是一个从未审批过的人名。

**根因**：把 `approved` 当普通参数让模型输出（2.6 场景二在阶段三的复现）。

**修法**：`approved` 只能由**宿主/前端**通过 `resume` 注入；服务端还要校验"这个审批人有没有该操作的审批权"（scope + 角色）。

### 坑 2：拒绝被计入错误率，告警天天响

**现象**：拒绝率 30%，但系统被标成"错误率高"。

**根因**：拒绝走异常通道。

**修法**：拒绝是正常分支（走 `fallback`），单独记 `rejected_count`；只有"审批服务不可用/超时"才计入错误。

### 坑 3：审批会话永远挂着

**现象**：暂停的会话没人处理，检查点越积越多，磁盘和列表都在涨。

**根因**：没有 TTL 与超时兜底。

**修法**：给暂停会话设 TTL（如 24h 自动拒绝并写原因）；前端把"待审批"做成显式队列，而不是隐式等待。

### 坑 4：恢复时提案前提已变

**现象**：审批通过后照原提案执行，但资产已经转给别人了。

**根因**：`draft` 时的假设在暂停期间失效，`act` 没重新校验。

**修法**：`act` 开头**重新校验前提**（资产归属、权限、工单状态）；不满足则走 fallback 并写明原因。

---

## 9. 自检与作业

**Q1：为什么暂停点放在 `approve` 之前，而不是 `act` 之前？**

<details><summary>答案</summary>

两者都能停，但放 `approve` 之前有个好处：**`approve` 节点承担"把审批输入转成决策"的职责**，它的执行本身就是"审批已发生"的标志。若停在 `act` 之前，`approve` 就得在恢复后再跑，状态可见性更绕。**停在哪，决定了哪些节点会在恢复前执行**——这要按"哪个动作必须发生在审批之后"来定。

</details>

**Q2：如果审批通过后 `act` 崩了，恢复时会怎样？**

<details><summary>答案</summary>

会重跑 `act`（它的检查点没写成）——所以 `act` 必须幂等（3.4 的结论在审批场景同样成立）。本节测试里 `actCount` 只到 1，是因为第二次恢复时 `act` 已完成的检查点存在；**崩溃场景下它会变成 2**，这是设计上要知道的。

</details>

**Q3：拒绝后的"转人工复核"算不算把问题推给下一个人？**

<details><summary>答案</summary>

如果只是把状态标成"转人工"而没有队列、没有通知、没有 SLA，那就是。**门禁的完整形态包含"拒绝之后谁接"**：写工单、指派、SLA 计时。本节只做到"状态与答复"，生产里要接工单系统。

</details>

**动手任务（做到这步算通过）**

给审批加**超时兜底**：暂停超过 T 分钟未处理 → 自动按拒绝处理，并在 `result` 里写"审批超时自动拒绝"。

通过标准：

- 在 `state` 里记 `pausedAt`（时间戳）；
- 恢复时若 `now - pausedAt > T`，强制 `decision=rejected`（即使传了 `approved=true`）；
- `mvn test` 断言：伪造一个 2 小时前的 `pausedAt`，`approve(true)` 仍走 fallback 且 `result` 含"超时"。

**拓展挑战**

把审批**分两级**（主管 + 安全组）：两次 `resume` 分别注入 `approvedBy` 与 `securityApproved`，两级都通过才执行 `act`。

然后回答：**两级审批的状态该怎么放？**（提示：两个布尔 vs 一个 `List<String>` 已批列表——后者能表达"顺序无关、重复批准去重"。）

---

## 10. 本节小结与延伸

**三行回顾**

1. **门禁 = 停止点（config）+ 外部输入（resume）+ 降级路径（fallback）**：三者缺一，都不是真门禁。
2. **interrupt 就是 3.4 的"检查点 + 不带输入"**，只是停止点由配置声明；恢复必须用 `resume(Map)`，用 `invoke` 会从头开始。
3. **已完成节点不重跑**（本节实测 `actCount` 恒为 1），但**未完成节点会重跑**——所以 `act` 仍要幂等（3.4 的结论）。

**延伸阅读**

- LangGraph 的 human-in-the-loop 与 interrupt（Python 版对照）：<https://langchain-ai.github.io/langgraph/concepts/human_in_the_loop/>
- LangGraph4j 的 `interruptBefore` / `interruptAfter`：<https://github.com/langgraph4j/langgraph4j>
- 高危操作的审批与职责分离（SoD）：<https://en.wikipedia.org/wiki/Separation_of_duties>

**下一节预告**：3.6 把"图在干嘛"讲给用户——`stream()` 出每个节点的中间状态，你会看到"检索中 → 调工具 → 等审批"的正确顺序，以及为什么**流式输出不能只发最终答案**。

---

## 修订记录

- 2026-12-06 初稿（实测：暂停在 draft、批准 actCount=1、拒绝 actCount=0、重复恢复仍为 1；117 个测试）
