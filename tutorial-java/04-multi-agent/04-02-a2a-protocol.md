---
section: "4.2"
title: "用 A2A 协议做跨 Agent 协作"
stage: 4
status: done
depth: L2
difficulty: 4
minutes: 110
milestone: M4
depends_on: ["4.1"]
produces:
  - "src/main/java/com/example/servicedesk/a2a/AgentCard.java"
  - "src/main/java/com/example/servicedesk/a2a/A2aServer.java"
  - "src/main/java/com/example/servicedesk/a2a/A2aClient.java"
verifies: "两个独立进程的 Agent 通过 A2A 完成一次任务委派"
part: null
updated: "2026-12-06"
---

# 4.2 用 A2A 协议做跨 Agent 协作

## 0. 本节导航

**位置**：4.1 算出"该拆"，本节真的拆——**两个独立进程**，通过 A2A 完成一次委派。这是 M4 里唯一需要跨进程的一节，也是多 Agent 代价的第一次兑现。

**本节你将获得**

1. 一次真实的两进程委派：服务端 pid **18108**、客户端 pid **16924**，客户端拿到 `state: completed` 与产物（实测日志见 §7）。
2. A2A 的三步：**看名片 → 提交任务 → 轮询状态**；少一步就会变成"假设对方会什么"。
3. 三个必须补的工程件：任务终态、失败信号、超时；以及为什么"提交即完成"不能写进调用方。
4. 一份"跨进程之后你要多写多少东西"的清单，用 4.1 的分数对照。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 4.1 已完成 | `mvn test` | 132 个用例全绿（含本节 4 个） |
| 知道 HTTP 服务端怎么写 | 2.5 | 用过 `com.sun.net.httpserver` |

**难度** ★★★★☆　**时长** 110 分钟　**费用** 0 元

> 本节实现的是**A2A 的最小形状**（名片 / 任务 / 状态），不是完整规范实现。真实 A2A 还有流式、推送通知、多轮消息、鉴权；这些在正文里标注为"未覆盖"。

---

## 1. 为什么需要它（痛点先行）

**场景一：两个团队各自发布，却要互相调用。**

客服 Agent 需要"查资产"，但资产服务归另一个团队，人家按自己的节奏发布。**进程内函数调用跨不过发布窗口**——你只能走网络。

**场景二：把"对方会什么"写死在代码里。**

```java
assetApi.query(assetId);   // 假设对方永远有这个方法
```

对方改了个参数名、加了个必填字段、下线了某个能力——**你这边只在运行时炸**。A2A 的"名片"就是为了让"会什么"变成**可查询的事实**。

**场景三：提交完就以为完成了。**

```java
http.post("/tasks", body);   // 然后就去写库了
```

真实任务可能是异步的：`submitted → working → completed`。**提交成功 ≠ 任务成功**。这就是本节要暴露的 `state` 字段。

---

## 2. 核心概念与架构设计

### 2.1 类比：派单给外包公司

| 外包 | A2A |
|---|---|
| 先看对方资质（能做什么、案例） | `agent-card.json`：skills + examples |
| 下工单，拿到工单号 | `POST /a2a/tasks` → `taskId` |
| 中途打电话问进度 | `GET /a2a/tasks?id=...` → `state` |
| 交付物 + 验收 | `artifact`（产物文本）+ `state=completed` |
| 对方倒闭了 | 连接失败 → **抛异常**，而不是"假装完成" |

> **这个类比在哪儿失效**：外包公司会主动打电话汇报；**A2A 的 Server 不会主动推**（本节未实现推送）。所以调用方必须轮询，或依赖流式/推送扩展——**没有推送能力时，"等待"是调用方的责任**。

### 2.2 三步与状态机

```
① GET /.well-known/agent-card.json
   → { name, url, version, skills:[{id, description, examples}] }
                    │
② POST /a2a/tasks { message:{role:"user", parts:[{text:"..."}]} }
   → { id: "task-xxxx", status:{ state:"submitted"|"working"|"completed"|"failed" } }
                    │
③ GET /a2a/tasks?id=task-xxxx   （轮询，直到终态或超时）
   → { id, status:{ state, message:{parts:[{text:"产物"}]}, error? } }
```

**终态只有两个**：`completed` / `failed`。其余状态都该继续等——**把 `working` 当完成是最常见的错**。

### 2.3 跨进程之后，你多写了什么

| 能力 | 单进程（M3） | 跨进程（本节） |
|---|---|---|
| 调用 | 方法调用 | HTTP + 序列化 |
| 能力发现 | 编译期就知道 | **运行时拉名片** |
| 失败 | 异常 | 连接失败 / 4xx / 5xx / 超时 / `failed` 状态 |
| 状态 | 同一份 `AgentState` | **各自一份**，只在消息里交换 |
| 观测 | 一个日志 | 两个进程、两个 PID、两条日志 |

**这张表就是 4.1 里"多 Agent 的代价"的展开**。如果你没有独立部署/独立团队的硬理由（4.1 判据），这些成本就是白付的。

### 2.4 边界：本节没做什么

- **没做流式**：任务执行是同步的（提交时就跑完），但接口仍给轮询——**调用方不该依赖"提交即完成"**。
- **没做推送通知**：`capabilities.pushNotifications=false` 写进名片了，诚实标注。
- **没做鉴权**：真实 A2A 需要 OAuth / mTLS；本节假设内网可信（2.6 的鉴权思路可以直接搬）。
- **没做多轮**：一条消息一个任务；多轮对话要走 `contextId`（4.3 的 Handoff 会接近这个）。

---

## 3. 环境与版本

**无新依赖**：HTTP 用 `com.sun.net.httpserver`（2.5 同款），客户端用 `java.net.http`，JSON 用 Jackson 3。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

**本节验证过的版本组合**：JDK 21.0.8 / Jackson 3.1.8 / 132 个测试。

---

## 4. 代码实战

### 4.1 `AgentCard.java`（名片）

```java
// file: src/main/java/com/example/servicedesk/a2a/AgentCard.java（核心）
public record AgentCard(
        String name,
        String description,
        String version,
        String endpoint,
        List<Skill> skills) {

    /** 一项能力：id + 描述 + 示例输入。示例比形容词更能约束调用方。 */
    public record Skill(String id, String description, List<String> examples) {
    }

    public ObjectNode toJson() {
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("name", name);
        node.put("description", description);
        node.put("version", version);
        node.put("url", endpoint);
        node.put("protocolVersion", "0.2");
        ObjectNode capabilities = node.putObject("capabilities");
        capabilities.put("streaming", false);
        capabilities.put("pushNotifications", false);
        ArrayNode skillArray = node.putArray("skills");
        for (Skill skill : skills) {
            ObjectNode s = skillArray.addObject();
            s.put("id", skill.id());
            s.put("description", skill.description());
            ArrayNode examples = s.putArray("examples");
            skill.examples().forEach(examples::add);
        }
        return node;
    }
}
```

### 4.2 `A2aServer.java`（状态机 + 两个端点）

```java
// file: src/main/java/com/example/servicedesk/a2a/A2aServer.java（核心节选）
public record TaskState(String id, String state, String artifact, String error) {
}

private void submit(HttpExchange exchange, String body) throws IOException {
    String id = "task-" + UUID.randomUUID().toString().substring(0, 8);
    tasks.put(id, new TaskState(id, "submitted", null, null));

    String text;
    try {
        JsonNode root = MAPPER.readTree(body);
        text = root.path("message").path("parts").path(0).path("text").asString("");
    } catch (RuntimeException e) {
        respond(exchange, 400, "{\"error\":\"非法 JSON\"}");
        return;
    }
    if (text.isBlank()) {
        tasks.put(id, new TaskState(id, "failed", null, "message.parts[0].text 为空"));
        respond(exchange, 200, toJson(tasks.get(id)).toString());
        return;
    }

    try {
        String artifact = skill.apply(text);
        tasks.put(id, new TaskState(id, "completed", artifact, null));
    } catch (RuntimeException e) {
        tasks.put(id, new TaskState(id, "failed", null, e.getMessage()));
    }
    respond(exchange, 200, toJson(tasks.get(id)).toString());
}
```

### 4.3 `A2aClient.java`（看名片 → 委派 → 轮询）

```java
// file: src/main/java/com/example/servicedesk/a2a/A2aClient.java（核心）
public Delegation delegate(String baseUrl, String text, Duration timeout) {
    ObjectNode payload = JsonNodeFactory.instance.objectNode();
    ObjectNode message = payload.putObject("message");
    message.put("role", "user");
    message.putArray("parts").addObject().put("type", "text").put("text", text);

    String created = post(baseUrl + "/a2a/tasks", payload.toString());
    String taskId = MAPPER.readTree(created).path("id").asString();

    long deadline = System.nanoTime() + timeout.toNanos();
    while (System.nanoTime() < deadline) {
        String status = get(baseUrl + "/a2a/tasks?id=" + taskId);
        JsonNode node = MAPPER.readTree(status);
        String state = node.path("status").path("state").asString("unknown");
        if ("completed".equals(state) || "failed".equals(state)) {
            String artifact = node.path("status").path("message").path("parts").path(0).path("text").asString("");
            String error = node.path("status").path("error").asString("");
            return new Delegation(taskId, state,
                    artifact.isBlank() ? null : artifact,
                    error.isBlank() ? null : error);
        }
        sleep(Duration.ofMillis(20));
    }
    return new Delegation(taskId, "timeout", null, "委派超时（" + timeout.toMillis() + "ms）");
}
```

### 4.4 测试

`a2a/A2aProtocolTest` 共 4 个用例：名片可发现、委派达到 `completed` 且产物含归属人、查不到对象仍完成但产物是"未找到"、**服务不可达抛异常**。

---

## 5. 逐块拆解

**① 为什么名片里要有 `examples`**

因为描述是**形容词**，示例是**约束**。"按编号查询资产"能被理解成十种参数格式；`"NB-2041 是谁的"` 只有一个合理解读。**示例是最便宜的接口契约。**

**② 为什么 `capabilities` 要诚实标注 `pushNotifications: false`**

因为调用方会据此决定"轮询还是等推送"。**把不支持的能力标成支持，比不标更糟**——调用方会等一个永远不来的通知。

**③ 为什么提交后仍要轮询，即使当前实现是同步的**

因为"同步"是**实现细节**，不是**协议承诺**。今天同步、明天异步（任务进队列），调用方不该因此改代码。**接口要按最坏情况设计。**

**④ 为什么 `failed` 要带 `error` 字段**

因为"失败"必须能区分原因：对方业务拒绝、参数非法、下游超时。只有 `state=failed`，调用方只能笼统重试。

**⑤ 为什么"服务不可达"抛异常，而不是返回 `failed`**

两者语义不同：`failed` 是**对方处理了但失败**（可以重试或换参数）；不可达是**没联系上**（网络/部署问题，重试策略不同，1.5 的分层）。**合并成一个状态，就丢了重试依据。**

**⑥ 为什么任务存在内存 Map 里**

演示够用。生产要落库：否则对方重启后 `task not found`——**这正是 2.3/3.4 的教训在 A2A 层的复现**（状态必须外置）。

---

## 6. 「故意改坏它」对照实验

### 实验 A：跳过名片，直接提交

```java
client.delegate(baseUrl, text, timeout);   // 不看 card
```

本节的服务端仍会工作——但你失去了"确认对方有该能力"的机会。对方换成只做"查权限"的 Agent 时，你的请求会以 `failed` 或错误产物结束，而你在提交前本可以发现。

### 实验 B：把 `working` 当完成

```java
if (!"submitted".equals(state)) return ...;   // 错误：working 也返回了
```

调用方拿到没有产物的"结果"，直接落库 → 库里出现空白答复。

### 实验 C：把超时当成 `failed`

```java
return new Delegation(taskId, "failed", null, "timeout");   // 语义混淆
```

超时的任务**可能还在对方那里跑**。归成 `failed` 会让上游以为"确定没做"，于是重试 → **重复执行**（3.4 的幂等问题）。

---

## 7. 验证与预期输出

### 7.1 两个独立进程（本节核心证据）

```powershell
# 进程 1：服务端（背景启动）
java -cp "target/classes;$deps" com.example.servicedesk.devtools.A2aServerCli 47831
# 进程 2：客户端
java -cp "target/classes;$deps" com.example.servicedesk.devtools.A2aClientCli http://127.0.0.1:47831
```

实测输出（原文）：

```
# 服务端（pid 18108，Get-Content -Encoding utf8 读取）
A2A Server 就绪: http://127.0.0.1:47831 (pid=18108)
```

```
# 客户端（pid 16924）
[客户端 pid=16924] 名片: 资产台账 Agent，skills=[asset-query]
taskId  : task-46a9269b
state   : completed
artifact: 资产 NB-2041：归属 zhang.san
```

**三个读数**

| 读数 | 含义 |
|---|---|
| 两个不同 PID | 是**真跨进程**，不是两个对象互调 |
| `skills=[asset-query]` | 能力是**查出来的**，不是写死的 |
| `state: completed` + 产物 | 三步都走完了：发现 → 委派 → 终态 |

### 7.2 跑测试

```
[INFO] Tests run: 4 ... A2aProtocolTest
[INFO] Tests run: 132, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：任务 ID 只在内存里，对方重启就丢

**现象**：委派成功、客户端轮询时对方滚动发布 → `task not found`。

**根因**：任务状态存在 `ConcurrentHashMap`（本节演示如此）。

**修法**：任务状态落库/Redis，带 TTL；客户端把 `taskId` 持久化，重启后能继续轮询（3.4 的检查点思路）。

### 坑 2：把"调用失败"和"业务失败"混成一个错误码

**现象**：上游对所有失败一律重试 3 次，导致"参数非法"也被重试（浪费且可能触发风控）。

**修法**：区分传输失败（连接/超时 → 可重试）、业务失败（`failed` + `error` 分类 → 按类型处理）。1.5 的 `Retryable/Fatal` 分层可以直接复用。

### 坑 3：没有幂等键，委派被重放

**现象**：客户端超时重试，对方执行了两次（两次都创建了工单）。

**修法**：提交时带 `requestId`（客户端生成），服务端按它去重并返回同一个 `taskId`。**A2A 的"提交"也是写操作**，同样需要幂等。

### 坑 4：名片里的 `url` 写死 localhost

**现象**：本地跑通，部署到容器后客户端连不上——名片里返回 `http://127.0.0.1:port`。

**修法**：名片里的 `url` 从**外部可达地址**配置生成（环境变量/服务发现），不要用 `getAddress()` 拼。

---

## 9. 自检与作业

**Q1：A2A 和 MCP 有什么区别？**

<details><summary>答案</summary>

**MCP 是 Agent 调工具**（工具是"能力"，不是"决策者"）；**A2A 是 Agent 调 Agent**（对方有自己的决策循环、可能多轮、可能拒绝）。所以 A2A 需要任务生命周期、产物、状态轮询；MCP 只需要一次调用与结果。**前者解决"谁来做"，后者解决"用什么做"。**

</details>

**Q2：为什么本节不直接用 HTTP 传 `AgentState`？**

<details><summary>答案</summary>

因为 **state 是本地实现细节**，传过去等于把内部结构暴露成协议。A2A 传的是**消息与产物**（`parts`），边界清晰；需要共享的结构化数据应该定义成显式 schema（下一节 Handoff 会碰到）。

</details>

**Q3：什么时候该用轮询，什么时候该用推送？**

<details><summary>答案</summary>

任务秒级完成 → 轮询足够（本节）；分钟级以上 → 推送或流式更省资源。**但推送要求对方能回调你**（需要公网入口/消息队列），内网环境常常做不到——这也是名片里要诚实标注 `pushNotifications` 的原因。

</details>

**动手任务（做到这步算通过）**

给 A2A 加**幂等**：客户端提交时带 `requestId`，服务端同一 `requestId` 只创建一个任务并返回同一个 `taskId`。

通过标准：

- 同一 `requestId` 提交两次，`taskId` 相同、任务只执行一次（用计数器断言）；
- `mvn test` 新增一条断言；
- 在笔记里写清：**重试时 `requestId` 必须复用，换新就是新任务。**

**拓展挑战**

把名片里的 `url` 改成"从环境变量读取的公开地址"，并在容器里跑一次（可用 `SERVER_PUBLIC_URL` 模拟）。然后回答：**如果是多副本部署，名片里的 url 该指向负载均衡还是具体实例？**（提示：指向 LB；但任务状态必须共享存储，否则轮询会打到没有该任务的实例。）

---

## 10. 本节小结与延伸

**三行回顾**

1. **A2A 三步**：看名片（能力是查出来的）→ 提交任务（拿 taskId）→ 轮询终态（`completed`/`failed`）。**提交成功 ≠ 任务成功**。
2. **跨进程的代价**：序列化、失败分类、超时、状态外置、双份日志——4.1 的"多 Agent 代价"在这里全部兑现。
3. **能力要诚实标注**：`capabilities.streaming=false` / `pushNotifications=false`；不支持的别写成支持。

**延伸阅读**

- A2A 协议官网（Agent Card、Task、Message 的正式定义）：<https://a2a-protocol.org/>
- A2A 与 MCP 的定位差异：<https://a2a-protocol.org/latest/topics/a2a-and-mcp/>
- 幂等消费者模式（提交即写操作的通用解法）：<https://microservices.io/patterns/reliability/idempotent-consumer.html>

**下一节预告**：4.3 讲**两种多 Agent 拓扑**——Supervisor（一个主管分派、汇总）与 Handoff（把会话直接交给另一个 Agent）。同一需求两种写法，你会看到"谁持有上下文"决定了它们的取舍。

---

## 修订记录

- 2026-12-06 初稿（实测两进程：服务端 pid 18108、客户端 pid 16924，`state=completed` 产物含 zhang.san；132 个测试）
- 2026-12-06 修：服务端日志用 `Start-Process` 重定向时按字节写入，`Get-Content` 需显式 `-Encoding utf8` 才不乱码
