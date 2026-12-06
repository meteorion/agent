---
section: "1.2"
title: "用「点餐叫号」理解并发：Agent 为什么必须用虚拟线程"
stage: 1
status: done
depth: L2
difficulty: 2
minutes: 75
milestone: M1
depends_on: ["1.1"]
produces:
  - "src/main/java/com/example/servicedesk/concurrency/AsyncDemo.java"
  - "src/test/java/com/example/servicedesk/concurrency/AsyncDemoTest.java"
verifies: "能解释 8 线程池跑 100 个请求的真实耗时构成，并演示取消后任务确实停了"
part: null
updated: "2026-12-06"
---

# 1.2 用「点餐叫号」理解并发：Agent 为什么必须用虚拟线程

## 0. 本节导航

**位置**：1.1 给了你一台能启动的空机器，本节给它装上"同时干几件事"的能力。这是 Agent 与普通 CRUD 应用的分水岭——**Agent 的每一轮都要等模型、等检索、等工具，等待占掉了 95% 的时间**。下一节 1.3 会真的发 HTTP 请求，那时你手上的并发模型决定它是 3.2 秒还是 0.8 秒。

**本节你将获得**

1. 用**一次对照实验**量出"8 个平台线程 vs 100 个虚拟线程"的真实差距（本节实测 11.9 倍，但原因不是你想的那个）。
2. 说清虚拟线程到底换了什么——**它换的是"等待"，不是"算力"**（用 CPU 密集反例证明）。
3. 分清 `Future.cancel(true)` 与 `CompletableFuture.cancel(true)` 的取消语义差别——后者**根本不会打断线程**。
4. 把"并发 ≠ 更快"从口号变成一条可复现的命令。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 1.1 已完成 | `mvn -q test` | 5 个用例全绿 |
| JDK 21 | `mvn -v` | `Java version: 21.x` |
| 知道 `ExecutorService` 是啥 | —— | 不知道也没关系，本节从零讲 |

**难度** ★★☆☆☆　**时长** 75 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

一个 IT 工单进来，Agent 要干四件事：

```
① 检索知识库        ≈ 700ms（embedding + 向量检索）
② 查资产系统        ≈ 800ms（HTTP 调 CMDB）
③ 查权限系统        ≈ 600ms（HTTP 调 IAM）
④ 让模型生成答复    ≈ 1100ms
```

**串行做：3.2 秒。** 用户盯着转圈的进度条，骂一句"这系统真慢"。

但注意这四件事的性质：**它们不是在算，而是在等**。CPU 在这 3.2 秒里几乎全程空闲——它在等网络、等磁盘、等别人家的服务返回。

再想一层：如果有 100 个工单同时进来呢？

你大概率会写：

```java
ExecutorService pool = Executors.newFixedThreadPool(8);
```

于是 100 个请求排成 13 轮，每轮 3.2 秒，**最后一个用户等 41 秒**。而这段时间里，8 个线程有 95% 的时间在 `sleep`/`read`/`await`，CPU 占用可能不到 5%。

这就是本节要解决的痛点：**线程是稀缺资源，而 Agent 的负载几乎全是"占用线程却不占 CPU"的等待。** 传统线程池把"并发上限"和"线程数"绑死了，于是你为了省内存只能开几百个线程，然后让几千个请求排队。

虚拟线程把这两件事拆开了：**并发上限可以是几万个，而占用的操作系统线程仍然只有 CPU 核数那么多。**

---

## 2. 核心概念与架构设计

### 2.1 类比：点餐叫号

把线程想成餐厅服务员：

| 角色 | 平台线程 | 虚拟线程 |
|---|---|---|
| 服务员 | 8 个，站一整天 | 客人来了就变一个出来，走了就消失 |
| 客人点完单 | 服务员**站在厨房门口等**，不能接下一桌 | 服务员把单子递进厨房，**立刻回去接下一桌** |
| 菜好了 | 服务员端着菜回来 | 厨房叫号，任意空闲服务员送过去 |
| 成本 | 一个服务员 = 1MB 栈 + 内核调度 | 一个虚拟线程 ≈ 几百字节，JVM 自己调度 |

**这个类比在哪儿失效**：如果"做菜"本身需要服务员动手（CPU 密集计算），那么"多招服务员"并不会让菜做得更快——**厨房只有那么多灶台（CPU 核）**。虚拟线程解决的是"等菜"，不是"做菜"。§6 的实验二会把这个失效边界量出来。

### 2.2 三层结构：你写的任务，最后落在哪

```
你 submit 的 100 个任务
        │
        ▼
┌───────────────────────────────────────────┐
│ 100 个虚拟线程（JVM 对象，≈ 几百字节/个） │
│ 状态：running / parked(在等 IO) / done    │
└───────────────────────────────────────────┘
        │ 同一时刻只有 ≤ 载体数个能真正跑
        ▼
┌───────────────────────────────────────────┐
│ ForkJoinPool 载体线程（默认 = CPU 核数）  │
│ 本机实测 12 个 → 12 个真正在跑的线程      │
└───────────────────────────────────────────┘
        │
        ▼
┌───────────────────────────────────────────┐
│ 12 个 CPU 核                              │
└───────────────────────────────────────────┘
```

关键动作叫 **unmount（卸载）**：虚拟线程一进入阻塞（`Thread.sleep`、socket 读、`await`），JVM 就把它从载体线程上摘下来，载体立刻去跑下一个虚拟线程。等 IO 就绪，虚拟线程被 **mount（挂载）** 到任意一个空闲载体上继续。

**这就是 11.9 倍的来源**：不是线程变快了，是**同一段时间里"在等"的请求从 8 个变成了 100 个**。

### 2.3 为什么 Agent 这个场景必须用它

| 场景 | 是否受益 | 原因 |
|---|---|---|
| 一次问答里并行查 3 个工具 | 受益 | 3 路 IO 同时等，墙钟从 3×600ms 降到 600ms |
| 100 个用户同时提问 | **强受益** | 并发上限从"线程数"变成"内存" |
| 批量给 1 万条工单做分类 | **强受益** | 每条的等待时间远大于计算时间 |
| 本地跑 embedding 模型（CPU 推理） | 不受益 | 纯算力，受核数限制 |
| JSON 解析大文本 | 不受益 | 同上 |

判断标准只有一条：**这段代码的时间花在"等外部"还是"自己算"？** 等外部用虚拟线程，自己算用固定线程池（且池大小 = 核数）。

### 2.4 边界：三个会让它失效的地方

1. **`synchronized` 块里阻塞**（Java 21 的 pinning）。虚拟线程在 `synchronized` 里等待时，会把载体线程一起钉住（pinned），那个载体就废了。Java 21 上要改用 `ReentrantLock`。⚠️ 这个问题在 JDK 24 的 JEP 491 里已解决，但本教程锁 21，所以按 21 的规则写。
2. **`ThreadLocal` 滥用**。每个虚拟线程一份 ThreadLocal 副本；几万个线程 = 几万份副本，内存会悄悄涨上去。用 `ScopedValue`（21 预览）或干脆别用。
3. **给虚拟线程做池化**。`newVirtualThreadPerTaskExecutor()` 每次任务新建一个线程，**不要**自己包一层池——池化是为了复用昂贵资源，虚拟线程恰恰不昂贵。

---

## 3. 环境与版本

本节**没有新依赖**。纯 JDK，这是刻意的：并发能力来自语言运行时，不是框架。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
$env:JAVA_TOOL_OPTIONS='-Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
```

确认版本：

```powershell
mvn -v
```

```
Apache Maven 3.8.1 (05c21c65bdfed0f71a2f2ada8b84da59348c4c5d)
Java version: 21.0.8, vendor: Microsoft, runtime: C:\Users\meteor\.jdks\ms-21.0.8
```

**本机实测环境**：12 个可用处理器（`Runtime.getRuntime().availableProcessors()`）。你在 8 核机器上跑，数字会不一样，**结论不变**——但断言的阈值要按比例调整（§7 会讲怎么写不脆弱的计时断言）。

---

## 4. 代码实战

一个文件 + 一个测试，全部可运行。

### 4.1 `AsyncDemo.java`

```java
// file: src/main/java/com/example/servicedesk/concurrency/AsyncDemo.java
package com.example.servicedesk.concurrency;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class AsyncDemo {

    public record Measurement(String mode, int tasks, int workers, long elapsedMillis, int completed) {
    }

    private AsyncDemo() {
    }

    public static Measurement runBatch(String mode, int tasks, int workers, Duration work)
            throws InterruptedException {
        ExecutorService pool = "virtual".equals(mode)
                ? Executors.newVirtualThreadPerTaskExecutor()
                : Executors.newFixedThreadPool(workers);

        AtomicInteger completed = new AtomicInteger();
        long startNanos = System.nanoTime();

        // try-with-resources：close() 会 shutdown 并等待所有任务结束
        try (pool) {
            for (int i = 0; i < tasks; i++) {
                pool.submit(() -> {
                    sleepQuietly(work);
                    completed.incrementAndGet();
                });
            }
        }

        long elapsedMillis = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
        return new Measurement(mode, tasks, workers, elapsedMillis, completed.get());
    }

    public static boolean cancelInterruptsTask() throws InterruptedException {
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        CountDownLatch inSleep = new CountDownLatch(1);
        CountDownLatch stopped = new CountDownLatch(1);
        AtomicBoolean sawInterrupt = new AtomicBoolean(false);

        Future<?> future = pool.submit(() -> {
            try {
                inSleep.countDown();
                Thread.sleep(Duration.ofSeconds(10));
            } catch (InterruptedException e) {
                sawInterrupt.set(true);
                Thread.currentThread().interrupt();
            } finally {
                stopped.countDown();
            }
        });

        inSleep.await();                                  // 任务已经开始跑
        Thread.sleep(50);                                 // 确保它真的进了 sleep
        long startNanos = System.nanoTime();
        boolean cancelled = future.cancel(true);           // 真正的打断请求
        boolean stoppedInTime = stopped.await(2, TimeUnit.SECONDS);
        long elapsedMillis = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
        pool.shutdownNow();

        System.out.printf("  取消实验: cancel(true)=%s, 线程收到 interrupt=%s, 2s 内结束=%s, 耗时=%dms%n",
                cancelled, sawInterrupt.get(), stoppedInTime, elapsedMillis);
        return cancelled && sawInterrupt.get() && stoppedInTime && elapsedMillis < 1000;
    }

    public static boolean completableFutureCancelDoesNotInterrupt() throws InterruptedException {
        AtomicBoolean finishedAnyway = new AtomicBoolean(false);

        CompletableFuture<Void> future = CompletableFuture.runAsync(() -> {
            try {
                Thread.sleep(Duration.ofMillis(800));
                finishedAnyway.set(true);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        Thread.sleep(100);
        boolean cancelled = future.cancel(true);
        Thread.sleep(1000);

        System.out.printf("  反例: cf.cancel(true)=%s, isCancelled=%s, 但任务仍然跑完=%s%n",
                cancelled, future.isCancelled(), finishedAnyway.get());
        return cancelled && finishedAnyway.get();
    }

    public static Measurement runCpuBatch(String mode, int tasks, int workers)
            throws InterruptedException {
        ExecutorService pool = "virtual".equals(mode)
                ? Executors.newVirtualThreadPerTaskExecutor()
                : Executors.newFixedThreadPool(workers);

        AtomicInteger completed = new AtomicInteger();
        long startNanos = System.nanoTime();

        try (pool) {
            for (int i = 0; i < tasks; i++) {
                pool.submit(() -> {
                    burnCpu();
                    completed.incrementAndGet();
                });
            }
        }

        long elapsedMillis = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
        return new Measurement(mode, tasks, workers, elapsedMillis, completed.get());
    }

    /** 纯 CPU 工作：约 300 万次开方，量级在几十毫秒。 */
    private static void burnCpu() {
        double acc = 0;
        for (int i = 0; i < 3_000_000; i++) {
            acc += Math.sqrt(i);
        }
        if (acc < 0) {
            throw new IllegalStateException("不可能发生，只是防止循环被优化掉");
        }
    }

    private static void sleepQuietly(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static int intArg(String[] args, String key, int fallback) {
        for (String arg : args) {
            if (arg.startsWith(key + "=")) {
                return Integer.parseInt(arg.substring(key.length() + 1));
            }
        }
        return fallback;
    }

    public static void main(String[] args) throws Exception {
        int tasks = intArg(args, "--tasks", 100);
        int workers = intArg(args, "--workers", 8);
        Duration work = Duration.ofMillis(intArg(args, "--work-ms", 100));

        System.out.println("=== 1.2 并发对照实验 ===");
        System.out.printf("条件: %d 个任务，每个模拟 %dms 的模型调用（sleep），平台线程池大小 %d%n%n",
                tasks, work.toMillis(), workers);

        Measurement platform = runBatch("platform", tasks, workers, work);
        System.out.printf("平台线程池 (FixedThreadPool %d) : %,6d ms   完成 %,d/%d%n",
                workers, platform.elapsedMillis(), platform.completed(), tasks);

        Measurement virtual = runBatch("virtual", tasks, workers, work);
        System.out.printf("虚拟线程 (VirtualThread/Task)   : %,6d ms   完成 %,d/%d%n",
                virtual.elapsedMillis(), virtual.completed(), tasks);

        double speedup = (double) platform.elapsedMillis() / Math.max(1, virtual.elapsedMillis());
        System.out.printf("墙钟时间比: %.1fx（注意：这不是 CPU 快了 %.1f 倍）%n%n", speedup, speedup);

        System.out.println("=== 反例：同样 48 个任务，但任务改成烧 CPU（不睡眠） ===");
        int cores = Runtime.getRuntime().availableProcessors();
        System.out.printf("可用处理器数: %d%n", cores);
        Measurement cpu8 = runCpuBatch("platform", 48, 8);
        Measurement cpuCores = runCpuBatch("platform", 48, cores);
        Measurement cpuVirtual = runCpuBatch("virtual", 48, cores);
        System.out.printf("平台线程池 (8 线程)      : %6d ms   完成 %d/48%n",
                cpu8.elapsedMillis(), cpu8.completed());
        System.out.printf("平台线程池 (%d 线程=核数) : %6d ms   完成 %d/48%n",
                cores, cpuCores.elapsedMillis(), cpuCores.completed());
        System.out.printf("虚拟线程                 : %6d ms   完成 %d/48%n",
                cpuVirtual.elapsedMillis(), cpuVirtual.completed());
        System.out.println("结论: CPU 密集时，快慢只取决于「能用几个核」。");
        System.out.println("      平台池给到核数后，虚拟线程不再有任何优势——它换的是「等待」，不是「算力」。");
        System.out.println();

        System.out.println("=== 取消语义 ===");
        boolean ok = cancelInterruptsTask();
        System.out.println("  结论: Future.cancel(true) 会打断线程，任务真的停了 -> " + ok);
        boolean gotcha = completableFutureCancelDoesNotInterrupt();
        System.out.println("  结论: CompletableFuture.cancel(true) 只改状态，不打断线程 -> " + gotcha);
    }
}
```

### 4.2 `AsyncDemoTest.java`

```java
// file: src/test/java/com/example/servicedesk/concurrency/AsyncDemoTest.java
package com.example.servicedesk.concurrency;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AsyncDemoTest {

    @Test
    @DisplayName("同样 64 个 IO 任务，虚拟线程的墙钟时间不到固定线程池的一半")
    void virtualThreadsBeatFixedPool() throws Exception {
        int tasks = 64;
        int workers = 4;
        Duration work = Duration.ofMillis(40);

        AsyncDemo.Measurement platform = AsyncDemo.runBatch("platform", tasks, workers, work);
        AsyncDemo.Measurement virtual = AsyncDemo.runBatch("virtual", tasks, workers, work);

        assertThat(platform.completed()).isEqualTo(tasks);
        assertThat(virtual.completed()).isEqualTo(tasks);
        // 理论值：平台池 16 轮 × 40ms = 640ms；虚拟线程约 1 轮 ≈ 40ms
        assertThat(virtual.elapsedMillis())
                .as("虚拟线程耗时 %dms，平台线程耗时 %dms", virtual.elapsedMillis(), platform.elapsedMillis())
                .isLessThan(platform.elapsedMillis() / 2);
    }

    @Test
    @DisplayName("Future.cancel(true) 会打断线程，任务真的停下来")
    void cancelInterruptsTask() throws Exception {
        assertThat(AsyncDemo.cancelInterruptsTask()).isTrue();
    }

    @Test
    @DisplayName("反例：CompletableFuture.cancel(true) 只改状态，不打断线程")
    void completableFutureCancelDoesNotInterrupt() throws Exception {
        assertThat(AsyncDemo.completableFutureCancelDoesNotInterrupt()).isTrue();
    }
}
```

---

## 5. 逐块拆解

**① 为什么用 `Thread.sleep` 代表"模型调用"**

因为它精确模拟了真实调用的核心特征：**任务不占 CPU，只占时间**。真实的 LLM 请求是"发出去 → 等 1 秒 → 收回来"，睡眠是它的最小等价物。用 `Math.random()` 或循环来模拟反而失真——那会变成 CPU 密集，测出来的结论是错的。

**② `try (pool)` 到底做了什么**

`ExecutorService` 从 Java 19 起实现 `AutoCloseable`，`close()` 的语义是：**shutdown + 无限期等待所有已提交任务结束**。所以 `try` 块结束时，100 个任务一定都跑完了，计时才有意义。等价于：

```java
pool.shutdown();
pool.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
```

手写这段也行，但会多两行噪音。注意 `shutdown()` 不接受新任务，**已经提交的照跑**；要立刻打断得用 `shutdownNow()`。

**③ 取消实验为什么需要两个 `CountDownLatch`**

我第一次写这个实验时只用一个 latch，结果是错的：主线程在任务刚 `countDown` 就 `cancel(true)`，此时任务可能还没进入 `sleep`，于是"有没有收到 interrupt"和"是否按时结束"两个观测值互相矛盾（我实测到过 `interrupt=false` 但 `terminated=true` 的鬼结果）。

两个 latch 分别回答两个问题：

- `inSleep`：任务**已经开始跑**（不是我自作多情）；
- `stopped`：任务**已经结束**（finally 里计数）。

再加 `Thread.sleep(50)` 确保它真的进了 `sleep` 再取消。**并发实验里，凡是"两个线程各自记一个布尔值"的写法，几乎都是不可靠的**——必须有同步点。

**④ 为什么 `cancel(true)` 的 `true` 很关键**

`Future.cancel(boolean mayInterruptIfRunning)`：

| 参数 | 行为 |
|---|---|
| `false` | 只是把状态标成 CANCELLED；任务**照跑**（如果已经在跑） |
| `true` | 在标记的同时，对执行线程调 `interrupt()` |

`true` 之所以能停住任务，是因为任务**配合**——`Thread.sleep` 会检查中断标志并抛 `InterruptedException`。如果任务里没有可中断的阻塞点（比如死循环算数），`cancel(true)` 也无能为力，线程会一直跑到计算结束。**取消是协作式的，不是抢占式的。**

**⑤ `CompletableFuture.cancel(true)` 为什么不打断**

看 JDK 文档的原话：`mayInterruptIfRunning` 这个参数"在此实现中没有效果，因为中断不用于控制处理"。`CompletableFuture` 的取消只改了内部状态位：`isCancelled()` 变 true，`get()` 会抛 `CancellationException`，但**底下那个线程继续跑完**。

这在实际系统里是灾难：你超时了、取消了、给用户回了"已取消"，后台却还在调模型——**钱照花，副作用照做**。所以：

| 需求 | 用什么 |
|---|---|
| 真要让任务停手 | `Future` + `cancel(true)`，或 `ExecutorService.shutdownNow()` |
| 只想组合多个结果 | `CompletableFuture`（配合 `orTimeout` 做"放弃等待"） |
| 既要组合又要能停 | 自己持有 `Future` 引用，或 `CompletableFuture` + 可中断的自定义任务 |

**⑥ 为什么计时用 `System.nanoTime()` 而不是 `currentTimeMillis()`**

`nanoTime` 是单调时钟，不受系统时间校准（NTP 跳变）影响；`currentTimeMillis` 会因为对时而"倒流"。**任何测耗时的代码都该用 `nanoTime`**，这是硬性习惯。

---

## 6. 「故意改坏它」对照实验

三个变体，都能一条命令复现。

### 实验 A：把线程池缩到 1

```powershell
java -cp target/classes com.example.servicedesk.concurrency.AsyncDemo --tasks=20 --workers=1
```

实测输出（原文，节选）：

```
=== 1.2 并发对照实验 ===
条件: 20 个任务，每个模拟 100ms 的模型调用（sleep），平台线程池大小 1

平台线程池 (FixedThreadPool 1) :  2,229 ms   完成 20/20
虚拟线程 (VirtualThread/Task)   :    121 ms   完成 20/20
墙钟时间比: 18.4x（注意：这不是 CPU 快了 18.4 倍）
```

**看懂这组数**：20 × 100ms = 2000ms，实测 2229ms——多出来的 229ms 是线程调度与启动开销。虚拟线程 121ms ≈ 一轮。**线程数就是并发上限**，这一句在这里被量化了。

### 实验 B：把任务从"等 IO"换成"烧 CPU"

```powershell
java -cp target/classes com.example.servicedesk.concurrency.AsyncDemo
```

实测输出（原文，节选）：

```
=== 反例：同样 48 个任务，但任务改成烧 CPU（不睡眠） ===
可用处理器数: 12
平台线程池 (8 线程)      :     73 ms   完成 48/48
平台线程池 (12 线程=核数) :     42 ms   完成 48/48
虚拟线程                 :     40 ms   完成 48/48
```

这是本节最重要的读数：

- 8 线程 → 73ms，12 线程 → 42ms：**加速来自"多用 4 个核"**，跟虚拟线程无关。
- 平台池给到 12（=核数）之后，虚拟线程 40ms vs 平台 42ms：**没有优势**。

如果只做实验 A，你会得出"虚拟线程快 12 倍"的错误结论，然后在 CPU 密集的预处理环节（比如本地 embedding、文本清洗）盲目套用，发现一点没快，还怪 JVM。

### 实验 C：改测试里的断言，看它怎么"假通过"

把 `AsyncDemoTest` 的断言从"快 2 倍"改成"快 10 倍"：

```java
assertThat(virtual.elapsedMillis()).isLessThan(platform.elapsedMillis() / 10);
```

在 12 核机器上，`tasks=64, workers=4` 的理论比是 16 倍，可能还能过；但在 CI 的 2 核机器上会直接红。**这是计时断言的经典陷阱**：你在强机器上把阈值调紧，测试就成了"只在你的笔记本上绿"。

正确做法（§7 会写）：**只断量级**（如 2 倍），或断"相对关系"（`virtual < platform * 0.5`），永远不要断绝对毫秒。

---

## 7. 验证与预期输出

### 7.1 跑 demo

```powershell
mvn -q -DskipTests compile
java -cp target/classes com.example.servicedesk.concurrency.AsyncDemo
```

实测输出（原文，完整）：

```
=== 1.2 并发对照实验 ===
条件: 100 个任务，每个模拟 100ms 的模型调用（sleep），平台线程池大小 8

平台线程池 (FixedThreadPool 8) :  1,429 ms   完成 100/100
虚拟线程 (VirtualThread/Task)   :    120 ms   完成 100/100
墙钟时间比: 11.9x（注意：这不是 CPU 快了 11.9 倍）

=== 反例：同样 48 个任务，但任务改成烧 CPU（不睡眠） ===
可用处理器数: 12
平台线程池 (8 线程)      :     73 ms   完成 48/48
平台线程池 (12 线程=核数) :     42 ms   完成 48/48
虚拟线程                 :     40 ms   完成 48/48
结论: CPU 密集时，快慢只取决于「能用几个核」。
      平台池给到核数后，虚拟线程不再有任何优势——它换的是「等待」，不是「算力」。

=== 取消语义 ===
  取消实验: cancel(true)=true, 线程收到 interrupt=true, 2s 内结束=true, 耗时=0ms
  结论: Future.cancel(true) 会打断线程，任务真的停了 -> true
  反例: cf.cancel(true)=true, isCancelled=true, 但任务仍然跑完=true
  结论: CompletableFuture.cancel(true) 只改状态，不打断线程 -> true
```

### 7.2 关于数字的诚实说明

同一条命令我在本机跑了 **5 次**，墙钟比分别是：**11.4x / 11.7x / 11.9x / 13.1x / 13.3x**。

这个漂移是正常的（JIT 预热、后台进程、线程启动开销）。所以：

- **不要**把正文里任何一次的具体毫秒数当成"正确答案"；
- **要**看的是**量级**：平台线程 ≈ `ceil(100/8) × 100ms = 1300ms`，虚拟线程 ≈ 1 轮 `100ms`；
- 验收时只要求"虚拟线程 < 平台线程的一半"，这是任何机器都成立的判据。

### 7.3 跑测试

```powershell
mvn test
```

实测输出（节选）：

```
[INFO] Tests run: 3, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 2.136 s -- in com.example.servicedesk.concurrency.AsyncDemoTest
[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 4.804 s -- in com.example.servicedesk.config.AppPropertiesBindingTest
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

（1.1 的 2 个 + 本节的 3 个 = 5 个。）

---

## 8. 生产环境踩坑实录

### 坑 1：以为 `CompletableFuture.cancel(true)` 会停掉后台调用

**现象**：请求超时后你取消了这个 `CompletableFuture`，日志里打了"已取消"，但半天后模型调用才真正返回；token 账单照涨。更糟的是写操作（回写工单）照样执行了。

**定位**：加一行日志确认线程是否真的被打断——

```java
Thread.sleep(800);
System.out.println("任务跑完了，可能没人想要这个结果");
```

如果这行照常出现，说明取消没生效。

**根因**：`CompletableFuture` 的取消语义只作用于**它自己的状态机**，不作用于执行线程。它对"中断"这个控制手段根本没用（JDK 文档明说 `mayInterruptIfRunning` 在本实现中无效）。

**修法**（二选一）：

```java
// 方案 A：真需要停手，用 Future
Future<Answer> f = executor.submit(task);
// 超时后
f.cancel(true);   // 会 interrupt 执行线程

// 方案 B：只想放弃等待，接受后台继续跑，但要在任务里自己检查和副作用去重
CompletableFuture<Answer> cf = CompletableFuture.supplyAsync(task, executor);
cf.orTimeout(2, TimeUnit.SECONDS);   // 主线程不再等，任务可能还在跑
```

选 B 的话，**写操作必须带幂等键**（3.5 讲审批时会用到）——因为"取消"只是你不再等，不是对面不再做。

### 坑 2：`mvn compile` 说成功，运行时却抛 `Unresolved compilation problem`

**现象**：改完代码，`mvn -q compile` 返回 `COMPILE_EXIT=0`，编码全绿；紧接着 `java -cp target\classes ...` 却抛：

```
Exception in thread "main" java.lang.Error: Unresolved compilation problem:
	TimeUnit cannot be resolved to a variable
```

**定位**：先怀疑增量编译。`target/classes` 里已有一个旧 class，Maven 的增量判断认为"没变化"，于是跳过；而 IDE 或上一次运行留下的是一份带错误的半成品 class。

**根因**：Maven 的 `compile` 默认是增量式，它比对时间戳。时间戳不敏感（同一秒内写文件、或构建缓存）时会漏编。**"编译退出码 0"不等于"代码没问题"**。

**修法**：怀疑时一律 `mvn clean compile`；CI 里永远从 `clean` 开始。这也正是 1.1 §8 坑 3 的同一个教训（那次是 JDK 8 被跳过编译）。

---

## 9. 自检与作业

**Q1：本节的 11.9 倍，倍的是什么？**

<details><summary>答案</summary>

倍的是**同时在等的请求数**。平台线程池最多 8 个并发，虚拟线程 100 个同时进 `sleep`，所以墙钟从 13 轮压到 1 轮。CPU 一秒没多干活，它本来就在空转。若任务变成 CPU 密集，这个倍数会掉到 1 附近（实验 B 实测 40ms vs 42ms）。

</details>

**Q2：既然虚拟线程这么便宜，为什么还要 `newFixedThreadPool`？**

<details><summary>答案</summary>

因为它们要保护的东西不同。虚拟线程保护的是"等待太多把线程耗尽"；固定线程池保护的是"**共享资源被压垮**"——数据库连接池、下游 API 的 QPS 配额、本机 CPU。**并发数应该由被保护的一方决定**：你有 20 个连接，就该有 20 的并发上限，哪怕虚拟线程能开 2 万个。所以真实系统里常见组合是：虚拟线程执行任务 + `Semaphore` 限制对下游的并发。

</details>

**Q3：`Thread.sleep` 在虚拟线程里会阻塞载体线程吗？**

<details><summary>答案</summary>

不会。`Thread.sleep` 是 JDK 里被改造过的阻塞点之一，虚拟线程调用它时会 unmount，载体线程去跑别的任务。会被"钉住"（pin）的是 `synchronized` 块里的阻塞和 native 调用（Java 21），这也是 §2.4 说的三条边界之一。

</details>

**动手任务（做到这步算通过）**

给 `AsyncDemo` 加一个 `runBatchWithTimeout(mode, tasks, workers, work, timeout)`：用 `Semaphore` 限制"下游"并发为 `workers`，同时用虚拟线程跑 `tasks` 个任务，并给每个任务 50ms 的超时（`Future.get(50, MILLISECONDS)`）。通过标准：

- `tasks=100, workers=8, work=100ms, timeout=50ms` 时，能打印出"成功 0 个、超时 100 个"，且总耗时 ≈ 1300ms（受 Semaphore 限制，不是 100ms）；
- 删掉 `Semaphore` 后总耗时变成 ≈ 100ms——**这个对比说明"虚拟线程不等于无限并发"**。

**拓展挑战**

把 `cancelInterruptsTask` 里的 `sleep` 换成一段 `synchronized (LOCK) { Thread.sleep(10s); }`，重跑。你会看到"2s 内结束=false"——任务确实没被打断吗？还是被 pin 住了？用 `-Djdk.tracePinnedThreads=full` 跑一次，看 JVM 怎么告诉你。

---

## 10. 本节小结与延伸

**三行回顾**

1. 虚拟线程换的是**"等待"**：100 个任务从 13 轮压到 1 轮（实测 11.9x），但 CPU 密集时毫无优势（实测 40ms vs 42ms）。
2. **并发上限不再等于线程数**，而是等于"内存 + 你愿意保护的共享资源"；真实系统要叠加 `Semaphore` 限流。
3. 取消是**协作式**的：`Future.cancel(true)` 靠 `interrupt()` 生效，`CompletableFuture.cancel(true)` 只改状态——这个区别决定"超时后钱还花不花"。

**延伸阅读**

- JEP 444: Virtual Threads（正式特性，JDK 21）：<https://openjdk.org/jeps/444>
- JEP 491: Synchronize Virtual Threads without Pinning（JDK 24 解决 pinning）：<https://openjdk.org/jeps/491>
- `ExecutorService` 与 `Future` 的取消语义：<https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/Future.html>
- `CompletableFuture.cancel` 的"中断无效"说明：<https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/concurrent/CompletableFuture.html>

**下一节预告**：1.3 会用 `java.net.http.HttpClient` 亲手发一次 LLM 请求——不借任何 SDK，自己拼 JSON、自己解 SSE 流。你会看到本节这套并发模型第一次真正变现：一个流式请求在等第一段 token 时，线程到底在哪儿。

---

## 修订记录

- 2026-12-06 初稿（JDK 21.0.8、12 核本机实测：11.4–13.3x 区间；CPU 反例 40ms vs 42ms）
- 2026-12-06 补实验 C（计时断言陷阱）与「workers=1」实测数据（18.4x）
