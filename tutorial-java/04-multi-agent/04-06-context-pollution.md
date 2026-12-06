---
section: "4.6"
title: "上下文污染的根因与四种解法"
stage: 4
status: done
depth: L2
difficulty: 4
minutes: 100
milestone: M4
depends_on: ["4.5"]
produces:
  - "src/main/java/com/example/servicedesk/context/ContextIsolation.java"
verifies: "构造污染并证明隔离方案把指标拉回来"
part: null
updated: "2026-12-06"
---

# 4.6 上下文污染的根因与四种解法

## 0. 本节导航

**位置**：4.4/4.5 反复说"宁可少想起来"——本节把它变成数字：**同一份被污染的上下文，五种处理方式的答案与 token 成本**。

**本节你将获得**

1. 一份可复现的污染上下文：旧闲聊说 `open`、工具结果说 `closed`；**不处理就答错**（实测 `answer=open correct=false`）。
2. 四种解法的实测对比：**时效 22 tokens / 来源 34 / 域隔离 22 / 冲突显式化 47**，前三种答对，第四种答"检测到冲突，请确认"。
3. 一条机制解释：污染不是"信息太多"，而是"**模型按出现顺序取第一条**"——本节用确定性阅读器复现了这个偏差。
4. 每种解法的**副作用**：时效会误伤长期知识，来源依赖标注可信，隔离过度会让上下文太薄。

> **先说清楚实验形态**：本节用一个**确定性阅读器**（"第一条含关键词的就是答案"）代替真模型。真模型是概率性的，但它犯的错正是这个阅读器示范的错；**用确定性替身才能让数字可复现**。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 4.5 已完成 | `mvn test` | 151 个用例全绿（含本节 6 个） |
| 知道 token 统计 | 1.3b | —— |

**难度** ★★★★☆　**时长** 100 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：模型自信地用了 35 天前的旧状态。**

用户在工单关闭后问"现在什么状态"，模型答"还在处理中（open）"——因为**旧记忆排在前面**。用户信任系统，于是又等了两天。

**场景二：多 Agent 串上下文。**

客服 Agent 的闲聊记录进入了工单 Agent 的上下文；工单 Agent 开始用闲聊里的猜测回答（"我听说是网络问题"）。**每个 Agent 的上下文本该是独立的域。**

**场景三：工具结果与记忆冲突，你只能靠模型"自己判断"。**

同一实体两个值，模型选哪个**不可预测**。你要么接受随机，要么**在送进模型之前就处理掉**。

---

## 2. 核心概念与架构设计

### 2.1 污染的严格定义

> **上下文里存在与事实矛盾、或与问题无关的内容，且模型会使用它。**

两个条件缺一不可：
- **矛盾/无关**：内容本身有问题；
- **模型会用**：如果模型能忽略，就不构成污染（现实中它常常不能）。

所以"塞更多上下文"往往**降低**准确率——不是模型变笨，是你给了它更多可错的材料。

### 2.2 类比：档案柜里的过期文件

| 档案柜 | 本节 |
|---|---|
| 过期文件和新文件放一起 | 旧记忆 + 新工具结果同处一段 |
| 办事员按抽屉顺序翻，先看到旧的 | 阅读器取第一条匹配 |
| 需要"按日期排"或"只查当前卷宗" | 时效过滤 / 域隔离 |

> **这个类比在哪儿失效**：办事员知道"文件有日期"；**模型只看到文本**。所以日期、来源、域这些元数据，必须在**送进 prompt 之前**就变成过滤条件，而不是指望模型自己看。

### 2.3 四种解法与代价（本节实测）

| 解法 | 做法 | 答案 | correct | tokens | 副作用 |
|---|---|---|---|---|---|
| NONE | 全塞 | `open` | ❌ | 47 | —— |
| FRESHNESS | 只留 7 天内 | `closed` | ✅ | **22** | 误伤长期知识（KB 块 400 天被丢） |
| PROVENANCE | 只信可信来源 | `closed` | ✅ | 34 | 依赖标注准确 |
| DOMAIN_ISOLATION | 只留 `ticket` 域 | `closed` | ✅ | **22** | 隔离过度会上下文太薄 |
| CONFLICT_UPFRONT | 检测到两值 → 不猜 | 要求澄清 | ❌（不计对） | 47 | 不给答案，需澄清流程 |

**三条读法**：
1. **不处理 = 答错**，这就是污染的基线；
2. **来源过滤成本最低且最稳**（34 tokens，不需要删知识）；
3. **冲突显式化是唯一"安全地不答"**——比答错好，但必须有澄清入口。

### 2.4 边界：本节不做什么

- **不做真模型实验**：概率性结果不可复现，留给 5.3 的评测。
- **不做检索质量**：污染是"进去之后"的问题；检索准不准是 1.7/5.2。
- **不做多轮污染累积**：单次上下文内的冲突；跨轮累积在 4.7 压测里体现。

---

## 3. 环境与版本

**无新依赖**。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

**本节验证过的版本组合**：JDK 21.0.8 / 151 个测试。

---

## 4. 代码实战

### 4.1 `ContextIsolation.java`（核心）

```java
// file: src/main/java/com/example/servicedesk/context/ContextIsolation.java（核心节选）
public record Block(String domain, String source, boolean trusted, Instant at, String text) {
}

public enum Solution { NONE, FRESHNESS, PROVENANCE, DOMAIN_ISOLATION, CONFLICT_UPFRONT }

public Result run(Solution solution) {
    List<Block> effective = switch (solution) {
        case NONE -> blocks;
        case FRESHNESS -> fresh(blocks);
        case PROVENANCE -> trusted(blocks);
        case DOMAIN_ISOLATION -> onlyDomain(blocks, "ticket");
        case CONFLICT_UPFRONT -> blocks;
    };

    if (solution == Solution.CONFLICT_UPFRONT) {
        List<Block> conflicting = effective.stream().filter(b -> b.text().contains(keyword)).toList();
        boolean distinct = conflicting.stream().map(b -> valueOf(b.text())).distinct().count() > 1;
        if (distinct) {
            return new Result("检测到冲突：旧记忆说 open，工具结果说 closed；请确认以哪个为准。",
                    false, true, tokens(effective));
        }
    }

    // 确定性"模型"：按出现顺序，第一条含关键词的就是答案
    Optional<Block> first = effective.stream().filter(b -> b.text().contains(keyword)).findFirst();
    String answer = first.map(b -> valueOf(b.text())).orElse("（上下文中没有相关信息）");
    return new Result(answer, answer.equals(truth), false, tokens(effective));
}

/** 一份"被污染"的典型上下文：旧记忆（闲聊域）+ 新工具结果（工单域）。 */
public static ContextIsolation pollutedTicket() {
    Instant now = Instant.now();
    return new ContextIsolation(
            List.of(
                    new Block("chat", "用户闲聊（2026-11-01）", false, now.minus(Duration.ofDays(35)),
                            "SD-001 现在是 open 状态，还在处理"),
                    new Block("ticket", "工单系统工具结果", true, now,
                            "SD-001 现在是 closed 状态，已于 2026-12-05 关闭"),
                    new Block("kb", "知识库", true, now.minus(Duration.ofDays(400)),
                            "工单关闭后 7 天内可重开")),
            "SD-001 现在是什么状态？",
            "SD-001",
            "closed");
}
```

### 4.2 测试

`context/ContextIsolationTest` 共 6 个用例：不处理答错（基线）、时效答对且 token 下降、来源答对、域隔离答对、冲突显式化识别矛盾、直方图能看到两个值。

---

## 5. 逐块拆解

**① 为什么"先说的赢"能代表污染**

因为真模型有**位置偏差**：靠前的信息更容易被引用，尤其在长上下文里。本节把这条偏差固化成"取第一条匹配"——**它放大了污染的后果，但机制是同一个**。

**② 为什么 `FRESHNESS` 的 tokens 最低（22）**

因为它丢了两个块（旧闲聊 + 400 天的 KB）。**省 token 是真的，误伤也是真的**——知识库那条"关闭后 7 天内可重开"是**长期有效**的，被时间过滤误杀。**时效过滤只该用于"状态类"信息。**

**③ 为什么 `PROVENANCE` 花 34 tokens 反而更稳**

因为它**保留了三块中的两块**（工具结果 + KB），只丢不可信来源。**删得少、答案对、知识还在**——这就是"按来源过滤"比"按时间过滤"更通用的原因。

**④ 为什么 `DOMAIN_ISOLATION` 与 `FRESHNESS` 都是 22**

巧合：两者都丢两块（闲聊 + KB）。但机制不同——域隔离**不丢长期知识**，只要它在 `ticket` 域里。**多 Agent 场景里，域隔离比时间过滤更符合语义。**

**⑤ 为什么冲突显式化"正确=false"**

因为它**没有回答**。统计上不该记为"答对"，否则你会误以为"检测到冲突"等于"解决了问题"。**它换来的不是准确率，而是安全性**——正确的是"不猜"。

**⑥ 为什么需要直方图**

因为它是**可监控的污染指标**：同一关键词出现几种值、各几次。上线后这个数突然变大，说明有数据源在写矛盾信息（旧缓存、重复写入、多实例不同步）。

---

## 6. 「故意改坏它」对照实验

### 实验 A：把真相改成 `open`

`NONE` 反而"答对"了——**这不是解法有效，是巧合**。污染实验必须两个方向都成立：改一下真相，看谁的"正确"是碰巧来的。

### 实验 B：去掉 KB 块

`FRESHNESS` 的 22 tokens 不变，但**误伤问题消失**了。误伤是"长期知识恰好不在 7 天内"造成的——**说明时效过滤的正确性依赖数据的时间分布**，而不是逻辑。

### 实验 C：来源标记造假

把闲聊块的 `trusted` 改成 `true`。`PROVENANCE` 立刻答错——**来源过滤的全部安全性建立在"标注不可伪造"上**。这也是为什么工具结果必须由**代码**写进上下文，而不是由模型转述。

---

## 7. 验证与预期输出

```powershell
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.ContextPollutionDemo
```

实测输出（原文，完整）：

```
问题: SD-001 现在是什么状态？
真相: SD-001 = closed（工具结果，最新）
污染: 旧闲聊说 open（35 天前，不可信）

=== 五种处理 ===
NONE               answer=open       correct=false conflict=false tokens=47
FRESHNESS          answer=closed     correct=true  conflict=false tokens=22
PROVENANCE         answer=closed     correct=true  conflict=false tokens=34
DOMAIN_ISOLATION   answer=closed     correct=true  conflict=false tokens=22
CONFLICT_UPFRONT   answer=检测到冲突：旧记忆说 open，工具结果说 closed；请确认以哪个为准。 correct=false conflict=true  tokens=47

=== 冲突直方图（监控用）===
  open     出现 1 次
  closed   出现 1 次

=== 结论 ===
NONE            : 先说的赢 → 答错（这就是「污染」的定义）
FRESHNESS       : 按时间过滤 → 答对，但会误伤长期有效的知识
PROVENANCE      : 按来源过滤 → 答对，成本最低
DOMAIN_ISOLATION: 按域隔离 → 答对，适合多 Agent 场景
CONFLICT_UPFRONT: 检测到两条矛盾 → 不猜，要求澄清（最安全）
```

**四个读数**

| 读数 | 含义 |
|---|---|
| `NONE → open / false` | 污染基线：**不处理就错** |
| `PROVENANCE → 34 tokens` | 最划算：删一块、保知识、答对 |
| `FRESHNESS/DOMAIN → 22` | 省钱但各有权衡（误伤 / 需域标注） |
| `CONFLICT → conflict=true` | 安全但不给答案——**要配澄清流程** |

跑测试：

```
[INFO] Tests run: 6 ... ContextIsolationTest
[INFO] Tests run: 151, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：只做时间过滤，把长期知识也丢了

**现象**：模型能答对"当前状态"，但答不出"关闭后几天内可重开"（那条 400 天前的 KB 被过滤）。

**修法**：**按信息类型分别设时效**——状态类（天级）、流程类（不设或年级）、政策类（版本号而非时间）。别用一个 `cutoff` 切所有块。

### 坑 2：来源标记由模型生成

**现象**：上下文里出现"（来自工单系统）"但实际是模型上一轮编的。

**修法**：来源标记只能由**代码**写入（工具返回值、RAG 命中元数据）。模型转述的内容一律标 `untrusted`。

### 坑 3：没做冲突检测，模型自信地二选一

**现象**：同一工单两个状态，模型随机选一个，答得很有条理。

**修法**：进 prompt 前做**冲突检测**（同实体多值即触发）；触发时不猜，走澄清或按来源优先级裁决（并记录"裁决过"）。

### 坑 4：隔离过度，上下文薄到答不了

**现象**：按域隔离后只剩一条块，用户问"那之前呢"模型无法回答。

**修法**：隔离的是**矛盾源**，不是全部历史；当前域 + 必要的跨域摘要（4.4 的摘要）。

---

## 9. 自检与作业

**Q1：为什么"塞更多上下文"常常降低准确率？**

<details><summary>答案</summary>

因为多了**可错的材料**：矛盾信息、过期状态、无关内容。模型没有"权威性判断"能力，它按表面相关性与位置取用。**上下文是预算，不是越多越好。**

</details>

**Q2：四种解法能不能同时用？**

<details><summary>答案</summary>

能，且推荐组合：**来源过滤（默认）→ 域隔离（多 Agent）→ 冲突检测（兜底）→ 时效过滤（仅状态类）**。顺序很重要：先删不可信，再分域，最后查冲突；如果先做时效，可能把"冲突"本身删掉了——**看不见冲突比看见冲突更危险**。

</details>

**Q3：`CONFLICT_UPFRONT` 不回答，算失败吗？**

<details><summary>答案</summary>

算**未解决**，不算失败。工程上要分开统计：`wrong`（答错）比 `unresolved`（不答）危害大得多。前者让用户基于错误信息行动，后者只是多一步确认。**所以"安全地不答"是进步，不是退步。**

</details>

**动手任务（做到这步算通过）**

把"来源过滤"接进 4.4 的 `ShortTermMemory`：闲聊轮次标 `untrusted`，工具结果标 `trusted`；渲染历史时**只带可信块**，并把丢弃数量记进 `Rendered`。

通过标准：

- `Rendered` 新增 `droppedUntrusted` 字段；
- `mvn test` 断言：含不可信块的会话，渲染后 `keptFact` 仍为 true 且 `droppedUntrusted > 0`；
- 在笔记里写：**闲聊真的该全丢吗？**（提示：用户偏好常在闲聊里出现——所以"不可信"≠"无关"，要用抽取而不是过滤。）

**拓展挑战**

把冲突直方图接成**运行时指标**：每次组装上下文时统计"同实体多值"，超过阈值就告警。然后回答：**阈值该按什么定？**（提示：按实体类型的稳定性——工单状态变化快，部门信息变化慢。）

---

## 10. 本节小结与延伸

**三行回顾**

1. **污染 = 矛盾内容 + 模型会用**：不处理就答错（`open/false` 基线）；机制是"按位置取第一条"。
2. **来源过滤最划算**（34 tokens，保知识、答对）；时效过滤省钱但**只适合状态类信息**（会误伤长期知识）；域隔离适合多 Agent；冲突显式化最安全但**必须配澄清流程**。
3. **组合顺序有讲究**：先删不可信 → 再分域 → 最后查冲突 → 时效只用于状态类。

**延伸阅读**

- Lost in the Middle（位置偏差的经典研究）：<https://arxiv.org/abs/2307.03172>
- 上下文工程综述（含污染与压缩）：<https://www.anthropic.com/engineering/effective-context-engineering-for-ai-agents>
- 多 Agent 上下文隔离的工程实践：<https://langchain-ai.github.io/langgraph/concepts/multi_agent/>

**下一节预告**：4.7 是 M4 收尾——**30 轮长对话压测**。会把 4.3 的拓扑、4.4 的短期记忆、4.5 的长期记忆、4.6 的隔离**一起装进一条链路**，然后看它在第几轮开始崩、崩在哪个环节。这是阶段四的验收。

---

## 修订记录

- 2026-12-06 初稿（实测：NONE 47 tokens 答错 / FRESHNESS 22 答对 / PROVENANCE 34 答对 / DOMAIN 22 答对 / CONFLICT 47 检测冲突；151 个测试）
