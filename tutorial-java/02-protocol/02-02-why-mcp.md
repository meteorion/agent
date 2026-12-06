---
section: "2.2"
title: "为什么需要 MCP：从 N×M 集成地狱到统一协议"
stage: 2
status: done
depth: L2
difficulty: 1
minutes: 45
milestone: M2
depends_on: ["2.1"]
produces:
  - "docs/mcp-notes.md"
  - "src/main/java/com/example/servicedesk/tools/ToolBudget.java"
verifies: "对 3 个业务场景判断该不该 MCP 化并给出理由"
part: null
updated: "2026-12-06"
---

# 2.2 为什么需要 MCP：从 N×M 集成地狱到统一协议

## 0. 本节导航

**位置**：2.1 让你能在**一个进程里**让模型挑工具。本节回答"如果工具分散在十个业务系统里、还要被多个 Agent 复用呢"。这是阶段二的立意课——不写协议代码，但把**代价算清楚**，2.3 起才开始动协议。

**本节你将获得**

1. 两个**可跑的实测数字**：单条工具定义 ≈ 90 tokens；8k 窗口下 **19 个系统 × 5 工具** 就被吃满（104.4%）。
2. 一张 **N×M → N+M** 的集成成本表：5 个 Agent × 20 个系统，从 100 套适下降到 25 套。
3. 一个反直觉的结论：**MCP 并不省 token**——它省的是"人写适配"的成本，省 token 要靠客户端做按需发现。
4. 一套三问判据，用来决定某个能力到底该不该 MCP 化（附三个真实场景的判断）。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 2.1 已完成 | `mvn test` | 66 个用例全绿（含本节 4 个） |
| 能读懂 token 占用 | 1.3b | 知道 1 token ≈ 中文 0.67 字 |

**难度** ★☆☆☆☆　**时长** 45 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：第 4 个 Agent 来了。**

你有工单 Agent、客服 Agent、采购助手，现在要做安全审计 Agent。它们都要查资产台账。前三个各自写了一套"查资产"的适配代码，第四套你写不写？

写，就是第 4 份重复；不写，就要回头重构三个。**每多一个 Agent、每多一个系统，重复量是相乘的。**

**场景二：工具越接越多，prompt 越来越贵。**

2.1 里 2 个工具，`tools` 数组约 180 tokens，无所谓。现在接了 5 个系统、25 个工具——**每次请求光工具定义就 2253 tokens**（8k 窗口的 27.5%）。而它**每一次请求都要重新付一遍**。

**场景三：同一件事，每个团队实现一遍。**

A 团队查资产用 REST，B 团队用 gRPC，C 团队直接读库。语义还不完全一致（"在用"到底包含不包含"维修中"？）。出了问题，你没法用同一套工具描述去约束它们。

---

## 2. 核心概念与架构设计

### 2.1 类比：USB-C

在 USB-C 之前，每台设备一根专用线：打印机一根、显示器一根、充电一根。**M 个设备 + N 台主机 = M×N 种线**。USB-C 之后变成 M+N：设备出 USB-C 口，主机出 USB-C 口。

| USB-C | MCP |
|---|---|
| 物理接口标准 | 传输层（stdio / Streamable HTTP） |
| 供电与数据协议 | JSON-RPC 方法（`tools/list`、`tools/call`…） |
| 设备能力描述（USB Descriptor） | `server/discover` 返回的能力与工具清单 |
| 谁都能做设备、谁都能做主机 | 任何系统可做 Server、任何 Agent 可做 Client |

> **这个类比在哪儿失效**：USB-C 是**物理与电气**标准，插上就通；MCP 只是**协议**，它不解决"这个工具该不该给这个用户用"——鉴权、配额、审计仍然要你在服务端实现（§8 坑 3）。

### 2.2 两张图：为什么是 N+M

```
不用协议：每个 Agent 对接每个系统
       工单Agent   客服Agent   采购Agent
          │           │          │
    ┌─────┼───────────┼──────────┼─────┐
    ▼     ▼           ▼          ▼     ▼
  资产系统  权限系统  工单系统  知识库  计费系统     ← 3 × 5 = 15 套适配

用 MCP：系统出 Server，Agent 出 Client
   工单Agent   客服Agent   采购Agent
        │           │          │
        └───────────┴──────────┘
                    │  MCP（同一套协议）
    ┌───────┬───────┴───────┬────────┐
    ▼       ▼               ▼        ▼
 资产Server 权限Server   工单Server  知识库Server   ← 3 + 5 = 8 套实现
```

### 2.3 工具定义的真实成本（本节实测）

每个系统 5 个工具，每条定义约 90 tokens。8k 窗口下：

| 系统数 | 工具数 | tools tokens | 占 8k 窗口 |
|---|---|---|---|
| 1 | 5 | 453 | 5.5% |
| 5 | 25 | 2,253 | 27.5% |
| 10 | 50 | 4,503 | 55.0% |
| **19** | **95** | **8,553** | **104.4%（超）** |

128k 窗口下，100 个工具只占 7% 左右——**所以"上下文压力"是窗口大小的函数，不是绝对真理**（§8 坑 1 会讲这个误判）。

### 2.4 边界：MCP 不解决什么

- **不省 token**（见上）：除非客户端做按需发现，否则工具定义照样进上下文。
- **不提供鉴权**：OAuth、权限边界、审计要你在服务端做（2.6 会讲 MRTR/OAuth 的部分）。
- **不保证语义一致**：两个 Server 都能叫 `query_asset`，但一个返回"在用/停用"，另一个返回"active/inactive"。**统一协议 ≠ 统一语义**，后者要靠约定与测试。
- **不适合极低延迟热路径**：多一层进程/网络，毫秒级场景（比如每次点击都要查）反而变慢。

---

## 3. 环境与版本

**无新依赖**。用 1.3b 的 `Tokens` 与 2.1 的 `ToolSpec` 即可算出全部数字。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

---

## 4. 代码实战

### 4.1 `ToolBudget.java`

```java
// file: src/main/java/com/example/servicedesk/tools/ToolBudget.java
package com.example.servicedesk.tools;

import com.example.servicedesk.llm.Tokens;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import tools.jackson.databind.json.JsonMapper;

public final class ToolBudget {

    public record Point(int systems, int toolsPerSystem, int toolCount, int tokens, double percentOfWindow) {
        public boolean overBudget() {
            return percentOfWindow >= 100.0;
        }
    }

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private ToolBudget() {
    }

    /** 只算 tools 数组（定义本身），不含 messages 与工具结果。 */
    public static int toolsTokens(List<ToolSpec> specs) {
        List<Map<String, Object>> shapes = new ArrayList<>(specs.size());
        for (ToolSpec spec : specs) {
            shapes.add(spec.toOpenAiTool());
        }
        return Tokens.count(MAPPER.writeValueAsString(shapes));
    }

    public static List<Point> curve(int maxSystems, int toolsPerSystem, int windowTokens) {
        List<Point> points = new ArrayList<>();
        for (int systems = 1; systems <= maxSystems; systems++) {
            List<ToolSpec> specs = syntheticCatalog(systems, toolsPerSystem);
            int tokens = toolsTokens(specs);
            points.add(new Point(systems, toolsPerSystem, specs.size(), tokens,
                    tokens * 100.0 / windowTokens));
        }
        return points;
    }

    /** 造"看起来像真的"工具定义：描述 30 字左右、2 个参数，与线上体量接近。 */
    public static List<ToolSpec> syntheticCatalog(int systems, int toolsPerSystem) {
        List<ToolSpec> specs = new ArrayList<>();
        Function<tools.jackson.databind.JsonNode, String> noop = args -> "ok";
        for (int s = 1; s <= systems; s++) {
            for (int t = 1; t <= toolsPerSystem; t++) {
                specs.add(new ToolSpec(
                        "sys%02d_op%02d".formatted(s, t),
                        "系统 %d 的第 %d 个操作：查询或变更该系统中的对应对象。当用户提到该系统相关关键词时使用。"
                                .formatted(s, t),
                        Map.of(
                                "type", "object",
                                "properties", Map.of(
                                        "id", Map.of("type", "string", "description", "对象编号"),
                                        "detail", Map.of("type", "boolean", "description", "是否返回详情")),
                                "required", List.of("id"),
                                "additionalProperties", false),
                        noop));
            }
        }
        return specs;
    }

    /** 不用协议：每个 Agent 对接每个系统。 */
    public static int integrationsWithoutProtocol(int agents, int systems) {
        return agents * systems;
    }

    /** 用协议：系统出 Server、Agent 出 Client。 */
    public static int integrationsWithProtocol(int agents, int systems) {
        return agents + systems;
    }
}
```

### 4.2 演示输出见 §7

`devtools/McpMotivationDemo.java`：打印 8k / 128k 两个窗口的接入曲线，以及 N×M 与 N+M 的对比。

### 4.3 决策笔记

`servicedesk-agent-java/docs/mcp-notes.md` 给出三问判据与三个业务场景的结论（VPN 检索✅、资产查询✅、工单写回⚠️）。**这份笔记是本节的可交付物**：它比任何代码都更能证明你理解了"什么时候该 MCP"。

### 4.4 测试

`tools/ToolBudgetTest` 共 4 个用例：

| 用例 | 断言 |
|---|---|
| `toolsTokensGrowLinearly` | 50 个工具的 token ≈ 10 个的 5 倍；每条定义 60–130 tokens |
| `smallWindowOverflows` | 8k 窗口在 20 个系统内出现越界点 |
| `largeWindowStaysComfortable` | 128k 下同样规模均不越界，末点 < 10% |
| `integrationsDiverge` | 5×20：100 → 25；1×5：5 → 6 |

---

## 5. 逐块拆解

**① 为什么要把"成本"算成 token，而不是数工具个数**

因为工具个数不进入计费，token 才进入。一条定义 90 tokens，50 条约 4500——**和"50 个工具听起来不多"完全不是一个量级**。数字一摆出来，团队才会同意做工具治理。

**② 为什么只算 `tools` 数组，不算 messages**

为了把变量隔离出来。真实请求 = system prompt + messages + 工具结果 + `tools`。本节只量 `tools` 这一段，**因为它是随"接了多少系统"线性增长的唯一部分**。加上其他部分只会更贵，不会改变结论。

**③ 为什么用"合成工具"而不是真实接入 5 个系统**

因为本节要验证的是**关系**（线性、交叉点），不是某个具体系统的数字。合成工具让曲线可复现，也避免把教程绑定到某家 CMDB 的返回格式。真实验证在 2.4 之后。

**④ 为什么 8k 和 128k 两个窗口都算**

因为这决定了结论是否成立。8k 下 95 个工具就撑爆；128k 下 100 个工具才 7%——**同一个"N×M 地狱"，在不同窗口下的紧迫性完全不同**。只算一个窗口，读者会照抄你的结论到不适用的场景。

**⑤ 为什么集成成本写成"N+M"而不是"N×M"**

因为协议把**两两对接**变成**各自对接协议**。注意 N+M 里的 M 是"每个系统实现一次 Server"，N 是"每个 Agent 实现一次 Client"。8 套 ≠ 0 套——**协议降低的是重复，不是消灭工作量**。

**⑥ 为什么本节要强调"MCP 不省 token"**

因为这是最常见的误解。很多人以为上了 MCP，工具就不占上下文了——**错的**。工具清单仍要发给模型，只是从"每个 Agent 各存一份"变成"从 Server 拉一份"。真正省 token 的是**按需发现**：先只告诉模型"有资产、权限、工单三个域"，等用户提到具体域再拉工具。那需要客户端配合，不是协议自带。

---

## 6. 「故意改坏它」对照实验

### 实验 A：把窗口设成 4k

```java
ToolBudget.curve(20, 5, 4_096)
```

交叉点从 19 个系统提前到 **9 个系统**（45 个工具就 4040 tokens）。**同一套系统，窗口小一半，治理需求提前一倍**——这就是"把模型换成小窗口版本"后突然跑不动的原因。

### 实验 B：把工具描述写长一倍

把 `syntheticCatalog` 的描述复制一遍。单条定义从约 90 涨到约 150 tokens，50 个工具从 4503 涨到约 7500——**8k 窗口下 33 个工具就满**。这解释了为什么"工具描述要简洁而准确"：它是按 token 计的，而且每轮都付。

### 实验 C：把 Agent 数从 5 改成 1

```
integrationsWithoutProtocol(1, 5) = 5
integrationsWithProtocol(1, 5)    = 6
```

**只有一个 Agent 时，统一协议反而多一套实现。** 所以本节的判据 ① 是"会不会被复用"——**没有复用，MCP 是负收益**。

---

## 7. 验证与预期输出

```powershell
mvn -q clean compile
mvn -q dependency:build-classpath "-Dmdep.outputFile=target/cp.txt"
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.McpMotivationDemo
```

实测输出（原文，节选）：

```
=== ① 工具定义吃掉的上下文（每个系统 5 个工具）===

上下文窗口 8,192 tokens：
系统数      工具数      tools tokens 占窗口
1        5        453          5.5%
5        25       2253         27.5%
10       50       4503         55.0%
18       90       8103         98.9%
19       95       8553         104.4%  ← 超了
20       100      9003         109.9%  ← 超了

上下文窗口 128,000 tokens：
...
20       100      9003         7.0%
```

```
=== ② 集成套数：N 个 Agent × M 个系统 ===
Agent      系统         不用协议(相乘)         用协议(相加)
1          5          5                  6
3          5          15                 8
5          5          25                 10
5          20         100                25
```

**三个读数**

| 读数 | 含义 |
|---|---|
| 单条定义 ≈ 90 tokens（453/5） | 工具描述的"字"是要花钱的，而且每轮都付 |
| 8k 窗口在 **19 个系统**处越界 | 这就是"必须做工具治理"的信号线 |
| 1×5 时协议更贵（6 > 5） | 没有复用就别上协议——判据 ① 的由来 |

跑测试：

```
[INFO] Tests run: 4 ... ToolBudgetTest
[INFO] Tests run: 66, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：以为"上了 MCP 就不占上下文了"

**现象**：架构评审时有人说"用 MCP 能省 token"，于是把 40 个工具全接上，结果 prompt 反而更长（多了 tool schema 的嵌套结构）。

**定位**：对比"上协议前后，一次请求的 `tools` 段 token"。本节的 `ToolBudget.toolsTokens` 就是干这个的。

**根因**：MCP 改变的是**工具的发现与调用方式**，不是"工具定义是否进上下文"。客户端 `tools/list` 之后，仍然要把它转成自己的 tool schema 发给模型。

**修法**：要省 token，得在客户端做**按需发现**：先只暴露能力域摘要，用户提到"资产"时才拉该域的工具；或让 Server 按用户角色过滤工具清单。**这是客户端/服务端的设计，不是协议白送的。**

### 坑 2：把"统一协议"当成"统一语义"

**现象**：两个 Server 都提供 `query_asset`，接进同一个 Agent 后，一个返回"在用"，一个返回 `active`，模型把后者当成了"不在用"。

**根因**：MCP 只规定**怎么调用**（方法名、参数、返回结构），不规定**业务词表**。字段名一致、取值含义不一致，是最难查的一类问题。

**修法**：在组织内维护**语义约定**（枚举值统一、时间格式统一、错误码表），并给每个 Server 配契约测试。MCP 的 `server/discover` 可以带上版本与能力描述，但**不会替你校验语义**。

### 坑 3：以为 MCP 自带鉴权

**现象**：把内部资产 Server 暴露到内网后，任何能连上的进程都能查全公司资产。

**根因**：MCP 是**协议**，不是安全边界。传输层加密、OAuth、角色过滤、审计日志都得你在服务端做。

**修法**：① 传输层启用 TLS；② 用 OAuth 2.0 的 token 做调用者身份（2.6 会讲 MRTR + OAuth 的部分）；③ 工具级权限：`query_asset` 与 `reset_vpn_password` 不应该是同一个授权范围。**协议只保证"怎么问"，不保证"该不该答"。**

---

## 9. 自检与作业

**Q1：8k 窗口下 19 个系统就越界，那是不是所有公司都该立刻上 MCP？**

<details><summary>答案</summary>

不是。越界只是"上下文装不下"的信号，处理方式有三种：① 减少工具（很多工具其实没人用）；② 按需发现/分组；③ 上 MCP。**MCP 是第三种，且只在"多 Agent 复用多系统"时才划算**（1×5 的场景协议反而更贵）。先做 ① 往往最省事。

</details>

**Q2：为什么 N+M 里的 M 是"每个系统一次"而不是"每个系统每个 Agent 一次"？**

<details><summary>答案</summary>

因为 Server 是**独立进程/服务**，它不知道也不关心有几个 Agent。它只暴露工具；谁连上来，就用同一套实现服务。Agent 侧同理：一个 MCP Client 可以连多个 Server。所以是"两边各实现一次，中间用协议对接"。

</details>

**Q3：本节的三个业务场景里，为什么"工单写回"不建议立刻 MCP 化？**

<details><summary>答案</summary>

三个理由同时成立：只有一个调用方（无复用收益）；写操作有副作用（需要幂等键与审批）；工具数少（无上下文压力）。**先用 2.1 的进程内工具 + 3.5 的审批门禁，等出现第二个调用方再抽象**——这是成本最低的顺序。

</details>

**动手任务（做到这步算通过）**

用 `ToolBudget` 估算**你所在团队**的真实场景：列出要接的系统数与每系统工具数，算出 8k 与 128k 两个窗口下的占用与交叉点。

通过标准：

- 跑出两个窗口的曲线，并给出"第几个系统开始越界"；
- 在 `docs/mcp-notes.md` 里补一行你的结论（该系统该不该 MCP 化，理由对应三问中的哪一问）；
- 如果你的结论是"不该"，说明你打算用什么替代（减工具 / 分组 / 延后）。

**拓展挑战**

`ToolBudget.curve` 目前假设"所有工具都暴露给模型"。改成支持**按域过滤**（只暴露当前任务相关的 1 个域），重算 8k 窗口下的占用。然后回答：**过滤逻辑放在客户端还是服务端？** 各自需要什么信息？（提示：客户端知道用户问了什么，服务端知道用户有什么权限——两边都要。）

---

## 10. 本节小结与延伸

**三行回顾**

1. **两个成本**：工具定义按 token 收费（单条约 90，8k 窗口下 19 个系统越界）；适配套数按 N×M 增长（5×20：100 → 25）。
2. **MCP 的价值是互操作与发现**，不是省 token；省 token 要靠按需发现，那是客户端/服务端的设计。
3. **判据三问**：会被复用吗？只读无状态吗？工具数会持续增长吗？——任一为否，先别 MCP 化。

**延伸阅读**

- MCP 官方规范（2026-07-28 版，本阶段的目标版本）：<https://modelcontextprotocol.io/specification/2026-07-28>
- MCP 架构概览（Host / Client / Server 三角色）：<https://modelcontextprotocol.io/docs/learn/architecture>
- 工具治理与 progressive disclosure 的工程讨论：<https://modelcontextprotocol.io/docs/learn/client-concepts>

**下一节预告**：2.3 讲 2026-07-28 这次**无状态改造**——握手与 Session 被删掉之后，"原来的会话状态去哪了"？你会看到一个具体的迁移对照：旧版怎么写、新版怎么写，以及为什么这版才真的能在 Serverless 上冷启动。

---

## 修订记录

- 2026-12-06 初稿（实测：单条定义 ≈90 tokens；8k 窗口 19 系统越界 104.4%；128k 下同规模 7.0%；集成 100→25）
