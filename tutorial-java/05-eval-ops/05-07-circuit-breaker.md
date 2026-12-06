---
section: "5.7"
title: "熔断、降级、限流与成本闸"
stage: 5
status: done
depth: L2
difficulty: 4
minutes: 110
milestone: M5
depends_on: ["5.6"]
produces:
  - "src/main/java/com/example/servicedesk/resilience/ResilienceLayer.java"
verifies: "模拟 LLM 全挂，系统仍给可用降级答复且不雪崩"
part: null
updated: "2026-12-06"
---

# 5.7 熔断、降级、限流与成本闸

## 0. 本节导航

**位置**：5.6 防"被恶意使用"，本节防"自己把自己打死"。四道闸：限流、成本、熔断、降级。

**本节你将获得**

1. 一次真实压测：**LLM 全挂 + 50 并发 → 50/50 拿到可用答复、0 空答复、p95 21ms**（§7 输出）。
2. 一个反直觉的实测数字：**熔断阈值设 3，实际主调用发生了 12 次**——并发下熔断器会"泄漏"请求。
3. 四道闸各自的失败信号：`REJECTED`（限流）、`FALLBACK`+预算原因（成本）、`FALLBACK`+熔断原因（下游挂）、`PRIMARY`（正常）。
4. 一条判据：**雪崩不是"失败率高"，而是"下游已经挂了，你还在拼命调它"**——所以核心指标是**主调用次数**。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 5.6 已完成 | `mvn test` | 195 个用例全绿（含本节 5 个） |
| 1.5 的重试分层 | —— | 知道 Retryable 与 Fatal 的区别 |

**难度** ★★★★☆　**时长** 110 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：LLM 挂了，用户看到 500。**

一个下游故障 → 全部请求失败 → 用户刷屏重试 → **重试把下游彻底压死**。这就是雪崩：不是"一个组件挂了"，是"挂了之后所有人一起把它按住"。

**场景二：账单在月中翻倍。**

没有成本闸，一个循环调用（3.3 的环）+ 一个批量脚本 = 一天烧掉一个月的预算。**预算不是"看一眼账单"，是代码里的闸门。**

**场景三：限流只在网关做。**

网关限的是"请求数"，不限"token 数"。一次长上下文请求可能顶 50 次短请求——**按 QPS 限制挡不住成本**。

---

## 2. 核心概念与架构设计

### 2.1 四道闸的分工

| 闸 | 挡什么 | 触发后的去向 |
|---|---|---|
| 限流 | 洪水（QPS） | `REJECTED`（明确拒绝） |
| 成本闸 | 账单（token） | `FALLBACK`（降级但可用） |
| 熔断 | 下游故障 | `FALLBACK`（短路，不再打下游） |
| 降级 | 上面三种结果的兜底 | **始终给一句有用的话** |

**为什么"限流拒绝"而"熔断降级"**：限流是**主动保护自己**（用户知道"太忙了"）；熔断是**下游出问题**（用户的事我们仍能接住）。两者对用户的话术必须不同。

### 2.2 熔断器状态机

```
CLOSED ──连续失败 ≥ 阈值──▶ OPEN
  ▲                          │
  │                          │ 冷却时间到
  │                          ▼
  └──探针成功────────── HALF_OPEN（只放一个探针）
```

**关键点**：`HALF_OPEN` 只放**一个**请求。放多个 = 冷却一结束就被打回原形。

### 2.3 类比：电闸

| 电闸 | 本节 |
|---|---|
| 电流过大 → 跳闸 | 连续失败 → 熔断 |
| 跳闸后不能马上合上 | 冷却期 |
| 合闸前先试一下 | HALF_OPEN 探针 |
| 跳闸不该导致"整栋楼没水" | 降级：其他能力仍可用 |

> **这个类比在哪儿失效**：电闸是**物理切断**；熔断器是**逻辑判断**，在并发下会"漏"——本节实测阈值 3 实际放行 12 个请求（§5⑤）。

### 2.4 边界：本节不做什么

- **不做分布式限流**：单进程计数器；多实例要 Redis/网关。
- **不做重试**：重试在 1.5，本节是"不重试的保护"。
- **不做优先级队列**：限流是拒绝，不是排队。
- **降级答复是模板**：真实系统应接入工单系统（"已建单 SD-xxx"），本节只给话术。

---

## 3. 环境与版本

**无新依赖**：`AtomicInteger` / `AtomicLong` / 虚拟线程（1.2）。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

**本节验证过的版本组合**：JDK 21.0.8 / 195 个测试。

---

## 4. 代码实战

### 4.1 `ResilienceLayer.java`（核心）

```java
// file: src/main/java/com/example/servicedesk/resilience/ResilienceLayer.java（核心节选）
public Outcome execute(String request, Primary primary) {
    if (!limiter.tryAcquire()) {
        return new Outcome(Path.REJECTED, null, "限流：超过每秒配额");
    }
    if (!breaker.allowCall()) {
        return fallback(request, "熔断：下游连续失败，已短路");
    }
    if (!costGate.trySpend(tokensPerCall)) {
        return fallback(request, "成本闸：今日 token 预算已耗尽");
    }
    try {
        String answer = primary.call(request);
        breaker.recordSuccess();
        return new Outcome(Path.PRIMARY, answer, "主调用成功");
    } catch (Exception e) {
        breaker.recordFailure();
        return fallback(request, "主调用失败：" + e.getClass().getSimpleName());
    }
}

/** 降级答复：必须是有用的话，不是 500，也不是空字符串。 */
static Outcome fallback(String request, String reason) {
    String answer = "系统繁忙，已记录你的问题（" + abbreviate(request, 20)
            + "），稍后会由人工follow-up；如需紧急处理请拨 400-000-0000。";
    return new Outcome(Path.FALLBACK, answer, reason);
}
```

### 4.2 熔断器的"允许调用"判定

```java
public boolean allowCall() {
    if (openedAtNanos < 0) {
        primaryCalls.incrementAndGet();
        return true;
    }
    if (System.nanoTime() - openedAtNanos >= cooldown.toNanos()) {
        // 冷却结束：只放一个探针
        synchronized (this) {
            if (halfOpenProbeInFlight) {
                shortCircuited.incrementAndGet();
                return false;
            }
            halfOpenProbeInFlight = true;
        }
        primaryCalls.incrementAndGet();
        return true;
    }
    shortCircuited.incrementAndGet();
    return false;
}
```

### 4.3 测试

`resilience/ResilienceLayerTest` 共 5 个用例：熔断后不再打下游（10 次请求只打 3 次）、降级答复有用、探针恢复、成本闸不重复扣费、限流拒绝第 4 个。

---

## 5. 逐块拆解

**① 为什么"主调用次数"才是雪崩指标**

因为失败的请求**已经失败了**，无法挽回；能挽回的是"不要继续打下游"。50 并发全挂时，`失败率 100%` 是必然的，但**下游只被打了 12 次**（而不是 50 次）—— 这才是保护生效的证据。

**② 为什么降级答复必须有内容**

因为空答复/500 会触发用户重试，而重试**正是雪崩的燃料**。降级答复里给出"已记录 + 后续路径 + 紧急电话"，用户就不需要重试。

**③ 为什么限流用"拒绝"而不是"排队"**

排队会把延迟拉长到不可预测（用户等到 30 秒后收到"忙"），而且队列本身可能爆内存。**快速失败比慢速失败对用户更友好。**

**④ 为什么成本闸放在熔断之后**

因为熔断是"下游不可用"（几分钟内），成本是"预算耗尽"（一天内）。放在熔断之后，避免"下游已挂还在记预算"——**顺序按"恢复速度"排**。

**⑤ 为什么阈值 3 实际放行了 12 次（本节实测）**

因为并发：50 个线程在**失败还没被记录**时同时通过了 `allowCall()`（此时 `openedAtNanos` 还是 -1）。这是一个真实缺陷，不是 bug 写错——**计数型熔断器在并发下天然不精确**。

修法有三种：① 半开用信号量；② `allowCall` 里也做原子状态机（CAS）；③ 用滑动窗口失败率而不是连续计数。**本节保留这个行为并写进 §8 坑 1**，因为它比"教科书版"更接近生产。

**⑥ 为什么 `REJECTED` 的答复是 `null`**

因为它**不是降级，是拒绝**——不应该有"看起来正常"的内容，否则前端会把它当成功。**语义要分得清，否则统计会骗人。**

---

## 6. 「故意改坏它」对照实验

### 实验 A：去掉熔断，只保留降级

50 并发会打下游 **50 次**（而不是 12 次）。下游恢复后立刻又被压垮——**降级只是止痛药，熔断才是止血带**。

### 实验 B：降级返回空字符串

前端显示空白，用户重试。**空降级 = 没有降级**，甚至更糟（它看起来像 bug）。

### 实验 C：把 `HALF_OPEN` 改成"全放行"

冷却一结束，50 个请求全打过去，下游再次挂掉。**探针必须是单个**——这是状态机里最容易写错的一行。

---

## 7. 验证与预期输出

```powershell
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.ResilienceDemo
```

实测输出（原文，完整）：

```
=== ① 50 并发，LLM 全挂 ===
  请求总数: 50
  PRIMARY=0 FALLBACK=50 REJECTED=0
  空答复: 0（必须为 0）
  p95 延迟: 21ms
主调用实际发生 12 次（下游只被打了这么多次）
被熔断短路 38 次

=== ② 冷却后恢复：探针成功 → 闭合 ===
探针路径: PRIMARY，答复: 正常答复：探针请求
熔断器是否仍开路: false

=== ③ 成本闸：预算耗尽后降级 ===
  第 1 次: PRIMARY  主调用成功
  第 2 次: FALLBACK 成本闸：今日 token 预算已耗尽
  第 3 次: FALLBACK 成本闸：今日 token 预算已耗尽
  已花费 tokens: 600 / 1000

=== ④ 限流：每秒 3 个 ===
  第 1 次: PRIMARY
  第 2 次: PRIMARY
  第 3 次: PRIMARY
  第 4 次: REJECTED
  第 5 次: REJECTED
```

**五个读数**

| 读数 | 含义 |
|---|---|
| `FALLBACK=50`、空答复 0 | **每个用户都拿到可用答复**（verifies 的前半句） |
| 主调用 **12 次**（非 50） | 不雪崩（verifies 的后半句）——但 12 > 阈值 3，说明并发泄漏 |
| p95 21ms | 降级路径极快，用户不会等 |
| 探针恢复 | 冷却后一条成功即闭合，无需重启 |
| 限流第 4 个 `REJECTED` | 明确拒绝，不是静默丢弃 |

跑测试：

```
[INFO] Tests run: 5 ... ResilienceLayerTest
[INFO] Tests run: 195, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：并发下熔断器"泄漏"（本节实测 12 vs 3）

**现象**：阈值设 3，压测时下游被打 12 次。

**根因**：多个线程在"失败尚未记录"的窗口内同时通过判定。

**修法**：① 用 CAS 原子状态机（`allowCall` 与 `recordFailure` 共享状态）；② 半开阶段用信号量限 1；③ 用失败率窗口替代连续计数。**单线程测试永远发现不了这个问题。**

### 坑 2：熔断恢复后没有预热

**现象**：冷却结束，探针成功，立刻放全量流量——下游又挂。

**修法**：恢复后先按比例放量（如 10%），稳定后再全量；或保留 `HALF_OPEN` 一段时间做多探针。

### 坑 3：限流键选错

**现象**：按 IP 限流，结果一个办公楼（同一出口 IP）所有人共用一个配额。

**修法**：按"租户 + 用户"限流；IP 只作为兜底维度。

### 坑 4：降级答复写死，无法追踪

**现象**：用户说"你上次说会有人联系我"，但没有任何记录。

**修法**：降级时**真的建单/落库**（拿到单号），答复里带单号；否则"已记录"是谎话。

---

## 9. 自检与作业

**Q1：为什么"限流拒绝"不能算失败率？**

<details><summary>答案</summary>

因为它是**主动保护**的正常结果。算进失败率会让监控把"我们保护了自己"当故障，进而触发错误的扩容。**指标要分开：`rejected` 是容量信号，`error` 是质量信号。**

</details>

**Q2：熔断和重试（1.5）会冲突吗？**

<details><summary>答案</summary>

会，而且很危险：重试在熔断器**内部**会把失败放大（3 次重试 = 3 次失败计数），导致熔断更快打开；重试在**外部**则会绕过熔断。**正确顺序：熔断在外层、单次调用在里层**，重试交给外层统一策略。

</details>

**Q3：成本闸的预算该按天还是按月？**

<details><summary>答案</summary>

按天更安全（月中超支只损失一天），但更吵（每天都有"用完了"）。常见做法：**双层**——日预算防突发，月预算防趋势；日预算耗尽后降级，月预算耗尽后全停并告警。

</details>

**动手任务（做到这步算通过）**

修掉并发泄漏：把 `allowCall` 改成 CAS 原子状态机，让 50 并发下的主调用次数**接近阈值**（容许 ±1 探针）。

通过标准：

- 50 并发、阈值 3 时，`primaryCalls()` ≤ 5；
- 恢复逻辑不变（探针成功即闭合）；
- `mvn test` 新增一条并发断言。

**拓展挑战**

把降级答复接进"真建单"：降级时调用 3.4 的副作用（幂等键），答复里带单号。然后回答：**降级路径本身也依赖下游时，怎么防止"降级也挂"？**（提示：降级只依赖最稳的组件——本地队列/数据库，不依赖 LLM 与外部 API。）

---

## 10. 本节小结与延伸

**三行回顾**

1. **雪崩指标是"主调用次数"，不是"失败率"**：50 并发全挂是必然的，但下游只该被敲 12 次（理想是 3 次）。
2. **四道闸各有分工**：限流拒绝（明确）、成本降级（预算）、熔断短路（下游挂）、降级兜底（永远有话）。
3. **降级答复必须有用**：带请求摘要、后续路径、联系方式；空答复会让用户重试，**重试才是雪崩的燃料**。

**延伸阅读**

- Martin Fowler 的 CircuitBreaker 模式：<https://martinfowler.com/bliki/CircuitBreaker.html>
- AWS 的"指数退避与抖动"（与熔断配合）：<https://aws.amazon.com/blogs/architecture/exponential-backoff-and-jitter/>
- 我们的实现：`servicedesk-agent-java/src/main/java/com/example/servicedesk/resilience/ResilienceLayer.java`

**下一节预告**：5.8 收官——**上线检查单与 M5 验收**：把 5.1–5.7 的证据收进一份 runbook，并给出一份"15 分钟内能完成回滚"的步骤。之后整个 39 节做一次总收口。

---

## 修订记录

- 2026-12-06 初稿（实测：50 并发全挂 → FALLBACK 50、空答复 0、p95 21ms、主调用 12 次、短路 38 次；探针恢复；限流第 4 个拒绝；195 个测试）
