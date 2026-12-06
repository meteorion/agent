---
section: "4.5"
title: "双层记忆（二）：长期语义 + 情景记忆与遗忘"
stage: 4
status: done
depth: L2
difficulty: 4
minutes: 110
milestone: M4
depends_on: ["4.4"]
produces:
  - "src/main/java/com/example/servicedesk/memory/LongTermMemory.java"
verifies: "第二次会话主动想起上次偏好，且能删掉一条错误记忆"
part: null
updated: "2026-12-06"
---

# 4.5 双层记忆（二）：长期语义 + 情景记忆与遗忘

## 0. 本节导航

**位置**：4.4 只管"这一次会话"。本节跨会话：**下次再来，记得你是谁、偏好什么、上次做过什么**——以及**怎么忘掉**。

**本节你将获得**

1. 一次"两次会话"的实测：会话 2 **不看历史**，仅靠长期记忆答出"偏好邮件通知，不要电话"（§7 输出）。
2. 两类记忆的**合并规则不同**：语义记忆（偏好/事实）**覆盖**；情景记忆（发生过什么）**追加 + 过期**。
3. **遗忘的三条通路**：用户要求删除、记错了要纠错、情景自然过期——三者缺一，记忆就会变成污染源。
4. 一条召回纪律：**分数为 0 的条目绝不返回**（宁可少想起来，也别想起无关的）。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 4.4 已完成 | `mvn test` | 145 个用例全绿（含本节 5 个） |
| 3.2 的 reducer 概念 | —— | 知道"覆盖 vs 追加" |

**难度** ★★★★☆　**时长** 110 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：每次都让用户重说偏好。**

"我不要电话通知"这句话，用户说了七次。**短期记忆帮不了你**——它在会话结束时就被清了。要么每次都问，要么存下来。

**场景二：记错了，还改不掉。**

系统记成"张三是财务部"，实际是研发部。你只能加一条新记忆，**两条同时存在**，召回时随机命中一条。**没有覆盖规则 = 记忆自相矛盾。**

**场景三：三年前的流程还在被推荐。**

情景记忆（"当时是这么处理的"）没有过期，2023 年的临时方案在 2026 年被当成标准流程推荐给用户。**记住而不遗忘，比不记更危险。**

---

## 2. 核心概念与架构设计

### 2.1 类比：客户档案 vs 工单历史

| | 客户档案（语义） | 工单历史（情景） |
|---|---|---|
| 内容 | 偏好、部门、联系方式 | 某天做了什么、谁批的 |
| 变更方式 | **覆盖**（改了就改） | **追加**（发生过就是发生过） |
| 过期 | 一般不（除非用户改） | 会（旧事件失去参考价值） |
| 查询 | 按主体精确取 | 按关键词/时间召回 |

> **这个类比在哪儿失效**：档案员会判断"这条该不该归档"；**你的系统不会**。所以"该不该记"必须由**写入路径**决定（本节：`rememberFact` vs `rememberEvent` 两个入口），而不是把所有东西扔进一个池子。

### 2.2 两次会话的时序

```
会话 1（有短期历史）                      会话 2（新的进程，没有历史）
  user: 我不要电话通知                       user: 通知方式还是老样子
        │                                        │
        ▼                                        ▼
  rememberFact("zhang.san", "偏好邮件")     fact("zhang.san") → "偏好邮件"
        │                                        │
        ▼                                        ▼
  写入长期存储                        prompt 里带上「已知偏好：邮件通知」
```

**关键点**：会话 2 **没有任何短期上下文**，它靠的是**主体键**（`zhang.san`）从长期存储里取。

### 2.3 两类记忆的规则对比

| | 语义（SEMANTIC） | 情景（EPISODIC） |
|---|---|---|
| 主键 | `subject`（同主体唯一） | 随机 id（每次一条） |
| 合并 | **覆盖** | **追加** |
| TTL | 通常无（或很长） | 有（如 90 天） |
| 召回 | 按 subject 精确取 | 关键词打分 |
| 删除 | 支持 | 支持 |

### 2.4 遗忘的三条通路

| 通路 | 触发 | 为什么必须有 |
|---|---|---|
| 用户删除 | 用户说"删掉我的记录" | 合规（被遗忘权）、信任 |
| 纠错覆盖 | 发现记错了 | 记忆自相矛盾比没有记忆更糟 |
| TTL 过期 | 时间到了 | 旧情景会误导（临时方案 ≠ 标准流程） |

**三者缺一**：没有删除权 → 用户无法纠正；没有覆盖 → 冲突；没有过期 → 越来越吵。

---

## 3. 环境与版本

**无新依赖**。存储用 `LinkedHashMap`（演示）；生产换 Redis/DB，接口不变。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

**本节验证过的版本组合**：JDK 21.0.8 / 145 个测试。

---

## 4. 代码实战

### 4.1 `LongTermMemory.java`（核心）

```java
// file: src/main/java/com/example/servicedesk/memory/LongTermMemory.java（核心节选）
public enum Kind { SEMANTIC, EPISODIC }

public record Entry(
        String id, Kind kind, String subject, String text, Instant createdAt, Duration ttl) {
    boolean expired(Instant now) {
        return ttl != null && createdAt.plus(ttl).isBefore(now);
    }
}

/** 记住一个偏好/事实：同 subject 覆盖。 */
public Entry rememberFact(String subject, String text, Duration ttl) {
    String id = semanticKey(subject);
    Entry entry = new Entry(id, Kind.SEMANTIC, subject, text, Instant.now(), ttl);
    byId.put(id, entry);
    return entry;
}

/** 记住一个事件：追加，可带 TTL。 */
public Entry rememberEvent(String subject, String text, Duration ttl) {
    String id = "episodic:" + UUID.randomUUID().toString().substring(0, 8);
    Entry entry = new Entry(id, Kind.EPISODIC, subject, text, Instant.now(), ttl);
    byId.put(id, entry);
    return entry;
}

/** 忘记：按 id 删除。删除权是记忆系统的一等公民。 */
public boolean forget(String id) {
    return byId.remove(id) != null;
}

/** 惰性过期：查询前清掉过期的情景记忆。 */
public int expire(Instant now) {
    int before = byId.size();
    byId.entrySet().removeIf(e -> e.getValue().expired(now));
    return before - byId.size();
}

/** 召回：关键词重叠打分，分数为 0 的不返回。 */
public List<Recall> recall(String query, Instant now, int limit) {
    expire(now);
    String q = query.toLowerCase(Locale.ROOT);
    List<Recall> hits = new ArrayList<>();
    for (Entry entry : byId.values()) {
        int score = overlap(q, entry.text().toLowerCase(Locale.ROOT))
                + (q.contains(entry.subject().toLowerCase(Locale.ROOT)) ? 2 : 0);
        if (score > 0) {
            hits.add(new Recall(entry, score));
        }
    }
    hits.sort((a, b) -> Integer.compare(b.score(), a.score()));
    return hits.size() <= limit ? List.copyOf(hits) : List.copyOf(hits.subList(0, limit));
}
```

### 4.2 测试

`memory/LongTermMemoryTest` 共 5 个用例：跨会话想起偏好、偏好覆盖不重复、情景可召回、删除后不再命中、过期只清情景（语义不受影响）。

---

## 5. 逐块拆解

**① 为什么语义记忆用 subject 当主键**

因为"偏好"是**关于某个实体的事实**，同一实体只能有一个当前值。用 `subject` 做主键，天然实现"覆盖"——**数据结构决定了合并语义**（3.2 的 reducer 思想在存储层复现）。

**② 为什么情景记忆不能覆盖**

因为"发生过"是**事实集合**，不是"当前值"。2026-12-01 重置过、2026-12-02 又重置过，两条都真实。**用覆盖会把历史压成一条，审计直接失效。**

**③ 为什么用"惰性过期"而不是定时任务**

因为查询时顺手清理，**实现简单且一致**（不会出现"已过期但还没被清"的窗口）。代价是：长期不查的脏数据会一直躺着。生产里两者结合：惰性 + 定期巡检。

**④ 为什么召回要设"分数 > 0"的门槛**

因为**想起无关的事比想不起来更糟**。用户问"VPN 重置"，你还想起"账单争议"，模型就会把两件事混在一起答（4.6 的污染从这里开始）。**门槛是质量控制，不是优化。**

**⑤ 为什么删除要按 id，而不是按"内容匹配"**

因为内容可能有多条相似。按 id 删除**精确、可审计**（"我删了这条"），按内容删容易误伤或漏删。用户界面里展示记忆时，要把 id 一起给出。

**⑥ 为什么 `subject` 参与打分（+2）**

因为"关于这个人"的记忆，在问这个人相关问题时更可能相关。这是**廉价但有效**的领域偏置，比纯文本相似更贴业务。

---

## 6. 「故意改坏它」对照实验

### 实验 A：语义记忆改用追加

两次写入"偏好邮件"与"改为短信"，得到两条。`fact("zhang.san")` 取到哪条**取决于插入顺序**——今天对、明天错。**这就是"记忆自相矛盾"的代码形态。**

### 实验 B：情景记忆不设 TTL

2025-01-01 的"临时方案：先重启试试"在 2026 年仍被召回。**用户得到的是过期建议**，而系统"记得很清楚"。

### 实验 C：召回不设门槛

```java
if (true) { hits.add(...); }   // 去掉 score > 0
```

任何查询都召回全部记忆，prompt 里塞满无关内容。**这不是记忆，是污染源**（4.6 会量化它的代价）。

---

## 7. 验证与预期输出

```powershell
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.LongTermMemoryDemo
```

实测输出（原文，完整）：

```
=== 会话 1：首次来，说出偏好与一次操作 ===
语义记忆: 1
情景记忆: 1

=== 会话 2（新进程）：不看历史，靠长期记忆回答 ===
想起偏好: 偏好邮件通知，不要电话
  [2] EPISODIC → 2026-12-01 重置过 VPN 密码，审批人 li.si

=== 偏好变更：同主体覆盖，不产生第二条 ===
语义记忆条数: 1（仍为 1）
当前偏好: 改为短信通知

=== 遗忘：用户要求删掉那次重置记录 ===
删除成功: true，剩余条数: 1
再召回「上次 VPN 重置」: 0 条

=== 过期：情景记忆超过 TTL 自动消失 ===
清理条数: 1，剩余: 0
```

**四个读数**

| 读数 | 含义 |
|---|---|
| 会话 2 想起偏好 | **跨会话**生效，不依赖短期历史 |
| 偏好变更后条数仍为 1 | 语义记忆是**覆盖**，不是追加 |
| 删除后召回 0 条 | 遗忘**真的生效**（不是标记位） |
| 过期清理 1 条 | TTL 只作用于情景，语义保留 |

跑测试：

```
[INFO] Tests run: 5 ... LongTermMemoryTest
[INFO] Tests run: 145, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：只有写入路径，没有删除路径

**现象**：用户要求"删掉我的记录"，工程团队只能说"我们在库里删一下"（手工 SQL）。

**根因**：删除没有做成一等 API。

**修法**：`forget(id)` 与写入同级；前端提供"记忆管理"页；删除要留审计（谁删的、什么时候）。

### 坑 2：语义与情景混存一张表

**现象**：偏好被追加了十几次，召回时十条互相矛盾的"偏好"。

**根因**：一张表只能有一种合并规则。

**修法**：两类分开存（不同表/不同 key 前缀），各自遵守自己的合并规则。

### 坑 3：召回结果没有"来源与时间"

**现象**：用户问"你凭什么说我偏好电话"，系统答不上来。

**根因**：召回只返回文本，没有 `createdAt` / 来源（哪次会话、谁说的）。

**修法**：召回结果带元数据（本节 `Entry` 已有 `createdAt`）；前端能展示"这条记于 2026-12-01"。

### 坑 4：记忆里存了敏感信息却没加密

**现象**：长期记忆库里出现身份证号、手机号明文。

**根因**：把"用户说了什么"原样存下。

**修法**：写入前做 PII 过滤（5.6 的护栏前置到记忆层）；敏感字段只存引用或脱敏值。

---

## 9. 自检与作业

**Q1：为什么语义记忆可以不设 TTL，情景记忆必须设？**

<details><summary>答案</summary>

语义是**当前状态**（偏好、部门），只有"变了"才需要更新，不会"自然过期"；情景是**历史事件**，其参考价值随时间衰减（三年前的临时方案不该再被推荐）。**过期的语义记忆会自相矛盾，过期的情景记忆只是过时。**

</details>

**Q2：用户说"你记错了"，系统该怎么处理？**

<details><summary>答案</summary>

走**纠错覆盖**：找到对应记忆（按 id 或内容），用新事实覆盖旧的（语义）或标记旧事件作废（情景），并记录"谁在什么时候纠错"。**不要只追加一条新记忆**——那会留下矛盾。

</details>

**Q3：长期记忆要不要做向量检索？**

<details><summary>答案</summary>

条目多了（上百条）需要；本节用关键词是因为**条目少且要可断言**。向量检索解决"说法不同但意思相同"，代价是**不可解释**（为什么召回了这条？）。生产常见组合：关键词召回打底 + 向量补充。

</details>

**动手任务（做到这步算通过）**

给 `Entry` 加 `source`（来自哪次会话/哪条消息）与 `confidence`（0–1），并让召回结果按 `score × confidence` 排序。

通过标准：

- 两条同样命中的记忆，`confidence` 高的排前面；
- `mvn test` 断言排序；
- 在笔记里写：**低 confidence 的记忆该不该直接丢弃？**（提示：可以保留但降权；直接丢会丢掉"可能有用"的线索。）

**拓展挑战**

实现"**纠错合并**"：当用户说"不对，是研发部"时，找到最可能的旧记忆（关键词最高分），用新值覆盖并保留一条"纠错记录"（谁、何时、旧值）。

然后回答：**纠错记录本身算语义还是情景？**（提示：它是情景——"发生过一次纠正"；但纠错后的值进入语义。）

---

## 10. 本节小结与延伸

**三行回顾**

1. **两类记忆、两套规则**：语义（偏好/事实）按 subject **覆盖**，情景（事件）**追加 + TTL**；混用一张表必然自相矛盾。
2. **遗忘是一等公民**：用户删除、纠错覆盖、TTL 过期，三条缺一不可。**只能记住不能忘的系统，最终会变成污染源。**
3. **召回要有门槛**：分数为 0 不返回；宁可少想起来，也别想起无关的（4.6 会量化这句话）。

**延伸阅读**

- 记忆的类型学（语义/情景/程序性）与 Agent 记忆综述：<https://arxiv.org/abs/2404.13501>
- 生成式 Agents 的记忆流与反思（Generative Agents 论文）：<https://arxiv.org/abs/2304.03442>
- 被遗忘权与数据删除的工程实现：<https://gdpr-info.eu/art-17-gdpr/>

**下一节预告**：4.6 把 4.4/4.5 的"少想起来"变成可量化的实验——**上下文污染**：当记忆召回错了、工具结果过期了、多个 Agent 的上下文串了，模型答对的概率会掉多少？四种解法各能拉回多少？

---

## 修订记录

- 2026-12-06 初稿（实测：会话 2 想起偏好、偏好覆盖仍 1 条、删除后召回 0、过期清 1 条；145 个测试）
