---
section: "3.2"
title: "设计 State：什么才是「真状态」"
stage: 3
status: done
depth: L2
difficulty: 3
minutes: 90
milestone: M3
depends_on: ["3.1"]
produces:
  - "src/main/java/com/example/servicedesk/graph/MemoryState.java"
  - "src/main/java/com/example/servicedesk/graph/MessageGraph.java"
verifies: "能解释 messages 为何必须用追加合并，改错后复现消息丢失"
part: null
updated: "2026-12-06"
---

# 3.2 设计 State：什么才是「真状态」

## 0. 本节导航

**位置**：3.1 建起了图，但节点之间怎么传数据还没说清。本节回答两个问题：**state 里该放什么**、**每个字段该怎么合并**。3.3 用条件边做循环，3.4 的 checkpointer 会把 state 落盘——**落哪些字段、怎么合并，直接决定断点续跑能不能成立**。

**本节你将获得**

1. 一次可复现的"消息凭空消失"实验：同一张图，只改一条 schema，历史从 **3 条变 1 条**。
2. 一条判据：**每个字段单独选 reducer**——计数器用覆盖、消息用追加。
3. 强类型 `MemoryState`：`messages()` / `turn()` / `answer()`，空状态也不炸。
4. 一个我最初写错的方向（节点自己拼历史 + appender），以及它为什么会指数膨胀。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 3.1 已完成 | `mvn test` | 106 个用例全绿（含本节 3 个） |
| 知道 `Map` 是节点的返回值契约 | 3.1 | —— |

**难度** ★★★☆☆　**时长** 90 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：第三轮对话，模型忘了前两轮。**

用户第 3 次说"上一步说的那个权限"，模型一脸茫然。你查日志：state 里只有最后一条消息。**不是模型忘了，是状态被覆盖了。**

**场景二：你把所有东西都塞进 state。**

问题、答复、检索结果、工具返回、临时变量、异常字符串……state 变成 30 个键的 Map。于是：每个节点都得知道别的节点写过什么；改一个键要全局搜；日志打出来根本没法看。

**场景三：断点续跑之后，历史全丢了。**

3.4 要把 state 序列化到磁盘。如果你从没想过"哪些字段该合并"，恢复出来的 state 就是一堆互相矛盾的值——**checkpointer 只是把你设计上的错误存了下来**。

---

## 2. 核心概念与架构设计

### 2.1 类比：会议纪要 vs 白板

| 白板（覆盖） | 纪要（追加） |
|---|---|
| 每次写都把上次擦掉 | 每次写往后加一页 |
| 适合"当前状态"：待办数、当前阶段 | 适合"历史"：谁说了什么、做过哪些尝试 |
| 丢了就没了 | 可回溯、可审计 |

**一张表里两种都要有**：`turn`（计数器）该覆盖，`messages`（历史）该追加。**按字段选，不是按表选。**

> **这个类比在哪儿失效**：白板擦掉还能靠人记住；state 是**唯一副本**——节点里没有"外部变量"可查。覆盖一旦发生，这段数据在任何地方都不存在了。

### 2.2 数据怎么流

```
节点 A 返回 {"messages": ["第1条"]}
        │
        ▼
┌─────────────────────────────────────┐
│ reducer 决定怎么并进已有 state：      │
│   · 没声明通道 → 覆盖（只剩第1条）     │
│   · appender   → 追加（变成 [1]）      │
└─────────────────────────────────────┘
        │
        ▼
节点 B 返回 {"messages": ["第2条"]}
        │ 覆盖 → [第2条]（第1条消失）
        │ 追加 → [第1条, 第2条]
        ▼
```

### 2.3 什么才是"真状态"

| 该进 state | 不该进 state |
|---|---|
| 多个节点都要读的（问题、历史、当前阶段） | 只在一个节点里用的临时变量 |
| 需要落盘续跑的（进度、待审批项） | 可重算的派生值（条数、长度的冗余副本） |
| 跨节点累积的（消息、工具调用记录） | 大对象原文（放外部存储，state 里放 handle） |

**判据**：*"删掉它，另一个节点还能不能正常工作？"* 不能 → 进 state；能 → 留在节点里。

### 2.4 边界：这套规则的代价

- **追加会无限增长**：消息越攒越多，3.4 的 checkpoint 会越来越大，prompt 也会爆。真实系统要**压缩/滑窗**（4.4 的主题）。
- **覆盖会丢审计**：`turn` 覆盖没问题，但"谁改过 answer"这类审计需求，得单独记事件日志。
- **强类型访问器只是糖**：`MemoryState` 仍然是 Map 包装，写错键名不会编译报错——只能靠测试兜（本节测试就断言了键名）。

---

## 3. 环境与版本

**无新依赖**。用 3.1 引入的 `langgraph4j-core:1.8.7`。

本节用到的 API：

| 目的 | API |
|---|---|
| 声明字段的合并规则 | `Channels.appender(ArrayList::new)` / `Channels.base(Supplier)` |
| 带 schema 建图 | `new StateGraph<MemoryState>(Map<String, Channel<?>>, MemoryState::new)` |
| 读字段 | `AgentState.value(key, default)` |

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

---

## 4. 代码实战

### 4.1 `MemoryState.java`

```java
// file: src/main/java/com/example/servicedesk/graph/MemoryState.java
package com.example.servicedesk.graph;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bsc.langgraph4j.state.AgentState;

public final class MemoryState extends AgentState {

    public MemoryState(Map<String, Object> initData) {
        super(initData);
    }

    /** 对话消息。必须用追加合并，否则每步都会把历史覆盖掉。 */
    public List<String> messages() {
        return this.<List<String>>value("messages")
                .orElseGet(ArrayList::new);
    }

    /** 当前轮次：由节点显式 +1，不用"数消息条数"这种隐式规则。 */
    public int turn() {
        return this.<Integer>value("turn").orElse(0);
    }

    /** 最终答复（只有最后一个节点会写）。 */
    public String answer() {
        return this.value("answer", "");
    }
}
```

### 4.2 `MessageGraph.java`

```java
// file: src/main/java/com/example/servicedesk/graph/MessageGraph.java
package com.example.servicedesk.graph;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphDefinition;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.action.AsyncNodeAction;
import org.bsc.langgraph4j.state.Channel;
import org.bsc.langgraph4j.state.Channels;

public final class MessageGraph {

    private MessageGraph() {
    }

    /** 正确写法：messages 用追加合并。 */
    public static CompiledGraph<MemoryState> withAppend() throws GraphStateException {
        Map<String, Channel<?>> schema = Map.of(
                // appender：节点返回的 List 会被**追加**进已有列表，而不是替换
                "messages", Channels.appender(ArrayList::new));
        return build(schema);
    }

    /** 错误写法：不给 messages 声明通道 → 默认覆盖（后写的把前面全冲掉）。 */
    public static CompiledGraph<MemoryState> withReplace() throws GraphStateException {
        return build(Map.of());
    }

    private static CompiledGraph<MemoryState> build(Map<String, Channel<?>> schema)
            throws GraphStateException {
        return new StateGraph<MemoryState>(schema, MemoryState::new)
                // 注意：每个节点只返回**这一条新消息**，不自己拼历史——拼接是 reducer 的职责
                .addNode("turn1", AsyncNodeAction.node_async(
                        state -> Map.of("messages", List.of("user: VPN 密码忘了"), "turn", 1)))
                .addNode("turn2", AsyncNodeAction.node_async(
                        state -> Map.of("messages", List.of("assistant: 分三步，先登录门户"), "turn", 2)))
                .addNode("turn3", AsyncNodeAction.node_async(
                        state -> Map.of("messages", List.of("user: 第二步提示无权限"),
                                "turn", 3, "answer", "需要主管授予 vpn-reset")))
                .addEdge(GraphDefinition.START, "turn1")
                .addEdge("turn1", "turn2")
                .addEdge("turn2", "turn3")
                .addEdge("turn3", GraphDefinition.END)
                .compile();
    }

    public static MemoryState run(CompiledGraph<MemoryState> graph) {
        return graph.invoke(Map.of())
                .orElseThrow(() -> new IllegalStateException("图没有产出最终状态"));
    }
}
```

### 4.3 测试

`graph/MemoryStateTest` 共 3 个用例：

| 用例 | 断言 |
|---|---|
| `appendKeepsHistory` | 3 条消息、顺序正确、`turn=3`、`answer` 有值 |
| `replaceLosesHistory` | 只剩 1 条（最后一条），但 `turn` 仍是 3 |
| `emptyStateHasDefaults` | 空 state 下三个访问器都给默认值，不抛 NPE |

---

## 5. 逐块拆解

**① 为什么节点只返回"这一条新消息"**

因为**拼接是 reducer 的职责**。节点自己拼历史，等于把合并逻辑复制到每个节点里——一处漏写就连锁出错。**节点只产出增量，框架负责合并**，这条分工是整节的地基。

**② 为什么 `turn` 不声明通道（默认覆盖）是对的**

因为它是**当前值**，不是历史。声明成 appender 会得到一个 `[1,2,3]` 的列表，任何"取值"的代码都得取最后一个——这就是把简单事搞复杂。**按字段语义选 reducer，不是图省事全用同一套。**

**③ 为什么 `MemoryState` 要包一层强类型访问器**

`state.value("messages")` 返回 `Optional<T>`，每个调用点都要写泛型 + 默认值，还容易写错键名。包一层后：读起来像普通 getter、默认值集中在一个地方、键名只出现一次。**代价**：键名写错仍然不会编译报错（Map 语义），只能靠测试。

**④ 为什么 `answer` 用覆盖而不是追加**

因为只有最后一个节点写它，而且是"最终结论"。若用追加，恢复/重跑时会得到多个历史答复，调用方不知道该发哪个。**"唯一结论"用覆盖，"过程记录"用追加。**

**⑤ 为什么本节不把 messages 换成结构化对象**

因为现在是讲**合并规则**，不是讲消息模型。换成 `List<Message>`（role/content）是 3.6 与阶段四的事；此时引入会让"覆盖 vs 追加"的对照被类型细节淹没。

---

## 6. 「故意改坏它」对照实验

### 实验 A：不给 `messages` 声明通道（本节实测）

```
① 追加: turn=3, messages 3 条
② 覆盖: turn=3, messages 1 条（只剩"第二步提示无权限"）
```

**这是最典型的线上 bug**：用户说"上一步提到的权限"，模型答不上——因为上一步真的不在 state 里了。

### 实验 B：给 `turn` 也声明 appender

```java
Map.of("messages", Channels.appender(ArrayList::new),
       "turn", Channels.appender(ArrayList::new))
```

`turn()` 的 `value("turn")` 会拿到一个 `List` 而不是 `Integer`，类型转换失败或取到默认值 0。**结论：合并规则选错，读取侧静默错。**

### 实验 C：节点自己拼历史 + appender（我最初写错的方向）

```java
// 错误方向：节点把 state.messages() + 新消息 一起返回
List<String> delta = new ArrayList<>(state.messages());
delta.add("user: ...");
return Map.of("messages", delta);
```

它不会"丢消息"，而是**指数膨胀**：第 1 步 1 条，第 2 步把 1 条+1 条一起追加 → 3 条，第 3 步 3 条+1 条 → 7 条（这是按语义推演，未单独实跑）。症状是 checkpoint 越来越大、prompt 越来越贵、模型越来越糊涂——**比丢消息更难查**。

---

## 7. 验证与预期输出

```powershell
mvn -q clean compile
mvn -q dependency:build-classpath "-Dmdep.outputFile=target/cp.txt"
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.StateDemo
```

实测输出（原文，完整）：

```
=== ① messages 用追加合并（正确）===
turn    : 3
messages: [user: VPN 密码忘了, assistant: 分三步，先登录门户, user: 第二步提示无权限]
answer  : 需要主管授予 vpn-reset

=== ② messages 没声明通道（默认覆盖，错误）===
turn    : 3
messages: [user: 第二步提示无权限]
answer  : 需要主管授予 vpn-reset

=== 对照 ===
追加: 3 条消息
覆盖: 1 条消息
turn 在两种写法下都是 3 —— 它本来就该被覆盖（计数器），这就是「按字段选 reducer」。
```

**三个读数**

| 读数 | 含义 |
|---|---|
| 同一张图，3 条 vs 1 条 | 差别只在 `Map<String, Channel<?>>` 那一行 |
| `turn` 两种写法都是 3 | 覆盖对计数器是正确行为——**不是"覆盖一定错"** |
| `answer` 都有值 | 唯一结论字段用覆盖，不受本次实验影响 |

跑测试：

```
[INFO] Tests run: 3 ... MemoryStateTest
[INFO] Tests run: 106, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：只测了"最终答复对不对"，没测"历史还在不在"

**现象**：单轮问答全绿，上线后多轮全崩。

**根因**：测试只断言 `answer`，而 `answer` 恰好由最后一个节点写，覆盖与否都能过。**历史丢失是"中间状态"的问题，终态测试看不出来。**

**修法**：对 `messages` 这类累积字段，专门断言**条数与顺序**（本节就是这么做的）。**测终态只能证明"结果对"，测中间态才能证明"过程对"。**

### 坑 2：把大对象塞进 state，checkpoint 瞬间几十 MB

**现象**：3.4 接上 checkpointer 后，每次写盘几百毫秒，磁盘很快满。

**根因**：把检索到的整篇文档、HTTP 原始响应都放进 state，且用了 appender。

**修法**：state 里只放**引用**（chunk id、handle、URI），原文留在外部存储；确需保留原文时设上限（1.3b 的 `Tokens.truncate`）。

### 坑 3：用"字符串拼接"当历史

```java
// 看起来省事，实际很难解析
return Map.of("history", state.answer("history") + "\n" + newMsg);
```

**症状**：想取"最后一条"、"前 3 条"、"按角色过滤"时全靠正则，越写越脆。

**修法**：累积的东西用**结构化列表** + appender；拼接留给渲染层（拼 prompt 时才拼）。

---

## 9. 自检与作业

**Q1：`messages` 用 appender，会不会无限增长？怎么办？**

<details><summary>答案</summary>

会。这是真实代价。三种处理：① 滑窗（只保留最近 N 轮，4.4）；② 摘要（把旧消息压成一段，1.4b 的纠错回喂里已经在用"截断"思路）；③ 分层（短期在 state、长期在外部存储，4.5）。**本节的追加只是起点，压缩是后续章节的主题。**

</details>

**Q2：为什么 `turn` 不直接从 `messages().size()` 推出来？**

<details><summary>答案</summary>

因为"消息条数"与"轮次"不是一回事：一次轮次可能产生多条消息（工具调用 + 工具结果），也可能一条都没有（被拦截）。**派生值看似省字段，实则把语义绑死在实现细节上。** 需要时单独维护 `turn`，比事后从条数反推更可靠。

</details>

**Q3：`MemoryState` 是强类型的，为什么还会写错键名？**

<details><summary>答案</summary>

因为底层仍是 `Map<String,Object>`：`value("messages")` 的键是字符串字面量，编译期不校验。要彻底解决得用注解处理器或代码生成，成本远超收益。**用测试兜住键名**（本节 3 个用例），是性价比最高的做法。

</details>

**动手任务（做到这步算通过）**

给 `MemoryState` 加一个 `toolsUsed` 字段（`List<String>`，用 appender），在 `turn2` 里追加 `"query_permission"`，然后：

- 断言最终 `toolsUsed` 只有 1 条；
- 把它改成**覆盖**（不声明通道），断言只剩最后一条；
- 在笔记里写一句：**为什么"工具调用记录"必须追加？**（提示：审计与去重）

**拓展挑战**

把 `messages` 从 `List<String>` 换成 `List<Message>`（`record Message(String role, String content)`），并加一个 `MessageAppender` 自定义 reducer：当 `role=tool` 时**不追加**（工具结果只影响当前轮）。

然后回答：**自定义 reducer 该放在 state 定义里，还是放在节点里？**——这决定了它能不能被 3.4 的 checkpointer 一致地重放。

---

## 10. 本节小结与延伸

**三行回顾**

1. **state 只放跨节点共享、需要续跑的东西**；派生值与临时变量留在节点里（判据：删掉它别人还工作吗）。
2. **按字段选 reducer**：历史用 `appender`（追加），计数器与唯一结论用默认覆盖——**覆盖本身不是错误，用错地方才是**。
3. 节点只返回**增量**；拼接交给 reducer。节点自己拼历史 + appender = 指数膨胀（比丢消息更难查）。

**延伸阅读**

- LangGraph 的 State / Reducer 概念（Python 版对照）：<https://langchain-ai.github.io/langgraph/concepts/low_level/#state>
- LangGraph4j 的 `Channel` 与 `Channels`：<https://github.com/langgraph4j/langgraph4j>
- 消息累积与上下文压缩的工程权衡：<https://www.anthropic.com/engineering/effective-context-engineering-for-ai-agents>

**下一节预告**：3.3 给图加**循环**——"信息不足 → 回检索"。你会看到一个"看起来会停"的循环如何变成无限转，以及迭代上限、退出条件、状态幂等这三件事为什么必须同时成立。

---

## 修订记录

- 2026-12-06 初稿（实测：追加 3 条 / 覆盖 1 条；turn 两种写法都是 3；106 个测试）
- 2026-12-06 修：节点最初自己拼历史再返回（会导致指数膨胀），改为只返回增量
