---
section: "3.7"
title: "子图拆分与 M3 端到端验收"
stage: 3
status: done
depth: L2
difficulty: 4
minutes: 110
milestone: M3
depends_on: ["3.6"]
produces:
  - "src/main/java/com/example/servicedesk/graph/M3Graph.java"
verifies: "三用例全过，且中断-恢复在需审批用例上成立"
part: null
updated: "2026-12-06"
---

# 3.7 子图拆分与 M3 端到端验收

## 0. 本节导航

**位置**：阶段三收尾。把 3.1–3.6 的能力——图、状态合并、环、检查点、审批、流式——**装进一条能验收的主线**：主图 + 子图，三个用例全过。

**本节你将获得**

1. 一个主图 + 子图的完整结构：**查资产与查权限是可复用子图**，主图只管"有没有货、批不批"。
2. M3 验收的机器判定：三用例 + 中断-恢复，**`全部通过: true`、总副作用次数恰为 1**（实测输出见 §7）。
3. 一个我当场踩的坑：**用 `step` 判断"是否停在审批点"会误判**——子图节点不写 `step`，暂停时它还是 `intake`。
4. M3 验收清单（§10），逐条对应本阶段的实测证据。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 3.6 已完成 | `mvn test` | 124 个用例全绿（含本节 4 个） |
| 3.4/3.5 的 checkpointer 与 interrupt | —— | 知道 `resume` 的用法 |

**难度** ★★★★☆　**时长** 110 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：主图变成"面条图"。**

查资产、查权限、等审批、写工单、发通知……全塞一个图里，12 个节点、6 条条件边。**想复用"查资产 + 查权限"给另一个流程？只能复制粘贴。**

**场景二：你没法证明"整条链路是对的"。**

每节都测过单个能力，但**没人跑过"从工单进来到答复出去"的三条典型路径**。上线前你只能说"各部分都测了"，不能说"这条链路对"。

**场景三：审批用例从来没被端到端验证过。**

3.5 用独立图验了审批，但那不是真实主链路。**"中断-恢复在真实用例上成不成立"是另一回事**——这节的验收就是回答它。

---

## 2. 核心概念与架构设计

### 2.1 类比：函数抽取

| 代码 | 本节 |
|---|---|
| 把重复的三行提成函数 | 把"查资产 + 查权限"提成子图 |
| 函数有自己的局部变量，但要通过参数/返回交换 | 子图有自己的节点，但与父图共享 state 字段 |
| 函数可以单独测 | 子图 `compile()` 后可单独 `invoke`（§4.3 用例 1） |
| 函数不该知道调用者的流程 | 子图不该写 `step` 这类"流程字段" |

> **这个类比在哪儿失效**：函数有明确的参数与返回值；**子图直接读写同一份 state**——没有隔离。所以"子图该写哪些键"必须约定，否则父子互相踩（§8 坑 3）。

### 2.2 结构

```mermaid
graph TD
    subgraph 主图
        S((START)) --> I[intake]
        I --> T[tools<br/>（子图）]
        T -->|found=true| A[approve ⏸]
        T -->|found=false| H[human]
        A -->|approved| ACT[act]
        A -->|rejected| F[fallback]
        ACT --> ANS[answer]
        F --> ANS
        H --> ANS
        ANS --> E((END))
    end
    subgraph 子图 tools
        T1[query_asset] --> T2[query_permission]
    end
```

**注意两处设计**：
1. 子图出口没有直接连 `approve`，而是先过一条**条件边**（没找到资产就不该进审批）；
2. 子图只写 `found`/`hasPermission`/`assetInfo` 这类**业务字段**，不写 `step`（流程字段归主图）。

### 2.3 验收标准要"机器可判"

| 用例 | 期望 |
|---|---|
| 1 资产存在 + 有权限 + 批准 | 答复含 `RST-0001`，副作用次数 `=1` |
| 2 资产存在 + 有权限 + 拒绝 | 答复含"转人工复核"，副作用次数不增 |
| 3 资产不存在 | 答复含"资产不存在"，**未进审批**（`decision` 空） |
| 附加 | 暂停时 `answer`/`decision` 均为空 → 中断-恢复成立 |

**"通过"不是人眼看，是布尔表达式**（本节 §7 的 `全部通过: true`）。

### 2.4 边界：子图不解决什么

- **状态隔离**：父子共享 state，字段命名冲突会互相覆盖（坑 3）。
- **子图内的 interrupt**：Python 版已知"子图内 interrupt 恢复后，父图会重跑前置兄弟节点"。Java 版 ⚠️ **本节未验证**，如果你要用，先写 spike。
- **复用 ≠ 解耦**：子图复用后，改子图会同时影响所有父图；要有自己的测试（§4.3 用例 1）。
- **深度嵌套**：三层以上子图，排查时你会在多个文件之间跳；建议不超过两层。

---

## 3. 环境与版本

**无新依赖**。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

**本节验证过的版本组合**：JDK 21.0.8 / LangGraph4j 1.8.7 / 124 个测试。

---

## 4. 代码实战

### 4.1 `M3Graph.java`

```java
// file: src/main/java/com/example/servicedesk/graph/M3Graph.java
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

public final class M3Graph {

    public static final String PAUSE_BEFORE = "approve";

    private M3Graph() {
    }

    /** 子图：查资产 → 查权限。独立编译、可单独测试。 */
    public static CompiledGraph<AgentState> toolsSubgraph() throws GraphStateException {
        return new StateGraph<AgentState>(AgentState::new)
                .addNode("query_asset", AsyncNodeAction.node_async(state -> {
                    String assetId = state.value("assetId", "");
                    boolean found = "NB-2041".equalsIgnoreCase(assetId);
                    return Map.of("found", found,
                            "assetInfo", found ? "NB-2041 归属 zhang.san" : "台账无此资产");
                }))
                .addNode("query_permission", AsyncNodeAction.node_async(state -> {
                    String role = state.value("role", "");
                    boolean hasPermission = "vpn-reset".equals(role);
                    return Map.of("hasPermission", hasPermission,
                            "permissionInfo", hasPermission ? "拥有 vpn-reset" : "无 vpn-reset");
                }))
                .addEdge(GraphDefinition.START, "query_asset")
                .addEdge("query_asset", "query_permission")
                .addEdge("query_permission", GraphDefinition.END)
                .compile();
    }

    public static CompiledGraph<AgentState> build(Path checkpointDir, Runnable beforeAct)
            throws GraphStateException {
        FileSystemSaver saver = new FileSystemSaver(checkpointDir,
                new ObjectStreamStateSerializer<AgentState>(AgentState::new));

        return new StateGraph<AgentState>(AgentState::new)
                .addNode("intake", AsyncNodeAction.node_async(state -> Map.of("step", "intake")))
                // 子图作为主图的一个节点
                .addNode("tools", toolsSubgraph())
                .addNode("approve", AsyncNodeAction.node_async(state -> {
                    boolean approved = state.<Boolean>value("approved").orElse(false);
                    return Map.of("step", "approve", "decision", approved ? "approved" : "rejected");
                }))
                .addNode("act", AsyncNodeAction.node_async(state -> {
                    beforeAct.run();
                    return Map.of("step", "act", "result", "已提交重置 RST-0001");
                }))
                .addNode("fallback", AsyncNodeAction.node_async(
                        state -> Map.of("step", "fallback", "result", "审批被拒，已转人工复核")))
                .addNode("human", AsyncNodeAction.node_async(
                        state -> Map.of("step", "human", "result", "资产不存在，转人工核对编号")))
                .addNode("answer", AsyncNodeAction.node_async(
                        state -> Map.of("step", "answer", "answer", "完成：" + state.value("result", ""))))
                .addEdge(GraphDefinition.START, "intake")
                .addEdge("intake", "tools")
                // 子图跑完后：没找到资产就不必审批，直接转人工
                .addConditionalEdges("tools",
                        AsyncEdgeAction.edge_async(state -> state.<Boolean>value("found").orElse(false)
                                ? "approve" : "human"),
                        Map.of("approve", "approve", "human", "human"))
                .addConditionalEdges(PAUSE_BEFORE,
                        AsyncEdgeAction.edge_async(state -> state.value("decision", "rejected")),
                        Map.of("approved", "act", "rejected", "fallback"))
                .addEdge("act", "answer")
                .addEdge("fallback", "answer")
                .addEdge("human", "answer")
                .addEdge("answer", GraphDefinition.END)
                .compile(CompileConfig.builder()
                        .checkpointSaver(saver)
                        .interruptBefore(PAUSE_BEFORE)
                        .recursionLimit(15)
                        .build());
    }

    public static RunnableConfig config(String threadId) {
        return RunnableConfig.builder().threadId(threadId).build();
    }

    public static AgentState start(CompiledGraph<AgentState> graph, String threadId,
                                   String assetId, String role) {
        return graph.invoke(Map.of("assetId", assetId, "role", role), config(threadId))
                .orElseThrow(() -> new IllegalStateException("没有产出状态"));
    }

    public static AgentState approve(CompiledGraph<AgentState> graph, String threadId, boolean approved) {
        return graph.invoke(GraphInput.resume(Map.of("approved", approved)), config(threadId))
                .orElseThrow(() -> new IllegalStateException("没有产出状态"));
    }
}
```

### 4.2 测试

`graph/M3GraphTest` 共 4 个用例：

| 用例 | 断言 |
|---|---|
| `subgraphRunsIndependently` | 子图单独 `invoke`：`found=true`、`hasPermission=true`、`assetInfo` 含归属人 |
| `approvedCaseCompletes` | 暂停时无 `answer`/`decision`；批准后答复含 `RST-0001`、副作用 `=1` |
| `rejectedCaseFallsBack` | 答复含"转人工复核"、副作用 `=0` |
| `missingAssetSkipsApproval` | 答复含"资产不存在"、`decision` 空、副作用 `=0` |

---

## 5. 逐块拆解

**① 为什么子图只写业务字段，不写 `step`**

`step` 是**流程字段**（表示"走到哪一步了"），属于主图。子图写它，会让"当前步骤"的含义随子图内部实现漂移。**这也是本节 demo 踩坑的根因（§8 坑 1）**：暂停时 `step` 还是 `intake`，因为子图没写它。

**② 为什么子图出口要过条件边，而不是直接连 `approve`**

因为"资产都不存在"时去请求审批是**荒谬的**——审批人看到"请批准重置一个不存在的资产"会直接骂人。**门禁的前提是"这件事值得批"**，所以先判断 `found`，再进审批。

**③ 为什么 `answer` 节点由三条路径共用**

`act`/`fallback`/`human` 都以"给用户一句话"结束。共用 `answer` 节点：① 保证答复格式一致（都带"完成："）；② 减少三条重复边；③ 未来加"统一落库"只需改一处。**汇聚点是图设计里最省事的优化。**

**④ 为什么验收要用"机器判定"**

因为"我看了下，都对"不可复现、不可进 CI。本节把三个用例折成布尔表达式，输出 `全部通过: true`——**这才叫验收**，否则只是演示。

**⑤ 为什么"总副作用次数恰为 1"也要断言**

因为三条用例共用同一个计数器：用例 1 执行一次、用例 2（拒绝）与用例 3（无资产）都不该执行。**如果计数器是 2，说明某条拒绝/转人工路径偷偷执行了副作用**——这是门禁失效的直接信号，比任何文案断言都硬。

**⑥ 为什么子图要单独测**

因为子图是**复用单元**：它会出现在别的父图里。只测父图，等于"只有组合场景的覆盖"；子图自己的字段契约（写哪些键）没人保证。

---

## 6. 「故意改坏它」对照实验

### 实验 A：把 `found` 判断拆掉，让子图直接连 `approve`

```java
.addEdge("tools", "approve")   // 不再判断 found
```

用例 3 会变成"资产不存在也去审批"，`answer` 里出现"已提交重置 RST-0001"——**为一个不存在的资产执行了重置**。这是最危险的回归。

### 实验 B：用 `step` 判断是否停在审批点

```java
assertThat(paused.value("step", "")).isEqualTo("tools");   // 实际是 "intake"
```

本节就是这么翻车的：子图节点不写 `step`，暂停时它仍是 `intake`。**判据应该用"业务结果是否缺失"**（`answer`/`decision` 为空），而不是流程字段。

### 实验 C：把主图的 `interruptBefore` 删掉

三用例仍然"能跑完"，但用例 1 与 2 都会直接执行 `act`（因为 `approved` 从未被设置 → 走 rejected 分支）。**看起来用例 2 还过**，用例 1 挂——**如果只测拒绝用例，你会以为门禁是好的**。

---

## 7. 验证与预期输出

```powershell
mvn -q clean compile
mvn -q dependency:build-classpath "-Dmdep.outputFile=target/cp.txt"
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.M3Demo
```

实测输出（原文，完整）：

```
=== 用例 1：资产存在 + 有权限 + 批准 ===
  暂停: 有 answer=false, 有 decision=false, found=true, hasPermission=true
  结果: 完成：已提交重置 RST-0001 | 副作用次数=1

=== 用例 2：资产存在 + 有权限 + 拒绝 → 降级 ===
  结果: 完成：审批被拒，已转人工复核 | 副作用次数=1（未增加）

=== 用例 3：资产不存在 → 不进入审批，直接转人工 ===
  结果: 完成：资产不存在，转人工核对编号
  是否走到 approve: 否

=== M3 验收判定 ===
用例1 通过: true
用例2 通过: true
用例3 通过: true
中断-恢复在需审批用例上成立: true
全部通过: true
总副作用次数: 1（应恰为 1）
```

**四个读数**

| 读数 | 含义 |
|---|---|
| 用例 1 暂停时 `answer=false, decision=false` | 中断-恢复**在真实主链路上**成立（不只是 3.5 的独立图） |
| 用例 2 `副作用次数=1（未增加）` | 拒绝路径真的没碰副作用 |
| 用例 3 `是否走到 approve: 否` | 条件边把"不值得批"的请求挡在门外 |
| `全部通过: true` | M3 验收可机判、可进 CI |

跑测试：

```
[INFO] Tests run: 4 ... M3GraphTest
[INFO] Tests run: 124, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：用流程字段判断"停在哪"（本节现场翻车）

**现象**：`assertThat(paused.value("step")).isEqualTo("tools")` 失败，实际是 `intake`。

**根因**：子图节点只写业务字段（`found`/`hasPermission`），不写 `step`；主图的 `step` 停在 `intake`。

**修法**：判断"是否暂停"用**业务结果缺失**（`answer` 空、`decision` 空），或者让主图显式维护一个 `stage` 字段并在条件边后更新。**别拿"别人可能没写"的字段当判据。**

### 坑 2：子图内的 interrupt 会重跑父图前置节点（⚠️ Python 版已知，Java 版未验证）

**现象**（Python 版实测结论）：子图内 `interrupt` 恢复后，父图会重跑前置兄弟节点。

**本节状态**：**没有验证**。所以本节的审批点放在**主图**上（`interruptBefore("approve")`），子图里不做 interrupt。如果你要这么做，先写 spike 观察 Java 版的行为。

**修法（若真需要）**：把审批提到主图层级；或让子图节点幂等，并用 state 标记"已执行"。

### 坑 3：父子图字段命名冲突

**现象**：子图写了 `status`，主图也写 `status`，最终值取决于执行顺序，偶发错乱。

**根因**：父子共享 state，没有命名空间。

**修法**：子图字段加前缀（`tools_found`）或写进嵌套对象；在子图文档里列出"我写哪些键"。

---

## 9. 自检与作业

**Q1：为什么审批点放在主图，而不是子图里？**

<details><summary>答案</summary>

两个原因：① 审批是**流程决策**（要不要继续），属于主图职责；② 子图内 interrupt 在 Java 版的行为**未验证**（Python 版有"重跑父图兄弟节点"的已知问题）。把门禁放在层级更浅的地方，问题空间更小。

</details>

**Q2：三个用例够不够？**

<details><summary>答案</summary>

够证明"链路通"，不够证明"链路对"。缺的场景至少还有：**有资产但没权限**（应走"申请权限"而不是"审批重置"）、**审批超时**、**act 崩溃后恢复**。M3 的验收标准是"三条主路径 + 中断恢复"，不是全量覆盖——那需要评测集（阶段五）。

</details>

**Q3：子图能不能直接复用 2.7 的 MCP 工具？**

<details><summary>答案</summary>

能，而且很自然：子图的节点可以就是"调 MCP 工具"的节点（`McpToolBridge` 提供本地 `ToolSpec`）。这时子图 = "一组工具调用的固定顺序"，主图 = "业务决策"。**阶段四做多 Agent 时会用到这个分层。**

</details>

**动手任务（做到这步算通过）**

加第四个用例：**有资产但没权限**（`role="readonly"`），期望"申请权限"分支：

- 新增 `request_permission` 节点，答复含"需在 IAM 申请"；
- 条件边：`hasPermission=false` → `request_permission`；
- `mvn test` 断言：该用例副作用 `=0`、`decision` 空。

**拓展挑战**

把 `toolsSubgraph` 换成"调 2.7 的 `McpToolBridge`"实现（节点内部调 MCP），跑同一组用例。然后回答：**当工具在远端时，子图该重试几次、超时多少？**（提示：1.5 的重试预算 + MCP 的 401/403 分层。）

---

## 10. 本节小结与延伸

**三行回顾**

1. **子图 = 可复用子流程**：只写业务字段、可单独测；主图负责判断与审批。**没找到资产就不进审批**这类判断必须留在主图。
2. **验收要机器可判**：三用例折成布尔表达式（`全部通过: true`）+ **副作用总次数恰为 1**，后者比文案断言更硬。
3. **判"停在哪"别用流程字段**：子图不一定写 `step`；用"业务结果缺失"判断更稳（本节现场翻车点）。

### M3 验收清单

| 目标 | 节 | 证据（本机实测） |
|---|---|---|
| 状态图替代 if | 3.1 | 三输入与 if 版逐字一致；加分支"三处新增零处修改" |
| 状态与合并规则 | 3.2 | 追加 3 条 vs 覆盖 1 条；`turn` 两种写法都是 3 |
| 循环可控 | 3.3 | 2 次命中退出；3 次收手；撞上限抛 `Maximum number of iterations (8)` |
| 断点续跑（真杀进程） | 3.4 | PID 200 `exit 3` → PID 21380 `resume` 到 `finish` |
| 人工审批门禁 | 3.5 | 批准 `actCount=1`；拒绝 `0`；重复恢复仍 `1` |
| 流式可观测 | 3.6 | 事件停于审批点；恢复为 `approve → answer → __END__` |
| **端到端 M3** | **3.7** | **三用例全过 + 中断恢复成立 + 副作用总数 1** |
| 测试规模 | — | **124 个用例全绿**；零 API key |

**M3 已知限制**：

- 子图内 interrupt 未验证（坑 2），审批放在主图。
- 三个用例是"主路径"，不是全量覆盖（缺无权限、超时、崩溃恢复）。
- 流式事件的时间戳不可作耗时（3.6）。
- LLM 仍是替身，"模型决策质量"未测。

**延伸阅读**

- LangGraph 的子图与"子图内 interrupt"的已知问题（Python 版）：<https://langchain-ai.github.io/langgraph/how-tos/subgraphs-manage-state/>
- LangGraph4j 的 `addNode(name, CompiledGraph)`：<https://github.com/langgraph4j/langgraph4j>
- 端到端验收与"可机判标准"：<https://martinfowler.com/bliki/GivenWhenThen.html>

**下一阶段预告**：阶段四（多 Agent 与记忆）先问一个冷静的问题——**"你这个需求，真的需要多 Agent 吗？"**（4.1）。多数场景一张状态图就够，拆多 Agent 的代价是调试复杂度指数上升。然后才是 A2A、两种拓扑、双层记忆与长对话压测。

---

## 修订记录

- 2026-12-06 初稿（实测：三用例全过、中断恢复成立、副作用总数 1；124 个测试）
- 2026-12-06 修：验收判据从"`step == tools`"改为"`answer`/`decision` 为空"（子图不写 `step`，原判据误判）
