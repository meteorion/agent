---
section: "4.3"
title: "Supervisor 与 Handoff：两种多 Agent 拓扑"
stage: 4
status: done
depth: L2
difficulty: 4
minutes: 100
milestone: M4
depends_on: ["4.2"]
produces:
  - "src/main/java/com/example/servicedesk/graph/SupervisorGraph.java"
  - "src/main/java/com/example/servicedesk/graph/HandoffGraph.java"
verifies: "同一需求给出两种拓扑代码并说出取舍"
part: null
updated: "2026-12-06"
---

# 4.3 Supervisor 与 Handoff：两种多 Agent 拓扑

## 0. 本节导航

**位置**：4.2 解决了"跨进程怎么调"，本节解决"**谁负责对话**"。同一批问题，两种拓扑，代码差异只有"谁能写 `answer`"。

**本节你将获得**

1. 两套可运行拓扑：**Supervisor**（主管分派 + 汇总）与 **Handoff**（移交会话，工人直接答复），同一组问题、同一组路由（实测输出见 §7）。
2. 一条判据：**看"谁能写 `answer`"**——这一个问题就能区分两种拓扑，比任何架构图都快。
3. 一个结构差异的后果：Supervisor 多一次往返但能统一口径、能驳回；Handoff 少一次往返但主管无法再纠正措辞。
4. 三个混用陷阱（§8），包括"移交之后主管还在轮询"这种真实故障。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 4.2 已完成 | `mvn test` | 136 个用例全绿（含本节 4 个） |
| 条件边怎么用 | 3.3 | —— |

**难度** ★★★★☆　**时长** 100 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：一个 Agent 里塞三个领域。**

账单、权限、资产三类问题共用一个 prompt、一份工具清单。结果：回答权限问题时，模型开始解释账单流程；工具描述互相干扰（2.2 的"N×M"在单 Agent 内部的版本）。

**场景二：主管和工人职责混着写。**

`answer` 有时由主管写、有时由工人写。上线后你发现：同一种问题，两种措辞；客服培训时说不清"到底该怎么说"。

**场景三：移交之后没人负责。**

用户被告知"已转权限专员"，但权限专员的答复要经过主管汇总——**用户等了两个环节**，而主管其实什么也没做。**拓扑决定了用户的等待路径。**

---

## 2. 核心概念与架构设计

### 2.1 类比：项目制 vs 转岗

| | 项目制（Supervisor） | 转岗（Handoff） |
|---|---|---|
| 谁对客户负责 | **项目经理** | **新岗位的同事** |
| 上下文 | 留在项目经理手里，分派时摘要 | **整体移交**（含历史） |
| 交付 | 汇总后统一交付 | 直接交付 |
| 能否驳回 | 能（项目经理审） | 不能（已转走） |
| 多一次往返 | 是 | 否 |

> **这个类比在哪儿失效**：项目制里项目经理会主动催进度；**Supervisor 图里主管不会"催"**——它只在下一次被调用时才看结果。要"催"得靠流式（3.6）或超时重试（1.5）。

### 2.2 两张图

**Supervisor**（主管写答复）：

```mermaid
graph TD
    S((START)) --> SUP[supervisor<br/>写 route + notes]
    SUP -->|billing| B[billing<br/>写 workerResult]
    SUP -->|tech| T[tech<br/>写 workerResult]
    SUP -->|human| H[human<br/>写 workerResult]
    B --> AGG[aggregate<br/>写 answer]
    T --> AGG
    H --> AGG
    AGG --> E((END))
```

**Handoff**（工人写答复）：

```mermaid
graph TD
    S((START)) --> TR[triage<br/>写 activeAgent + history]
    TR -->|billing| B[billing<br/>写 answer]
    TR -->|tech| T[tech<br/>写 answer]
    TR -->|human| H[human<br/>写 answer]
    B --> E((END))
    T --> E
    H --> E
```

**唯一的结构差异**：`aggregate` 节点存在与否；也就决定了 **`answer` 由谁写**。

### 2.3 对照表

| 维度 | Supervisor | Handoff |
|---|---|---|
| 上下文归属 | 主管 | 被移交的工人 |
| 写 `answer` 的人 | **主管** | **工人** |
| 往返次数 | 多一轮（分派 → 汇总） | 少一轮 |
| 口径统一 | 容易（一处生成） | 难（每个工人各自措辞） |
| 驳回/重做 | 能（主管可打回） | 不能（已交接） |
| 失败回哪 | 回主管，可换人重试 | 回用户，需人工兜底 |
| 适合 | 强合规、需统一口径、要质检 | 专家域、低延迟、责任明确 |

### 2.4 边界：两种拓扑都不解决什么

- **路由错误**：工人选错了，两种拓扑都救不了（这是 4.1 的判据 + 5.3 的评测问题）。
- **上下文膨胀**：无论谁持有，历史都会越来越长（4.4 的主题）。
- **跨进程**：本节两种都在单进程内；真跨进程是 4.2 的 A2A。
- **多轮**：本节一问一答；多轮要 `contextId` 与记忆（4.4/4.5）。

---

## 3. 环境与版本

**无新依赖**。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

**本节验证过的版本组合**：JDK 21.0.8 / LangGraph4j 1.8.7 / 136 个测试。

---

## 4. 代码实战

### 4.1 `SupervisorGraph.java`

```java
// file: src/main/java/com/example/servicedesk/graph/SupervisorGraph.java（核心）
.addNode("supervisor", AsyncNodeAction.node_async(state -> {
    String q = state.value("question", "");
    String route = q.contains("账单") ? "billing" : q.contains("权限") ? "tech" : "human";
    return Map.of("route", route, "supervisorNotes", "主管已分派给 " + route);
}))
.addNode("billing", AsyncNodeAction.node_async(
        state -> Map.of("workerResult", "账单问题：已核对，需在 BILL-01 提交争议")))
.addNode("tech", AsyncNodeAction.node_async(
        state -> Map.of("workerResult", "权限问题：zhang.san 拥有 vpn-reset")))
.addNode("human", AsyncNodeAction.node_async(
        state -> Map.of("workerResult", "无法分派：需要人工介入")))
// 主管汇总：只有这里能写 answer
.addNode("aggregate", AsyncNodeAction.node_async(state ->
        Map.of("answer", "【主管汇总】" + state.value("workerResult", "")
                + "（分派依据：" + state.value("supervisorNotes", "") + "）")))
.addEdge(GraphDefinition.START, "supervisor")
.addConditionalEdges("supervisor",
        AsyncEdgeAction.edge_async(state -> state.value("route", "human")),
        Map.of("billing", "billing", "tech", "tech", "human", "human"))
.addEdge("billing", "aggregate")
.addEdge("tech", "aggregate")
.addEdge("human", "aggregate")
.addEdge("aggregate", GraphDefinition.END)
```

### 4.2 `HandoffGraph.java`

```java
// file: src/main/java/com/example/servicedesk/graph/HandoffGraph.java（核心）
.addNode("triage", AsyncNodeAction.node_async(state -> {
    String q = state.value("question", "");
    String target = q.contains("账单") ? "billing" : q.contains("权限") ? "tech" : "human";
    // 移交时把"已归属谁"写进状态：后续任何人（包括用户）都能看到当前负责人
    return Map.of("activeAgent", target, "handoffAt", "triage",
            "history", java.util.List.of("user: " + q));
}))
// 工人直接写 answer（不经主管）
.addNode("billing", AsyncNodeAction.node_async(state ->
        Map.of("answer", "【账单专员】已受理：请在 BILL-01 提交争议，我直接跟进。",
                "activeAgent", "billing")))
.addNode("tech", AsyncNodeAction.node_async(state ->
        Map.of("answer", "【权限专员】已受理：zhang.san 拥有 vpn-reset，可直接重置。",
                "activeAgent", "tech")))
.addNode("human", AsyncNodeAction.node_async(state ->
        Map.of("answer", "【服务台】这个问题不在我的范围，已转人工。",
                "activeAgent", "human")))
.addEdge(GraphDefinition.START, "triage")
.addConditionalEdges("triage",
        AsyncEdgeAction.edge_async(state -> state.value("activeAgent", "human")),
        Map.of("billing", "billing", "tech", "tech", "human", "human"))
.addEdge("billing", GraphDefinition.END)
.addEdge("tech", GraphDefinition.END)
.addEdge("human", GraphDefinition.END)
```

### 4.3 测试

`graph/TopologyTest` 共 4 个用例：Supervisor 汇总、Handoff 工人答复、**两拓扑路由一致**、未知问题都兜底到人工。

---

## 5. 逐块拆解

**① 为什么"谁能写 `answer`"是判定拓扑的唯一问题**

因为拓扑的差别最终体现在**责任归属**上。回答"谁写 answer"，就同时回答了：谁对用户负责、谁的口径算数、出问题找谁。**架构图会骗人，`state.put("answer", ...)` 不会。**

**② 为什么 Supervisor 要拆出 `aggregate` 节点，而不是在 `supervisor` 里汇总**

因为 `supervisor` 在分派**之前**执行，那时还没有 `workerResult`。汇总必须在工人跑完之后——**图的边决定了"什么时候能读什么"**。拆开还能让"驳回重做"有地方插（工人 → supervisor 的环）。

**③ 为什么 Handoff 要把 `activeAgent` 写进 state**

因为移交之后，**用户和后续系统都要知道"现在归谁"**。没有这个字段，前端无法显示"正在由权限专员处理"，审计也说不清"谁答复的"。

**④ 为什么两套路由规则要看起来一样**

因为它们是**同一个业务决策**。本节故意写两份相似代码，是为了让你看到"重复"——生产里应该抽成共享的 `classify(question)`（3.1 的 `TriageGraph.classify` 就是雏形）。**两套关键词表是技术债，不是设计。**

**⑤ 为什么 Handoff 少一次往返却不一定更快**

因为工人要**独自**完成"理解 + 回答"，没有主管的摘要辅助。Supervisor 多一次往返，但每次调用上下文更小（主管只传摘要）。**往返次数 ≠ 延迟，要看各自处理多少。**

**⑥ 为什么 Supervisor 容易统一口径**

因为 `answer` 只有一处生成（`aggregate`）。想改文案、加免责声明、加引用格式，改一个节点即可。Handoff 里每个工人都要改——**这就是"合规团队偏爱 Supervisor"的技术原因**。

---

## 6. 「故意改坏它」对照实验

### 实验 A：让 Handoff 的工人也写 `workerResult`，再加一个 `aggregate`

改完你会发现它**变成了 Supervisor**（多一次往返、主管写 answer）。**拓扑不是命名，是边的形状。**

### 实验 B：Supervisor 里让工人直接写 `answer`

`aggregate` 会覆盖它（后写者赢），于是工人的措辞被静默丢弃。**两个节点写同一字段，是"责任不清"的代码形态**。

### 实验 C：两套路由规则改成不同关键词

比如 Handoff 里把"权限"改成"角色"。用户同一句话，两种拓扑给出不同路由——**A/B 实验时会得到互相矛盾的结论**。抽共享 classifier 是唯一解。

---

## 7. 验证与预期输出

```powershell
mvn -q clean compile
mvn -q dependency:build-classpath "-Dmdep.outputFile=target/cp.txt"
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.TopologyDemo
```

实测输出（原文，完整）：

```
=== 拓扑 A：Supervisor（主管持有上下文并汇总）===
  Q: 账单争议怎么提交                   route=billing answer=【主管汇总】账单问题：已核对，需在 BILL-01 提交争议（分派依据：主管已分派给 billing）
  Q: zhang.san 有 vpn-reset 权限吗  route=tech    answer=【主管汇总】权限问题：zhang.san 拥有 vpn-reset（分派依据：主管已分派给 tech）
  Q: 会议室在哪                      route=human   answer=【主管汇总】无法分派：需要人工介入（分派依据：主管已分派给 human）

=== 拓扑 B：Handoff（上下文移交，工人直接答复）===
  Q: 账单争议怎么提交                   active=billing answer=【账单专员】已受理：请在 BILL-01 提交争议，我直接跟进。
  Q: zhang.san 有 vpn-reset 权限吗  active=tech    answer=【权限专员】已受理：zhang.san 拥有 vpn-reset，可直接重置。
  Q: 会议室在哪                      active=human   answer=【服务台】这个问题不在我的范围，已转人工。

=== 对照 ===
Supervisor: 主管写 answer，工人只写 workerResult；多一次汇总往返
Handoff   : 工人写 answer，主管退出；少一次往返，但主管无法再纠正措辞
```

**三个读数**

| 读数 | 含义 |
|---|---|
| 三行 route 相同 | 路由是**业务决策**，与拓扑无关 |
| `【主管汇总】` vs `【账单专员】` | 责任归属不同，**用户看到的角色不同** |
| Handoff 的 `activeAgent` 被工人改写 | 移交后负责人变化**可观测**（不是隐藏状态） |

跑测试：

```
[INFO] Tests run: 4 ... TopologyTest
[INFO] Tests run: 136, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：一个流程里既分派又移交

**现象**：主管分派给工人，工人又"移交"给另一个工人，最后谁写的 answer 说不清。

**根因**：两种拓扑混用，责任链断裂。

**修法**：**一次会话只允许一种拓扑**。要组合，就在上层再套一层（比如 Supervisor 的某个工人内部是一个 Handoff 子图），并明确"子图出口把答复交给谁"。

### 坑 2：移交之后主管还在轮询

**现象**：Handoff 之后，主管（上游系统）继续调"主管进度"接口，永远拿不到进展——因为上下文已经交给工人了。

**根因**：上游不知道"移交"这个事件。

**修法**：把 `activeAgent` / `handoffAt` 作为**对外可观测状态**返回；上游据此切换轮询对象（4.2 的 task 状态机同理）。

### 坑 3：路由规则重复实现，两边漂移

**现象**：同样一句话，线上 A 路走账单、B 路走权限。

**根因**：两份关键词表（本节的两份代码就是反例）。

**修法**：抽 `Classifier` 组件（纯函数 + 单测），两种拓扑共用。**路由是业务规则，不该有副本。**

### 坑 4：Handoff 的工人没有拿到上下文

**现象**：工人回答"请提供更多信息"，而用户上一轮已经说过。

**根因**：移交时只传了 `question`，没传 `history`。

**修法**：移交必须带**完整可用的上下文**（至少最近 N 轮 + 摘要），否则等于让用户重说一遍——这就是 4.4 短期记忆要解决的问题。

---

## 9. 自检与作业

**Q1：为什么 Supervisor 更适合强合规场景？**

<details><summary>答案</summary>

因为答复只有一处生成（`aggregate`），**能统一加免责声明、引用格式、敏感词过滤**。Handoff 里每个工人各自生成，你要改 N 处，且容易漏。合规检查（5.6 的护栏）通常也挂在这一层。

</details>

**Q2：Handoff 之后，用户问"刚才那个人说的 BILL-01 是什么"，谁来答？**

<details><summary>答案</summary>

被移交的工人——因为上下文在它那里（`history` 必须带过去）。如果移交时丢了历史，用户只能重问。**"移交接上下文"不是可选项，是正确性要求。**

</details>

**Q3：能不能让 Supervisor 只做路由、不写 answer（纯分发）？**

<details><summary>答案</summary>

那就退化成 Handoff 了。Supervisor 的价值就在"汇总"这一步；去掉它，你只是多了一次无意义的往返。**要么汇总，要么移交，不要"只分派不负责"。**

</details>

**动手任务（做到这步算通过）**

把两套路由抽成共享的 `Classifier`：

- 新增 `graph/Classifier.java`（纯函数 `classify(String) -> route`）；
- 两个拓扑都调它；
- `mvn test` 断言：同一问题在两种拓扑下路由一致（`routesAreConsistent` 已覆盖，但断言要改成"调同一个类"）；
- 在笔记里写：**如果两份规则必须不同（业务真的不同），该怎么命名才不会混淆？**（提示：`billingRoute` vs `expertiseRoute`，别都叫 `route`。）

**拓展挑战**

实现"Supervisor 驳回重做"：工人结果不满足条件（比如缺 `BILL-01`）时，回到 `supervisor` 并带上"驳回原因"，最多重试 2 次。

然后回答：**驳回重试和 3.3 的循环有什么本质区别？**（提示：3.3 是**同一条链路**重试，驳回是**换一个工人/换一个策略**重试。）

---

## 10. 本节小结与延伸

**三行回顾**

1. **两种拓扑的唯一结构差异是"谁写 `answer`"**：Supervisor 由主管写（能统一口径、能驳回、多一次往返），Handoff 由工人写（低延迟、责任明确、不能驳回）。
2. **路由与拓扑无关**：同一句话在两种拓扑下必须走同一个工人；路由规则要抽共享组件，不能有副本。
3. **移交必须带上下文**：`activeAgent` + `history` 写进 state，否则用户要重说一遍（4.4 的主题）。

**延伸阅读**

- Supervisor / Worker 模式（多 Agent 编排的经典讨论）：<https://langchain-ai.github.io/langgraph/concepts/multi_agent/>
- Handoff 与上下文移交：<https://a2a-protocol.org/latest/topics/agent-discovery/>
- LangGraph4j 的条件边与子图：<https://github.com/langgraph4j/langgraph4j>

**下一节预告**：4.4 解决本节的遗留问题——**上下文越来越长**。你会看到 30 轮对话如何把窗口塞满，以及"滑窗 / 摘要 / 分层"三种压缩策略各自丢什么。

---

## 修订记录

- 2026-12-06 初稿（实测两拓扑三问题路由一致、答复前缀不同；136 个测试）
