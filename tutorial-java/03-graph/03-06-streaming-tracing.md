---
section: "3.6"
title: "流式输出与可观测：把「图在干嘛」讲给用户"
stage: 3
status: done
depth: L2
difficulty: 3
minutes: 80
milestone: M3
depends_on: ["3.5"]
produces:
  - "src/main/java/com/example/servicedesk/graph/StreamingGraph.java"
verifies: "能看到「检索中→调工具→等审批」的正确顺序"
part: null
updated: "2026-12-06"
---

# 3.6 流式输出与可观测：把「图在干嘛」讲给用户

## 0. 本节导航

**位置**：3.4/3.5 让图能停能续，本节让**用户知道它在停、在干嘛**。这是 M3 的"体验"层：同样是 510ms，有没有事件流决定了用户觉得"系统在干活"还是"系统死了"。

**本节你将获得**

1. 一条真实的事件流：`__START__ → retrieve → call_tool`，**停在审批点**，没有 `answer`（实测时间 336 / 506 / 507 ms）。
2. 一个诚实的结论：**事件顺序可信，逐节点时间戳不可信**——同一批次的 `approve` 与 `answer` 会共享毫秒（实测 128/129）。
3. 与 1.3 的对照：**LLM 流式的单位是 token，图流式的单位是节点**——两者解决不同问题。
4. 一套"事件 → 用户话术"的映射，避免把内部节点名直接甩给用户。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 3.5 已完成 | `mvn test` | 120 个用例全绿（含本节 3 个） |
| 知道 SSE 与 `data:` 帧 | 1.3 | —— |

**难度** ★★★☆☆　**时长** 80 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：用户盯着空白 8 秒。**

工单处理要走"检索 → 调工具 → 等审批 → 生成答复"。**只在最后返回`answer`**，用户在这 8 秒里只能看转圈——他不知道是在干活，还是卡死了，于是刷新或重试，把负载翻倍。

**场景二：审批在等，但界面上没有任何提示。**

图停在 `approve` 前（3.5），检查点写好了、状态也对——但**没人知道"正在等谁批"**。于是"明明提交了却没反应"变成客服工单。

**场景三：日志里只有"完成/失败"两行。**

出了问题（比如检索慢、工具超时），你只有最终结果，没有**每一步的耗时与产出**。排查时只能猜。

---

## 2. 核心概念与架构设计

### 2.1 两种"流"，别混为一谈

| | LLM 流式（1.3） | 图流式（本节） |
|---|---|---|
| 单位 | token（`data:` 帧） | **节点事件**（`NodeOutput`） |
| 解决 | 首字延迟（用户更早看到文字） | **过程可见**（用户知道走到哪） |
| 关闭后 | 仍然拿到完整答案 | 仍然能拿到最终 state |
| 典型误用 | 用图流式替代 token 流 | 用 token 流替代图流式 |

**一句话**：token 流让"答案出现得更早"，节点流让"过程不黑箱"。两者都要有。

### 2.2 事件长什么样

```mermaid
sequenceDiagram
    participant U as 用户
    participant G as 图
    participant A as 审批人
    G->>U: [336ms] __START__（边界标记）
    G->>U: [506ms] 检索中… 知识库命中 2 条
    G->>U: [507ms] 调工具… query_permission -> 有 vpn-reset
    Note over G: ⏸ 停在 approve 之前（3.5 的门禁）
    G->>U: 等待审批（本节没有自动发出——这是作业①）
    A->>G: resume(approved=true)
    G->>U: [128ms] 审批结论: approved
    G->>U: [129ms] 生成答复…
    G->>U: [132ms] __END__
```

**注意两个反直觉点**：
1. `__START__` / `__END__` 也是事件（框架的边界标记），别把它们当业务节点；
2. `approve` 与 `answer` 的时间戳几乎相同（128/129）——**这不是 bug，是批次合并**。

### 2.3 三层可观测量

| 层 | 拿什么 | 给谁看 |
|---|---|---|
| 节点事件 | `NodeOutput.node()` + `state()` | 用户（进度条/文案）、日志 |
| 状态快照 | `state.value(...)` | 排查（每步的中间值） |
| 最终结果 | `invoke()` 的返回值 | 业务（写库、答复） |

**流式不是"另一套执行"，而是"同一套执行多了一个观察口"**——这一点决定了你可以中途取消、可以边流边落库。

### 2.4 边界：流式给不了什么

- **不能当实时延迟指标**：批次合并会让多个节点共享毫秒（本节实测），用它算"每步耗时"会得到 0ms。
- **不含节点内部进度**：一个节点跑 5 秒，流式只能先给你一条"开始"，中途没有更细的粒度（要更细得自己拆节点）。
- **断线不续传**：流断了（尤其走 HTTP 时）就是丢了，客户端要重连并重新拉状态（2.5 的结论同样适用）。
- **不是审计日志**：事件只在流里出现一次，要审计必须落盘（3.4 的检查点 + 显式事件日志）。

---

## 3. 环境与版本

**无新依赖**。用 `CompiledGraph.stream(...)` 返回的 `AsyncGenerator<NodeOutput<State>>`（可迭代）。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

**本节验证过的版本组合**：JDK 21.0.8 / LangGraph4j 1.8.7 / 120 个测试。

---

## 4. 代码实战

### 4.1 `StreamingGraph.java`

```java
// file: src/main/java/com/example/servicedesk/graph/StreamingGraph.java
package com.example.servicedesk.graph;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bsc.langgraph4j.CompileConfig;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphDefinition;
import org.bsc.langgraph4j.GraphInput;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.NodeOutput;
import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.action.AsyncNodeAction;
import org.bsc.langgraph4j.checkpoint.FileSystemSaver;
import org.bsc.langgraph4j.serializer.std.ObjectStreamStateSerializer;
import org.bsc.langgraph4j.state.AgentState;

public final class StreamingGraph {

    /** 一条对用户可见的事件：节点名 + 该节点的说明 + 相对开始的毫秒。 */
    public record Event(String node, String message, long elapsedMillis) {
    }

    private StreamingGraph() {
    }

    public static CompiledGraph<AgentState> build(Path checkpointDir) throws GraphStateException {
        FileSystemSaver saver = new FileSystemSaver(checkpointDir,
                new ObjectStreamStateSerializer<AgentState>(AgentState::new));

        return new StateGraph<AgentState>(AgentState::new)
                .addNode("retrieve", AsyncNodeAction.node_async(state -> {
                    sleep(120);
                    return Map.of("step", "retrieve", "hit", "知识库命中 2 条");
                }))
                .addNode("call_tool", AsyncNodeAction.node_async(state -> {
                    sleep(160);
                    return Map.of("step", "call_tool", "tool", "query_permission -> 有 vpn-reset");
                }))
                .addNode("approve", AsyncNodeAction.node_async(state -> {
                    boolean approved = state.<Boolean>value("approved").orElse(false);
                    return Map.of("step", "approve", "decision", approved ? "approved" : "rejected");
                }))
                .addNode("answer", AsyncNodeAction.node_async(state -> {
                    sleep(100);
                    return Map.of("step", "answer", "answer", "已按知识库给出重置步骤，并记录审批结论");
                }))
                .addEdge(GraphDefinition.START, "retrieve")
                .addEdge("retrieve", "call_tool")
                .addEdge("call_tool", "approve")
                .addEdge("approve", "answer")
                .addEdge("answer", GraphDefinition.END)
                .compile(CompileConfig.builder()
                        .checkpointSaver(saver)
                        .interruptBefore("approve")
                        .recursionLimit(10)
                        .build());
    }

    public static RunnableConfig config(String threadId) {
        return RunnableConfig.builder().threadId(threadId).build();
    }

    /** 开始一次流式执行，收集事件（跑到审批点为止）。 */
    public static List<Event> streamStart(CompiledGraph<AgentState> graph, String threadId) {
        long start = System.nanoTime();
        List<Event> events = new ArrayList<>();
        for (NodeOutput<AgentState> output : graph.stream(
                Map.of("request", "重置 zhang.san 的 VPN 凭据"), config(threadId))) {
            events.add(new Event(output.node(), describe(output), elapsed(start)));
        }
        return List.copyOf(events);
    }

    /** 批准后继续流式执行。 */
    public static List<Event> streamResume(CompiledGraph<AgentState> graph, String threadId) {
        long start = System.nanoTime();
        List<Event> events = new ArrayList<>();
        for (NodeOutput<AgentState> output : graph.stream(
                GraphInput.resume(Map.of("approved", true)), config(threadId))) {
            events.add(new Event(output.node(), describe(output), elapsed(start)));
        }
        return List.copyOf(events);
    }

    /** 事件 → 用户话术。这里是唯一该写"人话"的地方，节点名不要直接露给用户。 */
    private static String describe(NodeOutput<AgentState> output) {
        AgentState state = output.state();
        String step = state.value("step", "");
        return switch (output.node()) {
            case "retrieve" -> "检索中… " + state.value("hit", "");
            case "call_tool" -> "调工具… " + state.value("tool", "");
            case "approve" -> "审批结论: " + state.value("decision", "");
            case "answer" -> "生成答复… " + step;
            default -> step.isBlank() ? output.node() : output.node() + "(" + step + ")";
        };
    }

    private static long elapsed(long startNanos) {
        return Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
```

### 4.2 测试

`graph/StreamingGraphTest` 共 3 个用例：

| 用例 | 断言 |
|---|---|
| `stopsAtApproval` | 含 `retrieve`/`call_tool`，不含 `approve`/`answer`，含 `__START__` |
| `resumeStreamsToEnd` | 事件恰为 `approve → answer → __END__`，且含「审批结论: approved」 |
| `eventOrderIsStable` | `retrieve` 的下标小于 `call_tool` |

**刻意不断言时间戳**：批次合并让多个节点共享毫秒，断时间戳会让测试随机红（1.2 §7 的老教训）。

---

## 5. 逐块拆解

**① 为什么流式单位是"节点"而不是"字"**

因为图的可观测边界就是节点边界。**节点内部发生什么，图不知道**——你在节点里调了一次模型，模型吐了 100 个 token，图只能给你一条"这个节点完成了"。要更细的粒度，得把节点拆小，或在节点内部自己发事件。

**② 为什么 `stream()` 和 `invoke()` 能混用**

它们跑的是同一套执行，只是观察方式不同：`invoke` 只等最终结果，`stream` 逐个产出 `NodeOutput`。所以可以"边流边看、最后仍拿 state"——本节的 `streamStart` 就是收集事件后再看最终 state。

**③ 为什么 `__START__` / `__END__` 要过滤掉**

它们不是业务节点，是框架的边界标记。直接显示给用户会变成"__START__ 完成了"这种莫名其妙的文案；**前端协议里应该把它们映射成"开始/结束"或直接丢弃**。

**④ 为什么时间戳不能当延迟指标**

本节实测：`approve` 128ms、`answer` 129ms——而 `answer` 节点里明明 `sleep(100)`。原因是**多个节点的输出可能在同一批里合并产出**。**顺序可信、粒度不可信**，这条必须写进协议说明，否则前端会用 0ms 算出"这一步没耗时"。

**⑤ 为什么"等待审批"要单独发事件**

因为**暂停期间没有任何节点在跑**，事件流自然就停了。用户看到的是"停在调工具之后"，而不是"正在等审批"。这个信号必须由**外层**发（前端根据 state 或服务端根据 interrupt 状态主动推），节点发不出来（3.5 的 interrupt 发生在节点之间）。**这是本节最容易漏的一条**，作业① 就是补它。

**⑥ 为什么 `describe()` 要单独一个 switch**

因为**节点名是给机器看的，话术是给人看的**。把两者混在一起，改文案就得改图结构；分开后：节点名稳定（可观测/可断言），文案可独立迭代（甚至国际化）。这是"可观测"落地的最小实践。

---

## 6. 「故意改坏它」对照实验

### 实验 A：只保留最终事件

```java
events.removeIf(e -> !e.node().equals("answer"));
```

用户只看到"生成答复…"，前面 500ms 全黑。**这就是不做流式的系统**——技术上没区别，体验上前 500ms 等于不存在。

### 实验 B：把节点名直接当文案

```java
case "retrieve" -> "retrieve";
case "call_tool" -> "call_tool";
```

用户看到英文内部标识（`call_tool`），既不懂也不会因此更信任系统。**可观测不等于可读。**

### 实验 C：用事件时间戳算每步耗时

```java
long stepCost = second.elapsed - first.elapsed;   // 得到 1ms / 0ms
```

你会得出"检索 1ms、审批 0ms"的荒谬结论——**因为它们是同一批产出的**。真实耗时要用节点内部的计时（或框架的 trace）。

---

## 7. 验证与预期输出

```powershell
mvn -q clean compile
mvn -q dependency:build-classpath "-Dmdep.outputFile=target/cp.txt"
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.StreamingDemo
```

实测输出（原文，完整）：

```
=== ① 流式执行（到审批点停）===
  [ 335ms] __START__    __START__
  [ 506ms] retrieve     检索中… 知识库命中 2 条
  [ 507ms] call_tool    调工具… query_permission -> 有 vpn-reset
事件数: 3，是否有 answer 事件: false

=== ② 审批通过后继续流式执行 ===
  [ 128ms] approve      审批结论: approved
  [ 129ms] answer       生成答复… answer
  [ 132ms] __END__      __END__(answer)

=== ③ 对照：首个业务事件 vs 阶段完成 ===
首个业务事件: 506ms（用户此刻看到「检索中」）
阶段完成    : 507ms（用户看到「等审批」）
若只发最终答案：用户在这段时间里看到的是空白。

注意：__START__/__END__ 也是事件（框架的边界标记）；
      同一批次的多个节点可能共享时间戳——**顺序可信，逐节点延迟不可信**。
```

**四个读数**

| 读数 | 含义 |
|---|---|
| ① 无 `answer` 事件 | 流在审批点**真的停了**（与 3.5 的门禁对齐） |
| ② 事件恰为 `approve → answer → __END__` | 恢复只跑"未完成的部分" |
| `approve` 128 / `answer` 129 | 批次合并：**顺序对、间隔不可信** |
| 首个业务事件 506ms | 用户在这之前看到的是 `__START__`（应映射成"开始处理"） |

跑测试：

```
[INFO] Tests run: 3 ... StreamingGraphTest
[INFO] Tests run: 120, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：把内部节点名暴露给用户

**现象**：前端显示"call_tool 完成"、"approve 等待中"，用户问"什么是 call_tool"。

**根因**：事件直接透传，没有文案层。

**修法**：`describe()` 式的映射层；节点名只进日志与指标，不进 UI。

### 坑 2：用事件时间戳做 SLA/耗时统计

**现象**：监控显示"每步 0–1ms"，与真实体感（秒级）完全不符。

**根因**：批次合并 + 事件在节点**完成后**才发出。**"事件间隔"≠"节点耗时"。**

**修法**：节点内部打点（进入/退出各一条），或用框架的 trace；事件流只用于"顺序与阶段"。

### 坑 3：流断了以为能续

**现象**：前端弱网断线重连，进度条从 0 开始，但后端其实已经跑到"等审批"。

**根因**：把流当成了可续传的通道（SSE 的 `Last-Event-ID` 老思路，2.5 已删）。

**修法**：断线后**重新拉状态**（`getState`/检查点），用"当前 stage"渲染，而不是重放事件流。

### 坑 4：等待审批期间静默

**现象**：界面上停在"调工具"，用户以为卡死；其实在等人批。

**根因**：暂停时没有节点在跑，事件流自然停止（§5⑤）。

**修法**：外层心跳事件（"正在等待 li.si 审批，已等待 2 分钟"）；前端按 state 的 `interrupt` 状态渲染。

---

## 9. 自检与作业

**Q1：为什么 `stream()` 能拿到每个节点的中间 state，而 `invoke()` 不能？**

<details><summary>答案</summary>

`invoke()` 的契约是"只要最终结果"，中间态被丢弃；`stream()` 的契约是"逐节点产出"。**执行路径完全相同**，差别只在返回方式。所以"能不能看到中间态"取决于你选了哪个 API，而不是图的结构。

</details>

**Q2：同一批次的节点共享时间戳，那怎么判断"哪一步慢"？**

<details><summary>答案</summary>

在**节点内部**打点：进入时记 `nanoTime`、退出时再记一次，把差值写进 state（或发一条自定义事件）。事件流的职责是"阶段与顺序"，不是"性能剖析"。

</details>

**Q3：为什么"等待审批"必须由外层发，而不是某个节点发？**

<details><summary>答案</summary>

因为 interrupt 发生在**节点之间**：图停在 `approve` 之前，没有任何节点在执行，所以没有事件可发。这个信号只能由"知道 interrupt 状态"的外层（服务端/前端）发出。

</details>

**动手任务（做到这步算通过）**

给流式加**等待审批的心跳事件**：图停在审批点时，外层每 2 秒发一条"仍在等待审批（已等待 Ns）"，直到恢复。

通过标准：

- 事件列表里出现至少 1 条 `waiting` 类型事件；
- 该事件**不来自节点**（由 `StreamingGraph` 外层方法生成）；
- `mvn test` 断言：`streamStart` 之后、`resume` 之前能拿到 `waiting` 事件（可用"轮询 state 的 `step`"模拟）。

**拓展挑战**

把事件映射成前端协议（`{type: "stage", stage: "retrieving"}`），并回答：**前端该按"事件流"渲染，还是按"最新 state"渲染？**（提示：断线重连时前者丢历史、后者天然幂等——两者要配合：事件驱动即时更新，state 负责重连后的对齐。）

---

## 10. 本节小结与延伸

**三行回顾**

1. **节点流让过程可见**：`stream()` 逐节点产出 `NodeOutput`；与 1.3 的 token 流是两个层次，都要有。
2. **顺序可信、时间戳不可信**：批次合并会让多个节点共享毫秒（实测 128/129）；耗时统计要在节点内部打点。
3. **暂停期间必须由外层发信号**：interrupt 发生在节点之间，事件流会自然停止——"正在等审批"是外层的职责。

**延伸阅读**

- LangGraph 的 streaming 模式（Python 版：values / updates / messages）：<https://langchain-ai.github.io/langgraph/concepts/streaming/>
- LangGraph4j 的 `stream()` 与 `StreamMode`：<https://github.com/langgraph4j/langgraph4j>
- 前端进度协议设计（阶段 + 心跳 + 重连对齐）：<https://www.patterns.dev/vanilla/observer-pattern>

**下一节预告**：3.7 是 M3 收尾——把"查资产 / 查权限 / 等审批"拆成**子图**，再嵌进主图，并用三个用例做端到端验收（含一条需要审批的）。这节会把 3.1–3.6 全部串起来。

---

## 修订记录

- 2026-12-06 初稿（实测：事件 335/506/507ms，审批点停止；恢复事件 approve/answer/END 为 128/129/132；120 个测试）
- 2026-12-06 修：demo 原先用"首个事件"（含 `__START__`）当用户可见时间，改为"首个业务事件"并显式说明批次时间戳不可信
