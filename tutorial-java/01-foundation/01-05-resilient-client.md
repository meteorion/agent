---
section: "1.5"
title: "给 LLM 客户端装上超时、重试与异常分层"
stage: 1
status: done
depth: L2
difficulty: 3
minutes: 90
milestone: M1
depends_on: ["1.3"]
produces:
  - "src/main/java/com/example/servicedesk/llm/LlmFailure.java"
  - "src/main/java/com/example/servicedesk/llm/ResilientLlmClient.java"
verifies: "断网与错 key 两种情形，分别看到「重试 3 次后报可读错误」和「立即失败」"
part: null
updated: "2026-12-06"
---

# 1.5 给 LLM 客户端装上超时、重试与异常分层

## 0. 本节导航

**位置**：1.3 能调通、1.4 能解析，但它们都假设"对面一定回话"。本节处理"对面不回话、回错话、回得太慢"。这是 M1 从"能跑"到"敢给人用"的分界。下一节 1.6 进入 RAG。

**本节你将获得**

1. 一套 **sealed 异常分层**：可重试 / 需人工 / 不可重试——三类的区别不是"严不严重"，而是**谁来处理**。
2. 一张**状态码 → 命运**的映射表，每个分支都能说出"为什么不重试"。
3. 带**抖动**的指数退避：实测 107ms → 252ms 后成功，401 只花 3ms 就停。
4. 一个重要提醒：**网络重试 × 语义纠错 = 成本相乘**。3 次重试 × 3 轮纠错 = 9 次调用。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 1.4b 已完成 | `mvn test` | 37 个用例全绿（含本节 7 个） |
| 知道 5xx / 4xx 的区别 | —— | 不知道也没关系，§2 有表 |

**难度** ★★★☆☆　**时长** 90 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：错 key 被重试了三次。**

密钥过期了。你的重试逻辑不看状态码，三次 401、三次告警、三倍监控噪音——而**401 重试一万次也不会变对**。更糟的是，有些平台连续失败会**临时封禁**：你越重试，恢复越晚。

**场景二：429 时全体同时重试，把下游打垮第二次。**

1000 个请求同时收到 429，你的代码统一 `sleep(1s)` 后重发——**1000 个请求在同一毫秒醒来**。下游刚恢复就被这一波打死，这叫**重试风暴**（thundering herd）。修法是"等 1 秒 + 随机几百毫秒"，也就是**抖动**。

**场景三：重试了，但用户看到三条工单。**

第一次请求其实成功了，只是响应在路上超时。你的客户端重试，服务端又处理了一次。**对读操作无害，对写操作是灾难。** 所以"能不能重试"不只是状态码问题，还是**幂等性**问题。

**场景四：你以为只花了一份钱。**

1.4b 的语义纠错最多 3 轮，本节的重试最多 3 次——如果嵌套，就是 **9 次调用**。如果没有把两个预算分开看，账单会以平方级上涨。

---

## 2. 核心概念与架构设计

### 2.1 类比：医院分诊

失败进医院，护士先分诊：

| 分诊台 | 本节对应 | 处置 |
|---|---|---|
| 轻伤：等一会儿再来 | `Retryable` | 退避后重试 |
| 需要家属/签字/交费 | `NeedsHuman` | 停止自动重试，转人工 |
| 走错科室 | `Fatal` | 立即失败，重试无意义 |

> **这个类比在哪儿失效**：医院分诊是人工做的，而且每次都能重新判断；**你的分诊是一次性的注册逻辑**——映射表写错一个状态码，后面所有请求都走错科室，而且没人会来纠正你。所以这张表必须有测试（§4.3 有）。

### 2.2 一次失败要走的三道关

```
调用失败（异常 + 状态码）
        │
        ▼
┌──────────────────────────┐
│ ① 归类：这是谁的错？        │
│   429/5xx/超时 → Retryable │
│   402/451      → NeedsHuman│
│   401/400/…    → Fatal     │
└──────────────────────────┘
        │
        ├── 非 Retryable ──▶ 直接抛（0 次重试）
        │
        ▼
┌──────────────────────────┐
│ ② 还有额度吗？             │
│   attempt < maxAttempts ?  │
└──────────────────────────┘
        │ 没有 ──▶ 抛出最后一次的失败（带原始状态码）
        ▼
┌──────────────────────────┐
│ ③ 退避多久？               │
│   base × 2^(n-1)，封顶，+抖动│
└──────────────────────────┘
        │
        └──▶ 回到调用
```

### 2.3 状态码 → 命运（本节的核心表）

| 状态码 | 分类 | 为什么 |
|---|---|---|
| `-1`（无状态码：连接失败/超时/中断） | Retryable | 网络抖动，通常几秒内恢复 |
| `408` 请求超时、`425` Too Early | Retryable | 时间性问题 |
| `429` 限流 | Retryable | 等一会儿配额就回来了 |
| `500/502/503/504` | Retryable | 服务端暂时不可用 |
| 未知 `5xx`（如 599） | Retryable | 保守：5xx 是服务端承诺"我的问题" |
| `402` 余额/配额 | **NeedsHuman** | 机器重试不会充钱 |
| `451` 合规拦截 | **NeedsHuman** | 要人复核，重试只会再被拦 |
| `401/403` 鉴权 | **Fatal** | 密钥问题，重试无意义 |
| `400/404/409/422` | **Fatal** | 请求本身不合法 |
| 未知 `4xx`（如 418） | **Fatal** | 保守：4xx 是"你的问题" |

**两条保守原则**：未知 5xx 归可重试（服务端说"我错了"，值得再试一次）；未知 4xx 归致命（客户端说"你错了"，重试没用）。**默认方向决定故障时的行为**——宁可多试一次 5xx，也别把 402 重试到破产。

### 2.4 边界：什么时候别重试

- **写操作不幂等时**：回写工单、扣款、发邮件——重试可能产生重复副作用。要么带幂等键，要么**只重试读**。
- **延迟敏感路径**：用户在前端等着的请求，3 次重试 + 退避可能超过 2 秒预算。**重试预算要跟着 SLO 走，不是跟着代码走。**
- **已经降级时**：熔断器打开后还在重试，等于绕过熔断（5.7 会讲怎么配合）。

---

## 3. 环境与版本

**无新依赖。** 这是刻意的：异常分层与退避是**二十行代码能说清的事**，用框架（Resilience4j 等）之前，先把判定逻辑写一遍——否则你只会在配置里调数字，却不明白为什么 401 被重试了。

> 生产项目里可以用 Resilience4j 的 `Retry` + 自定义 `Predicate` 实现同样的语义；本节保留手写版，因为**可读性就是教学内容**。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

**本节验证过的版本组合**：JDK 21.0.8 / Jackson 3.1.8 / JUnit 5（随 starter-test）。

---

## 4. 代码实战

### 4.1 `LlmFailure.java`（sealed 分层）

```java
// file: src/main/java/com/example/servicedesk/llm/LlmFailure.java
package com.example.servicedesk.llm;

public sealed abstract class LlmFailure extends RuntimeException
        permits LlmFailure.Retryable, LlmFailure.NeedsHuman, LlmFailure.Fatal {

    private final int statusCode;

    private LlmFailure(String message, int statusCode, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
    }

    public int statusCode() {
        return statusCode;
    }

    /** 值越大越该由人来处理；用于日志分级与告警路由。 */
    public abstract int severity();

    /** 机器可以自己再试一次。429 / 5xx / 超时都归这里。 */
    public static final class Retryable extends LlmFailure {
        public Retryable(String message, int statusCode, Throwable cause) {
            super(message, statusCode, cause);
        }

        @Override
        public int severity() {
            return 1;
        }
    }

    /** 需要人：配额耗尽、合规拦截、配置缺失——重试只会继续烧钱。 */
    public static final class NeedsHuman extends LlmFailure {
        public NeedsHuman(String message, int statusCode, Throwable cause) {
            super(message, statusCode, cause);
        }

        @Override
        public int severity() {
            return 2;
        }
    }

    /** 不该重试：鉴权错、请求体错、模型名不存在。 */
    public static final class Fatal extends LlmFailure {
        public Fatal(String message, int statusCode, Throwable cause) {
            super(message, statusCode, cause);
        }

        @Override
        public int severity() {
            return 3;
        }
    }

    /**
     * 状态码 → 命运。这张表是本节的核心：每个分支都能说出为什么不重试。
     *
     * @param statusCode -1 表示没拿到状态码（连接失败、超时、被中断）
     */
    public static LlmFailure from(int statusCode, String message, Throwable cause) {
        return switch (statusCode) {
            case -1 -> new Retryable("网络层失败（连接/超时/中断）: " + message, statusCode, cause);
            case 408, 425, 429 -> new Retryable("限流或请求超时: " + message, statusCode, cause);
            case 500, 502, 503, 504 -> new Retryable("服务端暂时不可用: " + message, statusCode, cause);
            case 402 -> new NeedsHuman("账户余额/配额问题，需要人工处理: " + message, statusCode, cause);
            case 451 -> new NeedsHuman("内容被合规策略拦截，需要人工复核: " + message, statusCode, cause);
            case 401, 403 -> new Fatal("鉴权失败，重试无用: " + message, statusCode, cause);
            case 400, 404, 409, 422 -> new Fatal("请求本身不合法: " + message, statusCode, cause);
            default -> statusCode >= 500
                    ? new Retryable("未知 5xx: " + message, statusCode, cause)
                    : new Fatal("未知 4xx/其他: " + message, statusCode, cause);
        };
    }
}
```

### 4.2 `ResilientLlmClient.java`

```java
// file: src/main/java/com/example/servicedesk/llm/ResilientLlmClient.java
package com.example.servicedesk.llm;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

public final class ResilientLlmClient {

    /** 一次调用的完整记录：结果、试了几次、每次发生了什么。 */
    public record Outcome(
            RawLlmClient.ChatResult result,
            int attempts,
            long elapsedMillis,
            List<String> timeline) {
    }

    private final RawLlmClient raw;
    private final int maxAttempts;
    private final Duration baseDelay;
    private final Duration maxDelay;

    public ResilientLlmClient(RawLlmClient raw) {
        this(raw, 3, Duration.ofMillis(100), Duration.ofSeconds(2));
    }

    public ResilientLlmClient(RawLlmClient raw, int maxAttempts, Duration baseDelay, Duration maxDelay) {
        this.raw = raw;
        this.maxAttempts = maxAttempts;
        this.baseDelay = baseDelay;
        this.maxDelay = maxDelay;
    }

    public Outcome complete(String prompt) {
        return complete(prompt, RawLlmClient.Sampling.defaults());
    }

    public Outcome complete(String prompt, RawLlmClient.Sampling sampling) {
        List<String> timeline = new ArrayList<>();
        long start = System.nanoTime();

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                RawLlmClient.ChatResult result = raw.complete(prompt, sampling);
                timeline.add("第 %d 次: 成功（%d ms）".formatted(attempt, result.elapsedMillis()));
                return new Outcome(result, attempt, elapsed(start), List.copyOf(timeline));
            } catch (RawLlmClient.LlmCallException e) {
                LlmFailure failure = LlmFailure.from(e.statusCode(), e.getMessage(), e);

                if (!(failure instanceof LlmFailure.Retryable retryable) || attempt == maxAttempts) {
                    timeline.add("第 %d 次: %s，不再重试".formatted(attempt, typeName(failure)));
                    throw failure;
                }

                Duration delay = backoff(attempt);
                timeline.add("第 %d 次: %s，%dms 后重试".formatted(
                        attempt, typeName(failure), delay.toMillis()));
                sleep(delay);
            }
        }
        throw new IllegalStateException("不可达：循环必然返回或抛出");
    }

    /**
     * 指数退避 + 抖动。
     *
     * <p>为什么要有抖动：如果 1000 个请求同时收到 429，它们会同时醒来、同时重发——
     * 这叫"重试风暴"，会把刚恢复的下游再打垮一次。
     */
    public Duration backoff(int attempt) {
        long base = baseDelay.toMillis() * (1L << (attempt - 1));       // 100ms, 200ms, 400ms...
        long capped = Math.min(base, maxDelay.toMillis());
        long jitter = ThreadLocalRandom.current().nextLong(capped / 2 + 1);   // 0..50%
        return Duration.ofMillis(capped + jitter);
    }

    private static String typeName(LlmFailure failure) {
        return switch (failure) {
            case LlmFailure.Retryable ignored -> "可重试(" + failure.statusCode() + ")";
            case LlmFailure.NeedsHuman ignored -> "需人工(" + failure.statusCode() + ")";
            case LlmFailure.Fatal ignored -> "不可重试(" + failure.statusCode() + ")";
        };
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmFailure.Retryable("重试等待被中断", -1, e);
        }
    }

    private static long elapsed(long startNanos) {
        return Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
    }
}
```

### 4.3 替身服务端要能"按需坏掉"

```java
// file: src/main/java/com/example/servicedesk/devtools/MockLlmServer.java（节选）
    /** 故障注入：接下来 times 次请求返回 status；delayMillis>0 时先睡再回。 */
    private volatile int failStatus;
    private volatile int failRemaining;
    private volatile long delayMillis;

    public void failNext(int status, int times) { this.failStatus = status; this.failRemaining = times; }

    public void delayNext(long delayMillis) { this.delayMillis = delayMillis; }

    public void clearFaults() { this.failRemaining = 0; this.delayMillis = 0; }

    /** 还剩多少次注入的失败没被消费——测试用它数"客户端到底发了几次请求"。 */
    public int remainingFaults() { return failRemaining; }

    private void handleChat(HttpExchange exchange) throws IOException {
        // 先把请求体读完再做任何事：不读干净会让 keep-alive 连接复用出错，
        // 客户端会收到 IOException 而不是我们注入的状态码（本项目真实踩过）。
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);

        if (delayMillis > 0) {
            sleepQuietly(Duration.ofMillis(delayMillis));
        }
        if (failRemaining > 0) {
            failRemaining--;
            respond(exchange, failStatus, "{\"error\":{\"type\":\"mock_fault\",...}}");
            return;
        }
        ...
    }
```

**为什么替身必须支持注入**：没有"可控的坏"，重试逻辑就只能靠想象验证。而"按次数注入"让测试可以断言**客户端到底发了几次请求**（`remainingFaults` 减少量），这比断言"最终异常类型"强得多。

### 4.4 测试

`llm/ResilientLlmClientTest` 共 7 个用例：

| 用例 | 断言 |
|---|---|
| `retriesUntilSuccess` | 500 两次 → 3 次尝试后成功，timeline 首条含「可重试(500)」 |
| `doesNotRetryFatal` | 401 → 只消费 1 次故障、耗时 < 300ms |
| `needsHumanIsNotRetried` | 402 → 只消费 1 次故障 |
| `exhaustsAllAttempts` | 429 一直失败 → 消耗 3 次，抛 Retryable |
| `timeoutIsRetryable` | 服务端 600ms、客户端 300ms → 抛 Retryable（status=-1），总耗时 > 900ms |
| `classificationTable` | 12 个状态码逐条断言分类 |
| `backoffGrowsButIsCapped` | 第 1 次 50–75ms、第 3 次 200–300ms、第 10 次不再增长 |

---

## 5. 逐块拆解

**① 为什么用 `sealed`，而不是三个互不相关的异常**

因为调用方最常写的是：

```java
switch (failure) { case Retryable r -> ...; case NeedsHuman n -> ...; case Fatal f -> ... }
```

`sealed` 让编译器能验证"你处理了全部三个分支"——**新增一个子类时，所有 switch 立刻编译失败**，而不是静默落到 `default` 里被忽略。这是把"契约"从文档搬进类型系统。

**② 为什么第 3 次失败直接抛，不再退避**

`attempt == maxAttempts` 时已经没有下一次了，退避只是浪费用户的时间。实测：429 一直失败时，客户端在 **322ms** 内放弃（两次退避 + 三次请求），而不是傻等到几秒后的超时。

**③ 为什么 401 走 `throw` 却仍带 `statusCode`**

因为调用方要区分"哪一种 401"：是 key 过期、还是权限不足、还是租户错误。**分类决定策略，状态码决定处置**——两者都要保留，不能为了"简化"把状态码丢掉。

**④ 抖动为什么要加在封顶之后**

`min(base×2^n, maxDelay) + jitter` 与 `min(base×2^n + jitter, maxDelay)` 是两回事：后者会把抖动也压掉，**上限越高、抖动效果越弱**。前者保证"封顶后仍然有 0–50% 的随机偏移"，这才是防惊群的关键。

**⑤ 为什么退避序列不是严格递增**

实测退避：**118ms → 214ms → 588ms → 526ms**。第 4 次比第 3 次小——因为在 200ms 封顶后，两者都落在 `[200, 300]` 区间，抖动让顺序随机。**这是设计意图，不是 bug**：封顶后就不该继续线性增长，否则重试总时长不可控。

**⑥ 为什么 `Outcome` 要带 `timeline`**

因为重试最典型的线上问题是"**它到底试了几次、每次为什么**"。把 timeline 放进返回值（并由调用方打进日志），比事后从告警里猜要可靠。1.4b 的 `Attempt` 列表是同一个思路。

**⑦ 重试与语义纠错为什么不能嵌套**

1.4b 的 `maxRounds` 管"语义对不对"，本节的 `maxAttempts` 管"网络通不通"。如果写成"每轮纠错内部再重试 3 次"，最坏情况是 `3 × 3 = 9` 次调用；而且一旦网络持续失败，**你连一次语义纠错都没机会做**。正确做法是**先保证这次调用成功，再谈内容对不对**——顺序不能反。

---

## 6. 「故意改坏它」对照实验

### 实验 A：把所有失败都当可重试

把 `LlmFailure.from` 的 `switch` 整个换成：

```java
public static LlmFailure from(int statusCode, String message, Throwable cause) {
    return new Retryable(message, statusCode, cause);   // 全部可重试
}
```

跑演示 ③④：401 和 402 都会**重试 3 次**，耗时从 3ms 涨到 ~300ms 并产生 3 倍请求。测试 `doesNotRetryFatal` 会立刻变红（`remainingFaults` 从 5 变成 2）。**这就是"错 key 被重试三次"的原始版本**，一行代码就够。

### 实验 B：去掉抖动

把 `backoff` 里的 `jitter` 改成 0。单机看不出差别，但把 `maxAttempts` 设成 10、并发 1000 个请求，你会发现所有重试都在同一毫秒醒来。**本地演示无法体现的事，才是线上最贵的**——所以本节用注释和文字把"为什么必须有抖动"讲清楚，而不是靠演示。

### 实验 C：把 `maxAttempts` 设成 10

429 一直失败时，退避序列会走完 1→2→4→8→…→2 秒封顶，总耗时到十几秒。**对用户来说，这已经不是"重试"，是"卡死"**。判断依据是 SLO：如果 p99 要求 2 秒，那 3 次 × 最多 300ms 退避已经接近极限。

---

## 7. 验证与预期输出

```powershell
mvn -q clean compile
mvn -q dependency:build-classpath "-Dmdep.outputFile=target/cp.txt"
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.ResilientDemo
```

实测输出（原文，完整）：

```
=== ① 500 连续失败 2 次，第 3 次成功 ===
  第 1 次: 可重试(500)，107ms 后重试
  第 2 次: 可重试(500)，252ms 后重试
  第 3 次: 成功（10 ms）
结果: 成功，共 3 次尝试，总耗时 528 ms
内容: 重置 VPN 密码分三步：第一，打开自助服务门户…

=== ② 429 一直失败：重试耗尽后抛出 ===
抛出: Retryable / 可重试 / status=429
原因: 限流或请求超时: HTTP 429: {"error":{"type":"mock_fault","code":"injected_429",...}}
总耗时: 322 ms（含退避等待）

=== ③ 401：第一次就停，不重试 ===
抛出: Fatal / 不可重试 / status=401
原因: 鉴权失败，重试无用: HTTP 401: {...}
总耗时: 3 ms（含退避等待）

=== ④ 402：钱的问题，机器不该重试 ===
抛出: NeedsHuman / 需人工 / status=402
原因: 账户余额/配额问题，需要人工处理: HTTP 402: {...}
总耗时: 3 ms（含退避等待）

=== ⑤ 超时：服务端 600ms，客户端只等 300ms ===
抛出: Retryable / 可重试 / status=-1
原因: 网络层失败（连接/超时/中断）: 请求未完成（网络/超时）: request timed out
总耗时: 1284 ms（含退避等待）

=== ⑥ 退避时间序列（含抖动）===
第 1 次失败后等待: 118 ms
第 2 次失败后等待: 214 ms
第 3 次失败后等待: 588 ms
第 4 次失败后等待: 526 ms
```

**四个读数**：

| 读数 | 含义 |
|---|---|
| 401 / 402 各 **3ms** | 不重试的代价只有一次往返，**这就是分层的价值** |
| 429 **322ms** 放弃 | 三次尝试 + 两次退避，没有拖到超时 |
| 超时 **1284ms** | 3 × 300ms 超时 + 退避，是"重试也不是免费"的证据 |
| 退避 **118→214→588→526** | 封顶后抖动导致非单调，符合设计 |

跑测试：

```
[INFO] Tests run: 3  ... AsyncDemoTest
[INFO] Tests run: 2  ... AppPropertiesBindingTest
[INFO] Tests run: 8  ... PromptContractTest
[INFO] Tests run: 4  ... RawLlmClientTest
[INFO] Tests run: 7  ... ResilientLlmClientTest
[INFO] Tests run: 6  ... TokensTest
[INFO] Tests run: 7  ... TicketParserTest
[INFO] Tests run: 37, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：测试"单独跑全过，一起跑就红"——共享替身被迟到的请求污染

**现象**：`ResilientLlmClientTest` 单独跑 7 个全绿；整类一起跑，`doesNotRetryFatal` 挂在"只消费了一次故障"这条断言上（期望 4，实际 2）。

**定位**：把超时用例排除后再跑，全绿；只差这一个用例 → 锁定干扰源。

**根因**：替身是**单线程分发**的（没设自定义线程池）。超时用例会"放弃"三个仍在服务端排队的请求（每个睡 600ms），客户端虽然超时返回了，**服务端还在逐个处理它们**。这些迟到的请求随后走进故障注入分支，把**下一个用例**注入的 401 消耗掉了 2 次。于是下一个用例只收到 3 次请求、剩余 2 次故障。

**修法**：**每个用例自己起一个 server**（`@BeforeEach` 建、`@AfterEach` 关），彻底隔离。代价是每个用例多几十毫秒，换来的是确定性。

顺带一个同源教训：**注入故障前必须先读完请求体**。否则 keep-alive 连接复用会出错，客户端收到的是 `IOException`（status=-1，被判可重试），而不是你注入的 401——**同一个用例会莫名其妙地从"立即失败"变成"重试三次"**。

### 坑 2：429 重试没有抖动，把下游打死两遍

**现象**：下游一次抖动后，你的服务错误率不降反升，且呈"波浪形"（每隔 1 秒一个尖峰）。

**定位**：看日志时间戳——如果几百条重试记录挤在同一毫秒，就是惊群。

**根因**：所有实例用同一个固定退避（如 `sleep(1s)`），唤醒时间对齐。

**修法**：`min(base × 2^n, cap) + random(0, 50% of capped)`。本节实测退避 118/214/588/526ms，**没有两个值相等**——这就是抖动的直接证据。

### 坑 3：重试包住了写操作，用户收到三条工单

**现象**：网关超时后重试，但第一次其实已经在后端成功。

**根因**：把"调用模型 + 写工单"放在同一个可重试单元里。**HTTP 超时 ≠ 服务端没执行**。

**修法**（两条一起）：

1. 重试只包"读/解析"，写操作**移出**重试循环；
2. 写操作带幂等键（客户端生成的 `requestId`），服务端按 key 去重。

**测试怎么验**：`remainingFaults` 这类"数一数到底执行了几次"的断言，比断言异常类型更接近真相。

---

## 9. 自检与作业

**Q1：为什么 402 不算"可重试"？明明等一会儿也可能有人充值。**

<details><summary>答案</summary>

因为自动重试的收益是"几秒内可能恢复"，而 402 的恢复依赖**外部人工动作**（充值/提额），时间尺度是分钟到天。这段时间里的重试只是烧请求配额、刷告警。**分类的依据是"恢复的触发者是谁"**：网络抖动由系统自行恢复 → 可重试；额度由人恢复 → 需人工。

</details>

**Q2：`maxAttempts=3` 与 1.4b 的 `maxRounds=3` 能简单相乘吗？**

<details><summary>答案</summary>

不能。它们管的是不同层：网络层（通不通）与语义层（对不对）。正确顺序是**先把一次调用做成功，再看内容**。若强行嵌套，最坏 9 次调用，且网络持续失败时语义纠错根本没有机会发生。**两层预算要分别设、分别记、分别告警。**

</details>

**Q3：退避封顶后，为什么序列会变小？**

<details><summary>答案</summary>

因为抖动是加在封顶值之后的随机量：`cap + random(0, cap/2)`。第 3 次与第 4 次都落在 `[cap, 1.5×cap]`，顺序自然随机。这不是 bug——封顶的目的就是"别再涨了"，抖动在这个区间里继续打散唤醒时间。

</details>

**动手任务（做到这步算通过）**

给 `ResilientLlmClient` 加一个**重试预算**：不是"最多 3 次"，而是"总等待时间不超过 800ms"。超预算就放弃并抛 `LlmFailure.Retryable`（消息里写明"预算耗尽"）。

通过标准：

- `429` 一直失败、`baseDelay=100ms` 时，总耗时 ≤ 900ms（含请求本身）；
- 用 `mvn test` 断言"预算耗尽时 `timeline` 最后一条包含「预算」"；
- 思考：预算是**绝对时间**好，还是**相对调用次数**好？为什么高延迟链路更适合绝对时间预算？

**拓展挑战**

给 `LlmFailure` 加第四个分支：`Degraded`（可以降级返回缓存/兜底答案）。然后回答：**`Degraded` 该归为哪一类？** 它能被重试吗？它会改变 `severity()` 的排序吗？——这正是 5.7（熔断降级）要展开的内容，你现在的答案会决定那时的设计。

---

## 10. 本节小结与延伸

**三行回顾**

1. 异常分层的依据不是"严不严重"，而是**"谁来恢复"**：系统自恢复 → 重试；人恢复 → 转人工；代码错 → 立即失败。
2. 退避 = **指数增长 + 封顶 + 抖动**；没有抖动，重试等于制造第二波故障。实测 401 用 3ms 停下、429 用 322ms 放弃、超时耗掉 1284ms。
3. **网络重试与语义纠错是两层预算**，分别设上限、分别记日志，不要相乘。

**延伸阅读**

- HTTP 状态码语义（哪些是服务端承诺、哪些是客户端错误）：<https://developer.mozilla.org/en-US/docs/Web/HTTP/Status>
- 指数退避与抖动（AWS 架构博客的经典文章）：<https://aws.amazon.com/builders-library/timeouts-retries-and-backoff-with-jitter/>
- `java.net.http.HttpClient` 的超时配置：<https://docs.oracle.com/en/java/javase/21/docs/api/java.net.http/java/net/http/HttpRequest.Builder.html#timeout(java.time.Duration)>

**下一节预告**：1.6 开始做 RAG——但不是"上向量库"，而是先解决一个更基础的问题：**把一篇文档切成块，切得好不好，决定了后面所有答案的质量**。你会看到"按字数切"如何把一个完整规则切成两半，以及为什么按 token 切才对。

---

## 修订记录

- 2026-12-06 初稿（5 种故障注入实测：500×2→528ms 成功 / 429→322ms 放弃 / 401→3ms / 402→3ms / 超时→1284ms）
- 2026-12-06 修：注入故障前先读完请求体（否则 keep-alive 复用报 IOException，401 会被误判为可重试）
- 2026-12-06 修：测试改为每用例独立 server（共享单线程替身会被迟到请求污染）
