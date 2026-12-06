---
section: "3.4"
title: "用 Checkpointer 实现「杀进程后断点续跑」"
stage: 3
status: done
depth: L2
difficulty: 4
minutes: 100
milestone: M3
depends_on: ["3.3"]
produces:
  - "src/main/java/com/example/servicedesk/graph/CheckpointedGraph.java"
verifies: "杀进程重启能从 3.3 中途节点继续且结果一致"
part: null
updated: "2026-12-06"
---

# 3.4 用 Checkpointer 实现「杀进程后断点续跑」

## 0. 本节导航

**位置**：3.3 的环让流程能"回头看"，本节让流程能"停下来再接着走"。这是 M3 里第一次真正用上磁盘：**检查点写文件，进程死了也能恢复**。3.5 的人工审批也靠它。

**本节你将获得**

1. **真实的两进程验证**：进程 A 在 `act` 之前 `System.exit(3)` 硬退出，进程 B 用同一 `threadId` 恢复并跑到 `finish`（两个 PID、两次 `java` 调用，输出见 §7）。
2. 三个 API 的用法：`FileSystemSaver`（落盘）、`RunnableConfig.threadId`（会话主键）、`GraphInput.resume()`（不给新输入的续跑）。
3. 一条硬约束：**state 里的对象必须可序列化**——否则写盘那一步就炸。
4. 为什么"恢复"会**重跑**未完成的节点，以及副作用为什么必须幂等。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 3.3 已完成 | `mvn test` | 113 个用例全绿（含本节 3 个） |
| 知道 state 里放了什么 | 3.2 | —— |

**难度** ★★★★☆　**时长** 100 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：发布时进程被滚掉了。**

用户正在等一个工单处理结果（已查完资产、已核对权限），此刻 K8s 滚动发布。进程没了，请求失败。用户重试 → **前三步全部重跑**（又一次模型调用、又一次检索）。如果这三步里有写操作，还会**重复写**。

**场景二：超时了，但你其实已经做完一半。**

网关 60 秒超时，客户端断开；你的图跑到第 4 个节点。**没有检查点，这 4 个节点的成果全丢**——用户刷新后从零开始。

**场景三：你想"停在某一步等人审批"，但发现无处保存。**

这是 3.5 的需求，但根因在这里：**没有落盘的状态，就谈不上暂停**。

---

## 2. 核心概念与架构设计

### 2.1 类比：游戏存档

| 存档 | 检查点 |
|---|---|
| 每过一关自动存 | 每个节点执行完写一次 |
| 存的是"当前关卡的进度"，不是"按键记录" | 存的是 state 快照，不是执行日志 |
| 读档从关卡开头继续 | resume 从**下一个节点**继续（当前节点会重跑） |
| 存档文件按"存档位"分 | 按 `threadId` 分 |

> **这个类比在哪儿失效**：游戏读档不会让"已经打倒的 BOSS"掉两次血；**你的副作用会**。所以"从哪继续"和"哪一步会重跑"必须想清楚（§5④）。

### 2.2 时序

```
进程 A：start(t-1)
  START → plan ──[检查点写入磁盘]──→ act ──✗ exit(3) 进程死
                                          │
                                     （act 的检查点不存在）

进程 B：resume(t-1)  同一 threadId、同一目录
  ── 读最后一个检查点（plan 完成） ──▶ 从 act 重新执行
  act → finish ──[检查点]──▶ END
```

**注意**：恢复点是"最后一个**成功完成**的节点"，所以 `act` 会**重跑**一次——它上面的崩溃点正是 `act` 的开头。

### 2.3 三个 API 的分工

| API | 作用 | 用错的后果 |
|---|---|---|
| `FileSystemSaver(dir, serializer)` | 检查点落盘 | 用 `MemorySaver` 则进程一死全丢 |
| `RunnableConfig.threadId` | 会话主键（检查点按它归档） | 不同用户共用一个 id → 状态串台 |
| `GraphInput.resume()` | 不给新输入，从检查点继续 | 用 `invoke(新输入)` 会**从头开始** |

### 2.4 边界：检查点不解决什么

- **副作用重复**：`act` 会重跑，写操作必须幂等（或把写移出重跑区）。
- **检查点与业务库一致**：先写业务库、后写检查点 → 恢复后重复写；反过来 → 恢复后业务缺数据。**要么幂等，要么用同一次事务**。
- **大 state**：state 越大，检查点越大、恢复越慢（3.2 的坑 2）。
- **多实例并发同一 thread**：两个实例同时恢复同一个 thread 会互相覆盖；需要锁或"单写者"约定。

---

## 3. 环境与版本

**无新依赖**，用 `langgraph4j-core:1.8.7` 自带的 `FileSystemSaver` 与 `ObjectStreamStateSerializer`。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

**本节验证过的版本组合**：JDK 21.0.8 / LangGraph4j 1.8.7 / 113 个测试。

---

## 4. 代码实战

### 4.1 `CheckpointedGraph.java`

```java
// file: src/main/java/com/example/servicedesk/graph/CheckpointedGraph.java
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
import org.bsc.langgraph4j.action.AsyncNodeAction;
import org.bsc.langgraph4j.checkpoint.FileSystemSaver;
import org.bsc.langgraph4j.serializer.std.ObjectStreamStateSerializer;
import org.bsc.langgraph4j.state.AgentState;

public final class CheckpointedGraph {

    public static final String NODE_PLAN = "plan";
    public static final String NODE_ACT = "act";
    public static final String NODE_FINISH = "finish";

    private CheckpointedGraph() {
    }

    /** @param beforeAct 在 act 真正写结果前执行；抛异常或退出进程即"崩溃" */
    public static CompiledGraph<AgentState> build(Path checkpointDir, Runnable beforeAct)
            throws GraphStateException {
        FileSystemSaver saver = new FileSystemSaver(checkpointDir,
                new ObjectStreamStateSerializer<AgentState>(AgentState::new));

        CompileConfig config = CompileConfig.builder()
                .checkpointSaver(saver)
                .recursionLimit(10)
                .build();

        return new StateGraph<AgentState>(AgentState::new)
                .addNode(NODE_PLAN, AsyncNodeAction.node_async(
                        state -> Map.of("step", NODE_PLAN, "plan", "查资产 + 核对权限")))
                .addNode(NODE_ACT, AsyncNodeAction.node_async(state -> {
                    beforeAct.run();   // ← 崩溃点
                    return Map.of("step", NODE_ACT, "result", "已提交重置请求 RST-0001");
                }))
                .addNode(NODE_FINISH, AsyncNodeAction.node_async(
                        state -> Map.of("step", NODE_FINISH, "answer", "完成：可回复用户")))
                .addEdge(GraphDefinition.START, NODE_PLAN)
                .addEdge(NODE_PLAN, NODE_ACT)
                .addEdge(NODE_ACT, NODE_FINISH)
                .addEdge(NODE_FINISH, GraphDefinition.END)
                .compile(config);
    }

    public static RunnableConfig config(String threadId) {
        return RunnableConfig.builder().threadId(threadId).build();
    }

    /** 第一次执行：给初始输入。 */
    public static AgentState start(CompiledGraph<AgentState> graph, String threadId, Map<String, Object> input) {
        return graph.invoke(input, config(threadId))
                .orElseThrow(() -> new IllegalStateException("图没有产出最终状态"));
    }

    /** 续跑：不给新输入，从最后检查点继续。 */
    public static AgentState resume(CompiledGraph<AgentState> graph, String threadId) {
        return graph.invoke(GraphInput.resume(), config(threadId))
                .orElseThrow(() -> new IllegalStateException("恢复后没有产出最终状态"));
    }
}
```

### 4.2 `CheckpointCli.java`（两进程验证器）

```java
// file: src/main/java/com/example/servicedesk/devtools/CheckpointCli.java（节选）
public static void main(String[] args) throws Exception {
    String mode = args.length > 0 ? args[0] : "start";
    String threadId = args.length > 1 ? args[1] : "t-1";
    Path dir = Path.of(args.length > 2 ? args[2] : "target/checkpoints");
    boolean crash = args.length > 3 && "crash".equals(args[3]);
    Files.createDirectories(dir);

    Runnable beforeAct = () -> {
        if (crash) {
            System.out.println("[进程] 即将 exit(3)：模拟 act 执行前进程被杀");
            System.out.flush();
            System.exit(3);                    // ← 真的是硬退出，不是抛异常
        }
    };

    CompiledGraph<AgentState> graph = CheckpointedGraph.build(dir, beforeAct);
    System.out.printf("[进程 %d] mode=%s thread=%s dir=%s%n",
            ProcessHandle.current().pid(), mode, threadId, dir.toAbsolutePath());

    AgentState state = "resume".equals(mode)
            ? CheckpointedGraph.resume(graph, threadId)
            : CheckpointedGraph.start(graph, threadId, Map.of("question", "重置 zhang.san 的 VPN 凭据"));

    System.out.println("step   : " + state.value("step", ""));
    System.out.println("answer : " + state.value("answer", ""));
    System.out.println("result : " + state.value("result", ""));
    System.out.println("检查点文件数: " + Files.list(dir).count());
}
```

### 4.3 测试

`graph/CheckpointedGraphTest` 共 3 个用例：

| 用例 | 断言 |
|---|---|
| `resumesAfterCrash` | 首次在 `act` 抛异常 → 检查点仍有文件 → 新建图 + `resume` → `step=finish`、`result` 含 `RST-0001` |
| `normalRunCompletes` | 不崩溃时一次跑完 `finish` |
| `threadsAreIsolated` | 用 `thread-b` 恢复 `thread-a` 的检查点 → 失败（不串台） |

---

## 5. 逐块拆解

**① 为什么 `resume` 不带输入**

因为"恢复"的语义是**接着写**，不是"重新开始"。给新输入等于告诉图"这是一次全新的调用"，框架会从 START 重跑。`GraphInput.resume()` 是明确的"我只要继续"。

**② 为什么 `threadId` 是会话主键**

检查点按 `threadId` 归档（本节实测：同一目录下 `t-1` 只有 1 个检查点文件）。它等价于"会话 id"：**同一个用户的多轮请求要用同一个 threadId**，不同用户必须不同——否则会读到别人的状态。

**③ 为什么崩溃点是 `act` 的开头，而不是"act 做完之后"**

因为检查点是**节点完成后**才写。`act` 没跑完就不会有 `act` 的检查点，恢复时框架从"最后一个完成的节点"（`plan`）继续 → **`act` 重跑**。这就是"读档从关卡开头"的含义。

**④ 为什么副作用必须幂等**

接上一条：`act` 会重跑。如果它在崩溃前已经写过一半（比如已经调了重置接口但没来得及写 `result`），恢复后**会再调一次**。修法有三种：① 幂等键（1.5 讲过）；② 把写操作移到"不可能的崩溃窗"之后；③ 先写"意图"再执行（两阶段）。

**⑤ 为什么 state 里只能放可序列化的东西**

`FileSystemSaver` 用 `ObjectStreamStateSerializer`（Java 序列化）。放 `String`/`Integer`/`List<String>` 没问题；放 `HttpClient`、`Connection`、lambda 会直接抛 `NotSerializableException`。**这是 3.2"什么该进 state"的又一条理由**：不该进的东西，即使塞进去也存不下来。

**⑥ 为什么测试里用"抛异常"模拟崩溃，而 CLI 用 `System.exit`**

因为 JUnit 里 `System.exit` 会把测试 JVM 干掉。异常能模拟"图没跑完就中断"，检查点行为一致；**但"进程真的消失"必须用独立进程验证**——这才有本节 §7 的两个 PID。

---

## 6. 「故意改坏它」对照实验

### 实验 A：把 `FileSystemSaver` 换成 `MemorySaver`

```java
CompileConfig config = CompileConfig.builder()
        .checkpointSaver(new MemorySaver())
        .build();
```

单进程内 `resume` 仍然能用（检查点在内存里活着）；**进程一死全丢**——这正是"本地测得好、上线就丢"的经典。

### 实验 B：resume 时给新输入

```java
graph.invoke(Map.of("question", "再来一次"), config(threadId))   // 错误
```

它会**从 START 重跑**，`plan` 再执行一遍。你会看到 `step` 回到了 `plan`——而不是从 `act` 继续。

### 实验 C：往 state 里塞不可序列化对象

```java
Map.of("client", HttpClient.newHttpClient())   // 错误
```

写检查点时报 `NotSerializableException`（或恢复时反序列化失败）。**这类错误在本地不明显**（内存 saver 不需要序列化），一换成文件 saver 就全暴露。

---

## 7. 验证与预期输出

### 7.1 两个真实进程（本节核心证据）

```powershell
$deps = Get-Content target/cp.txt -Raw
# 进程 1：start，会在 act 之前硬退出
java -cp "target/classes;$deps" com.example.servicedesk.devtools.CheckpointCli start t-1 target/cp-demo crash
# 进程 2：resume，同一 threadId、同一目录
java -cp "target/classes;$deps" com.example.servicedesk.devtools.CheckpointCli resume t-1 target/cp-demo
```

实测输出（原文，完整）：

```
[进程 200] mode=start thread=t-1 dir=E:\WorkSpace\personal\agent\servicedesk-agent-java\target\cp-demo
[进程] 即将 exit(3)：模拟 act 执行前进程被杀
EXIT1=3
```

```
[进程 21380] mode=resume thread=t-1 dir=E:\WorkSpace\personal\agent\servicedesk-agent-java\target\cp-demo
step   : finish
answer : 完成：可回复用户
result : 已提交重置请求 RST-0001
检查点文件数: 1
```

**三个读数**

| 读数 | 含义 |
|---|---|
| `EXIT1=3` | 进程 1 是**真的死了**，不是抛异常被捕获 |
| 两个不同 PID | 进程 2 是全新进程，没有继承任何内存状态 |
| `step: finish` | 从 `plan` 的检查点继续，跑完了 `act` 与 `finish` |

### 7.2 跑测试

```
[INFO] Tests run: 3 ... CheckpointedGraphTest
[INFO] Tests run: 113, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：检查点写成功了，业务库却没写

**现象**：恢复后 `answer` 说"已完成"，但工单系统里查不到记录。

**根因**：`act` 节点先写业务库、后返回（触发检查点）；崩溃发生在"写完业务库、还没检查点"之间 → 恢复后重跑 `act`，`result` 说有记录，实际是**第二次**写成功或第一次没写。

**修法**：① 写操作幂等（同 `requestId` 只生效一次）；② 让"业务写入"与"检查点"在**同一事务边界**内（同一数据库时可行）；③ 记录"意图"再执行（两阶段），恢复时先查意图是否已完成。

### 坑 2：本地用 `MemorySaver`，上线才上 `FileSystemSaver`

**现象**：本地测试 `resume` 全绿；上线后恢复时报 `NotSerializableException`。

**根因**：state 里放了 `HttpClient`/`DateTimeFormatter`/lambda 之类的不可序列化对象。

**修法**：集成测试里就使用**真实 saver**（本节测试用 `@TempDir` 落盘），把序列化问题在 CI 里暴露。

### 坑 3：两个实例同时恢复同一个 thread

**现象**：同一会话的状态在两个实例之间来回覆盖，出现"结果 A 一半 + 结果 B 一半"。

**根因**：`threadId` 相同、并发恢复，没有互斥。

**修法**：按 `threadId` 加分布式锁（或"单写者"路由）；或让每个请求带唯一 `runId`（不同 run 不共享检查点）。

---

## 9. 自检与作业

**Q1：为什么 `resume` 之后 `plan` 不会重跑，而 `act` 会？**

<details><summary>答案</summary>

检查点是**节点完成后**写入的。崩溃点在 `act` 开头，所以磁盘上最后一条是"`plan` 完成"。恢复从它的下一个节点（`act`）继续——`plan` 有检查点，故不重跑；`act` 没有，故重跑。

</details>

**Q2：`threadId` 与 `requestId` 有什么区别？**

<details><summary>答案</summary>

`threadId` 是**会话**（同一用户的多轮、可恢复）；`requestId` 是**单次调用**（幂等去重用）。同一次请求重试时应保持 `requestId` 不变、`threadId` 也不变；不同用户必须 `threadId` 不同。混用会导致"读别人的状态"或"幂等失效"。

</details>

**Q3：checkpoint 里应该放 messages 吗？**

<details><summary>答案</summary>

要放（否则多轮上下文恢复不了），但要注意**体积**：消息用 appender 累积，每轮检查点都会变大。生产里通常配"滑窗/摘要"（4.4），或把长消息放外部存储、state 里只留引用（3.2 的坑 2）。

</details>

**动手任务（做到这步算通过）**

给 `act` 加**幂等键**：`state` 里放 `requestId`，`act` 先检查"该 requestId 是否已完成"（用一个外部 Map/文件模拟），已完成则跳过写、直接返回相同结果。

通过标准：

- 第一次运行崩溃在"已写业务库、未返回"之间（用钩子模拟）；
- 恢复后 `result` 与第一次**完全相同**，且"写入次数"仍为 1；
- `mvn test` 断言：`resume` 两次，业务写入计数不增加。

**拓展挑战**

把 `FileSystemSaver` 换成**你自己实现的 saver**（实现 `BaseCheckpointSaver` 的 `list/get/put/release`），要求：① 用 Jackson 3 序列化（而不是 Java 原生序列化）；② 检查点里带 `updatedAt` 便于排查。然后回答：**自己写 saver 最容易漏的那条语义是什么？**（提示：`release` 与并发写。）

---

## 10. 本节小结与延伸

**三行回顾**

1. **检查点是"节点完成后的 state 快照"**，按 `threadId` 归档；`GraphInput.resume()` 不给新输入，从最后检查点继续。
2. **崩溃点所在节点会重跑**（本节实测 `act` 重跑），所以**副作用必须幂等**；同时 state 里的对象必须可序列化。
3. 真验证要用**独立进程**：本节两个 PID、`EXIT1=3`、`step: finish` 就是"杀进程后断点续跑"的证据；JUnit 里用异常模拟崩溃。

**延伸阅读**

- LangGraph 的持久化与 Checkpointer 概念（Python 版对照）：<https://langchain-ai.github.io/langgraph/concepts/persistence/>
- LangGraph4j 的 `FileSystemSaver` / `MemorySaver`：<https://github.com/langgraph4j/langgraph4j>
- 幂等键与两阶段提交（副作用重复的通用解法）：<https://microservices.io/patterns/reliability/idempotent-consumer.html>

**下一节预告**：3.5 用 `interrupt` 做**人工审批门禁**——把图停在某个节点前，等人点"批准/拒绝"，再决定走哪条边。你会看到它和本节的关系：**interrupt 本质上是"检查点 + 不给输入"的一种用法**。

---

## 修订记录

- 2026-12-06 初稿（实测：进程 200 exit 3；进程 21380 resume 到 finish；检查点文件 1 个；113 个测试）
