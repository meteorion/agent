---
section: "3.1"
title: "从「一长串 if」到状态图：为什么需要状态机编排"
stage: 3
status: done
depth: L2
difficulty: 2
minutes: 75
milestone: M3
depends_on: ["2.7"]
produces:
  - "src/main/java/com/example/servicedesk/graph/IfFlow.java"
  - "src/main/java/com/example/servicedesk/graph/TriageGraph.java"
verifies: "能画出自己业务的一张状态图并标出所有分支"
part: null
updated: "2026-12-06"
---

# 3.1 从「一长串 if」到状态图：为什么需要状态机编排

## 0. 本节导航

**位置**：阶段三第一课。前两阶段的 Agent 是"模型自己决定下一步"（2.1 的循环）。从这节起，**流程由代码显式定义，模型只在节点内部做判断**。3.2 会细化 State，3.4 起才有 checkpointer 与人工审批。

**本节你将获得**

1. **先做过的验证**：LangGraph4j 1.8.7 在 JDK 21 上跑通了（依赖、API、`setMaxIterations` 全部实测），不是纸上选型。
2. 同一个分诊流程的两种写法对照：`IfFlow`（if-else）vs `TriageGraph`（状态图），**三个输入的路由与答复完全一致**。
3. 一张能画出来的图（Mermaid），以及"加第四个分支"时两种写法的改动面差异。
4. LangGraph4j 与 Python LangGraph 的 **API 差异表**——照着 Python 版抄，一定编译不过。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 2.7 已完成 | `mvn test` | 103 个用例全绿（含本节 3 个） |
| 能读懂枚举与函数式接口 | —— | `Function<State, CompletableFuture<Map>>` 能看懂即可 |

**难度** ★★☆☆☆　**时长** 75 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：第三次加分支时，没人敢动那段 if。**

```java
if (q.contains("步骤")) { ... }
else if (q.contains("权限")) { ... }
else if (q.contains("计费")) { ... }   // ← 今天加在这里
else { ... }
```

问题不是"写不出来"，而是**改动面不可控**：新分支必须插在正确的位置，顺序一变，前面两个分支可能被吃掉（"计费流程"同时含"流程"）。**你的业务规则被编码在 if 的先后顺序里，而顺序没有名字。**

**场景二：想知道"这个请求到底走了哪条路"，只能读代码。**

线上一个答复不对，你要判断它是走了 kb、permission 还是 human。if 版没有"路径"这个概念——只有一次函数调用。

**场景三：想中途停下来等人审批，if 版做不到。**

流程一旦进函数，就只能一路跑到底。**"在第 3 步暂停、2 小时后恢复"**这件事，需要状态能落盘、执行能断点——if 版结构上就不支持（这是 3.4/3.5 的内容，但根因在这里）。

---

## 2. 核心概念与架构设计

### 2.1 类比：地铁线路图

| 地铁 | 状态图 |
|---|---|
| 站点 | 节点（node）：一个动作 |
| 轨道 | 边（edge）：固定流向 |
| 分岔口与换乘指示 | 条件边：由一节的状态决定走哪条 |
| 线路图 | 图本身：**它就是数据结构**，不是事后画的 |

> **这个类比在哪儿失效**：地铁线路是设计出来的、不会变；你的业务图**每个季度都在加站**。所以"能改"比"能画"更重要——本节的图版之所以胜出，是因为加分支是**新增三处、零处修改**。

### 2.2 图长什么样（本节真实定义）

```mermaid
graph TD
    S((START)) --> C[classify<br/>读 question，写 route]
    C -->|route=kb| K[kb<br/>写 answer]
    C -->|route=permission| P[permission<br/>写 answer]
    C -->|route=human| H[human<br/>写 answer]
    K --> E((END))
    P --> E
    H --> E
```

**这张图不是画出来的，是 `build()` 里的 addNode/addEdge/addConditionalEdges 直接定义的**——节点名、边、映射表就是数据。

### 2.3 两种写法的结构差异

| 维度 | if 版 | 图版 |
|---|---|---|
| 分支位置 | 散在 `run()` 中间，顺序即优先级 | `addConditionalEdges` 一张映射表 |
| 加分支 | 插入 else-if（改动原有逻辑） | addNode + addEdge + 映射表一行（**纯新增**） |
| 状态 | 局部变量，函数退出即消失 | `AgentState`（Map），节点间显式传递 |
| 可观测 | 只能看最终结果 | 每个节点的输入输出都可截获（3.6） |
| 可中断 | 不支持 | 结构上支持（3.4/3.5） |

### 2.4 边界：什么时候别上状态图

- **两三步、无分支**的流程，if 更直接。图有固定成本（定义、编译、状态传递）。
- **完全由模型决定下一步**（ReAct 循环）时，2.1 的 `ToolCallingClient` 更合适；硬套图反而把模型的能力框死。
- **极低延迟**的热路径：图每步都有状态合并开销；纯函数调用更快。

---

## 3. 环境与版本

本节引入阶段三的核心依赖，**先验证再写文章**。

### 3.1 依赖

```xml
<!-- pom.xml -->
<properties>
  <langgraph4j.version>1.8.7</langgraph4j.version>
</properties>

<dependency>
  <groupId>org.bsc.langgraph4j</groupId>
  <artifactId>langgraph4j-core</artifactId>
  <version>${langgraph4j.version}</version>
</dependency>
```

**它不在 Spring Boot BOM 里**，`<version>` 必须自己写（1.3b 的老规矩）。

### 3.2 验证记录（本机实测）

| 项 | 结果 |
|---|---|
| 依赖解析 | 成功（`langgraph4j-core-1.8.7.jar` 已在本地仓库） |
| 最小图 | `StateGraph<AgentState>` + 2 节点 + 3 边，`compile().invoke(Map)` 返回 `Optional<State>`，state 为 `{answer=done:asset, question=hello, route=asset}` |
| 迭代上限 | `CompiledGraph.setMaxIterations(int)` 存在；另有 `CompileConfig.builder().recursionLimit(...)` |
| 同步节点 | 必须用 `AsyncNodeAction.node_async(...)` 包装，否则 `addNode` 重载有歧义（编译期直接报错） |
| SLF4J | 独立运行时会提示 "No SLF4J providers"（NOP 日志）；本项目有 logback，无此问题 |

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

---

## 4. 代码实战

### 4.1 `IfFlow.java`（对照组）

```java
// file: src/main/java/com/example/servicedesk/graph/IfFlow.java
package com.example.servicedesk.graph;

public final class IfFlow {

    public record Decision(String route, String answer) {
    }

    public Decision run(String question) {
        String q = question == null ? "" : question.toLowerCase();

        if (q.contains("怎么") || q.contains("步骤") || q.contains("流程")) {
            return new Decision("kb", "知识库答复：重置 VPN 密码分三步，第一步登录门户…");
        } else if (q.contains("权限") || q.contains("角色")) {
            return new Decision("permission", "权限答复：zhang.san 拥有 vpn-reset，可直接执行。");
        } else {
            return new Decision("human", "转人工：该问题不在知识库与权限系统的覆盖范围内。");
        }
    }
}
```

### 4.2 `TriageGraph.java`

```java
// file: src/main/java/com/example/servicedesk/graph/TriageGraph.java
package com.example.servicedesk.graph;

import java.util.Map;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphDefinition;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.action.AsyncEdgeAction;
import org.bsc.langgraph4j.action.AsyncNodeAction;
import org.bsc.langgraph4j.state.AgentState;

public final class TriageGraph {

    private final CompiledGraph<AgentState> compiled;

    public TriageGraph() {
        try {
            compiled = build().compile();
        } catch (GraphStateException e) {
            // 图定义错误（缺节点、缺边）应该在启动时就炸，而不是等到第一次请求
            throw new IllegalStateException("状态图编译失败: " + e.getMessage(), e);
        }
        compiled.setMaxIterations(10);
    }

    private static StateGraph<AgentState> build() throws GraphStateException {
        return new StateGraph<AgentState>(AgentState::new)
                .addNode("classify", AsyncNodeAction.node_async(
                        state -> Map.of("route", classify(state.value("question", "")))))
                .addNode("kb", AsyncNodeAction.node_async(
                        state -> Map.of("answer", "知识库答复：重置 VPN 密码分三步，第一步登录门户…")))
                .addNode("permission", AsyncNodeAction.node_async(
                        state -> Map.of("answer", "权限答复：zhang.san 拥有 vpn-reset，可直接执行。")))
                .addNode("human", AsyncNodeAction.node_async(
                        state -> Map.of("answer", "转人工：该问题不在知识库与权限系统的覆盖范围内。")))
                .addEdge(GraphDefinition.START, "classify")
                // 分支只有这一处：classify 的返回值 → 节点名
                .addConditionalEdges("classify", AsyncEdgeAction.edge_async(
                                state -> state.value("route", "human")),
                        Map.of("kb", "kb", "permission", "permission", "human", "human"))
                .addEdge("kb", GraphDefinition.END)
                .addEdge("permission", GraphDefinition.END)
                .addEdge("human", GraphDefinition.END);
    }

    /** 与 IfFlow 完全相同的输入输出契约，便于对照。 */
    public IfFlow.Decision run(String question) {
        AgentState state = compiled.invoke(Map.of("question", question == null ? "" : question))
                .orElseThrow(() -> new IllegalStateException("图没有产出最终状态"));
        return new IfFlow.Decision(state.value("route", ""), state.value("answer", ""));
    }

    /** 分诊规则：抽成静态方法，节点里只做"读状态、算、写状态"。 */
    static String classify(String question) {
        String q = question == null ? "" : question.toLowerCase();
        if (q.contains("怎么") || q.contains("步骤") || q.contains("流程")) {
            return "kb";
        }
        if (q.contains("权限") || q.contains("角色")) {
            return "permission";
        }
        return "human";
    }
}
```

### 4.3 测试

`graph/TriageGraphTest` 共 3 个用例：

| 用例 | 断言 |
|---|---|
| `graphMatchesIfFlow` | 三个问题的路由与答复**逐字一致** |
| `classifyIsPure` | 分诊规则可脱离图单测 |
| `nullQuestionFallsBackToHuman` | 空/null 输入不炸，走 human |

---

## 5. 逐块拆解

**① 为什么 `classify` 要抽成静态方法**

因为**它是业务规则**，不是"图的细节"。抽出来后：能单测（不用起图）、能被别的节点复用、改规则时只改一处。节点里只留"读状态 → 调规则 → 写状态"。

**② 为什么 `compile()` 的错误要包成 `IllegalStateException`**

`GraphStateException` 是受检异常，会污染每个调用方。但**图定义错误属于启动期配置错误**，不该让业务代码处理——包成非受检、在构造器里炸掉，比让第一次请求报错要早得多（1.5 的"异常分层"思路：这类错重试无用）。

**③ 为什么节点返回 `Map.of(...)` 而不是改 state**

`AsyncNodeAction` 的契约是"返回**要合并进状态的增量**"，不是"就地修改状态"。这一点和 Python 版一致：节点是纯函数，状态合并由框架做（3.2 会讲合并规则，也就是 reducer）。

**④ `setMaxIterations(10)` 是干什么的**

它是**循环的刹车**：带条件边的图可能绕圈，超过步数就抛异常。默认值不一定是 10（`CompileConfig.recursionLimit` 可配），**显式设置是纪律**——否则线上"少一次判断"就变成无限循环 + 无限账单。

**⑤ LangGraph4j 与 Python LangGraph 的差异（照抄必错）**

| 概念 | Python 版 | LangGraph4j（Java） |
|---|---|---|
| 建图 | `StateGraph(State)` | `new StateGraph<AgentState>(AgentState::new)` |
| 加节点 | `g.add_node("x", fn)` | `g.addNode("x", AsyncNodeAction.node_async(fn))`（**必须包一层**） |
| 条件边 | `g.add_conditional_edges(...)` | `g.addConditionalEdges(src, AsyncEdgeAction.edge_async(fn), Map<值,节点>)`（**多一个映射表**） |
| 起点/终点 | `"__start__"` / `"__end__"` | 常量 `GraphDefinition.START` / `END` |
| 执行 | `graph.invoke(state)` | `graph.compile().invoke(Map)` → **`Optional<State>`** |
| 迭代上限 | `recursion_limit` | `setMaxIterations(int)` / `CompileConfig.recursionLimit` |

**⑥ 为什么本节还没用 checkpointer**

因为 3.1 只证明"结构更好"，不证明"能暂停"。checkpointer 是 3.4 的主题——**先把图跑通，再谈持久化**，顺序反了会一次引入太多变量。

---

## 6. 「故意改坏它」对照实验

### 实验 A：给图加第四个分支（对比改动面）

```java
.addNode("billing", AsyncNodeAction.node_async(
        state -> Map.of("answer", "计费答复：账单争议请提交工单 BILL-01。")))
.addEdge("billing", GraphDefinition.END)
// 映射表加一项：
Map.of("kb", "kb", "permission", "permission", "human", "human", "billing", "billing")
```

**三处新增、零处修改**。同样的需求在 if 版里是"在 run() 中间插一个 else if"——如果你插在"流程"判断之后，"计费流程"就会被 kb 分支吃掉。

### 实验 B：把映射表写漏一项

```java
Map.of("kb", "kb", "permission", "permission")   // 少了 human
```

分诊到 human 时，框架找不到对应节点，**执行期抛错**（不是静默走默认分支）。这比 if 版的"漏一个 else 就掉进最后一个分支"安全——**缺映射会炸，缺 else 会静默错**。

### 实验 C：把 `setMaxIterations` 设成 1

三个分支的图都能过（因为没有循环）。但一旦你在 3.3 加了"信息不足→回检索"的环，`1` 就会立刻报错。**这个参数在无环图上是摆设，在有环图上是命门。**

---

## 7. 验证与预期输出

```powershell
mvn -q clean compile
mvn -q dependency:build-classpath "-Dmdep.outputFile=target/cp.txt"
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.GraphIntroDemo
```

实测输出（原文，完整）：

```
问题                                 if 版路由       图版路由         一致
VPN 密码忘了，重置步骤是什么                   kb           kb           ✓
zhang.san 有 vpn-reset 权限吗          permission   permission   ✓
公司年会在哪办                            human        human        ✓

=== 图的形状（节点与边就是数据结构，不是画出来的）===
START → classify ─┬─(kb)────────▶ kb ─────────▶ END
                  ├─(permission)─▶ permission ─▶ END
                  └─(human)──────▶ human ──────▶ END

=== 加第四个分支时，两种写法的改动面 ===
if 版：在 run() 中间插一个 else if —— 要重读上下文，还有改坏上面分支的风险
图版：addNode("billing") + addEdge + 映射表加一行 —— 三处新增，零处修改
```

**三个读数**

| 读数 | 含义 |
|---|---|
| 三行全 `✓` | 图版没改行为，只是换了结构——这才叫重构 |
| 图能被打印出来 | 节点与边是数据；if 版没有对应的"形状" |
| "零处修改" | 加分支的代价从"改中间"降到"加三段" |

跑测试：

```
[INFO] Tests run: 3 ... TriageGraphTest
[INFO] Tests run: 103, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：照 Python 版抄 LangGraph4j，编译一片红

**现象**：`addNode("x", state -> Map.of(...))` 报"引用不明确"；`addEdge("__start__", ...)` 运行期报"节点不存在"。

**根因**：Java 版 API 与 Python 版**不同名、不同形状**（见 §5⑤）：节点要 `node_async` 包装、起点是常量不是字符串、`invoke` 返回 `Optional`。

**修法**：先写一个 20 行 spike 跑通最小图（本节就是这么做的），再写业务；**别拿 Python 记忆当文档**。

### 坑 2：把业务状态放在节点外（静态字段/单例）

**现象**：并发请求互相污染，A 的答复混进了 B 的问题。

**根因**：图本身是无状态的（`invoke` 每次传新 Map），但有人在节点里读写静态字段或单例缓存。

**修法**：**所有跨节点数据都必须走 state**。节点只读 state、只返回增量。这条在 3.2 会展开成"什么才是真状态"。

### 坑 3：不设迭代上限

**现象**：加了条件边之后，某个输入让图自己绕圈，进程卡死、token 一直烧。

**根因**：条件边返回了一个总能回到上一节点的值，而没有人设上限。

**修法**：`setMaxIterations(...)` 或 `CompileConfig.recursionLimit(...)`，并在测试里**故意构造一个绕圈输入**，断言它会抛错（3.3 会做）。

---

## 9. 自检与作业

**Q1：状态图比 if 强，为什么 2.1 的 ReAct 循环不用图写？**

<details><summary>答案</summary>

因为两者的"决策者"不同：ReAct 的下一步由**模型**决定（它可能选任何工具、任意次），写成图等于把可能性枚举死；而本节的分诊流程是**代码定的规则**，模型只在节点内部做局部判断。**决策权在谁手里，决定了用循环还是用图。**

</details>

**Q2：`addConditionalEdges` 的映射表为什么必须显式给？**

<details><summary>答案</summary>

因为框架需要在**编译期**知道图的所有可能去向（才能校验节点存在、才能画图、才能算可达性）。Python 版用返回值直接当节点名，Java 版要显式映射——好处是"允许返回值与节点名不同"（例如路由名 `billing` 映射到节点 `billing_agent`），也让静态检查更严格。

</details>

**Q3：本节为什么先做 spike 再写章节？**

<details><summary>答案</summary>

因为 LangGraph4j 是**社区项目**，API 与官方 Python 版不同、且版本演进快。规划阶段只做过依赖解析（能下载），没证明"能跑"。spike 用 20 行验证了建图、执行、迭代上限三件事，**把整章的技术风险前置暴露**——如果失败，3.1 会改成"自研状态机"，而不是写完七节才发现跑不通。

</details>

**动手任务（做到这步算通过）**

画出**你自己的业务**一张状态图（Mermaid），要求：

- 至少 3 个节点、2 个分支；
- 标出每个分支的**判断依据**（谁写入、写什么值）；
- 用 `TriageGraph` 的写法把它实现出来，并写一个测试断言两条路径都能到达。

通过标准：`mvn test` 里新增的测试能分别走到两个分支末节点（用 `state.value("...")` 断言）。

**拓展挑战**

给 `TriageGraph` 加第四个节点 `billing`，并让 `classify` 能识别"账单/计费"。然后回答：**如果两个分支的关键词有重叠（"计费流程"同时匹配 kb 与 billing），你该在哪一层解决优先级？**（提示：写在 `classify` 里 vs 写在图的边上——哪种更可测？）

---

## 10. 本节小结与延伸

**三行回顾**

1. **状态图不改行为，改的是可读性与可改性**：三个输入的路由与答复与 if 版逐字一致；加分支从"改中间"变成"加三段"。
2. **LangGraph4j 与 Python 版 API 不同名**：节点要 `node_async` 包装、起点用常量、`invoke` 返回 `Optional`；照抄必错（§5⑤ 有对照表）。
3. **迭代上限是纪律**：`setMaxIterations` / `recursionLimit` 显式设置，否则条件边一写错就是无限循环。

**延伸阅读**

- LangGraph4j 项目与示例：<https://github.com/langgraph4j/langgraph4j>
- LangGraph 概念（State / Node / Edge / Reducer，Python 版，用于对照理解）：<https://langchain-ai.github.io/langgraph/concepts/low_level/>
- Mermaid 流程图语法（本节的图就是这么写的）：<https://mermaid.js.org/syntax/flowchart.html>

**下一节预告**：3.2 回答一个更基础的问题——**"什么才是真状态"**。你会看到 `messages` 为什么必须用"追加合并"而不是覆盖，以及把 reducer 写错之后，消息是怎么一条条消失的。

---

## 修订记录

- 2026-12-06 初稿（spike 验证 1.8.7 可用；if 版与图版三输入一致；103 个测试）
