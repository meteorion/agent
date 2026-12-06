---
section: "5.5"
title: "用 W3C traceparent 串起全链路"
stage: 5
status: done
depth: L2
difficulty: 4
minutes: 100
milestone: M5
depends_on: ["5.4"]
produces:
  - "src/main/java/com/example/servicedesk/obs/Tracing.java"
verifies: "能凭 trace id 说出每个环节耗时"
part: null
updated: "2026-12-06"
---

# 5.5 用 W3C traceparent 串起全链路

## 0. 本节导航

**位置**：5.4 让质量"能守"，本节让性能"能看"。一次请求跨检索、模型、工具、回写四段——**哪段最贵，必须能一眼看出**。

**本节你将获得**

1. 一条真实时间线：`474ms` 拆成 `retrieve 83ms(17.5%) / llm 233ms(49.2%) / tool 124ms(26.2%) / writeback 31ms(6.5%)`（§7 输出）。
2. 一次**真实 HTTP 跳转**的传递验证：发出的 `traceparent` 与服务端收到的**逐字节相同**。
3. 一条纪律：**非法头必须丢弃，不能猜**——猜错会污染整条链路。
4. 三个规则：traceId 全链路不变、spanId 每跳新建、flags 带采样位。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 5.4 已完成 | `mvn test` | 181 个用例全绿（含本节 5 个） |
| 知道 HTTP 头怎么加 | 2.5 | —— |

**难度** ★★★★☆　**时长** 100 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：用户说"慢"，你只能说"再观察观察"。**

四个环节串行，谁都可能是瓶颈。**没有分解，你只能猜**——最常见的错误是"先优化模型"，而实际 26% 花在工具上。

**场景二：日志里有四行，但不知道是不是同一次请求。**

`retrieve 83ms`、`llm 233ms` 分属不同日志文件、不同线程。**没有 traceId，你只能按时间戳硬拼**，而并发时时间戳会骗人。

**场景三：跨进程之后彻底断了。**

网关一个 traceId，Agent 一个，A2A 对端又一个。**三个 trace 拼不成一条链**，因为它们本来就不是同一个。

---

## 2. 核心概念与架构设计

### 2.1 类比：快递单号

| 快递 | 本节 |
|---|---|
| 一个订单号贯穿全程 | `traceId` 全链路不变 |
| 每次转运生成子单号 | `spanId` 每跳新建 |
| 转运单上带着订单号 | HTTP 头 `traceparent` |
| 单号造假 → 包裹查不到 | 非法头 → 链路污染 |

> **这个类比在哪儿失效**：快递是**一个包裹**在动；一次 Agent 请求会**扇出**（并列调三个工具）。所以一条 trace 下会有**并行的多个 span**——本节的时间线是串行的，并行时总耗时 < 各段之和。

### 2.2 格式与规则

```
traceparent: 00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01
             │  │                                │                │
           版本 traceId（32 hex，全链路不变）      spanId（16 hex）   flags（01=采样）
```

| 规则 | 违反的后果 |
|---|---|
| traceId 32 位 hex 且非全零 | 后端拒收 / 无法关联 |
| spanId 16 位 hex，每跳新建 | 分不清哪一段 |
| 版本 `00`，非法版本丢弃 | 解析歧义 |
| 非法头 → **丢弃** | 猜错会污染整条链路 |

### 2.3 传播的两条路径

| 路径 | 做法 | 常见坑 |
|---|---|---|
| 进程内 | 显式传 `TraceContext`（本节做法） | 用 `ThreadLocal` 时**线程池不继承** |
| 跨进程 | HTTP 头 `traceparent` | 只在入口生成、忘了往下带 |

**本节演示跨进程**：起一个只做回显的 HTTP 服务，把 header 发过去再取回来——**逐字节相同**才算传播成功。

### 2.4 边界：本节不替代 APM

- **不做采样策略**：只解析 flags 的第 1 位，不做概率采样。
- **不做 span 树**：本节是线性列表；真实链路有父子关系（`parentSpanId`）。
- **不做导出**：不接 Jaeger/OTLP，只打印时间线。
- **不测资源**：CPU/内存不在本节。

---

## 3. 环境与版本

**无新依赖**：`java.security.SecureRandom` + `java.net.http`。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

**本节验证过的版本组合**：JDK 21.0.8 / 181 个测试。

---

## 4. 代码实战

### 4.1 `Tracing.java`（核心）

```java
// file: src/main/java/com/example/servicedesk/obs/Tracing.java（核心节选）
public record TraceContext(String traceId, String spanId, int flags) {

    public String header() {
        return "00-" + traceId + "-" + spanId + "-" + String.format(Locale.ROOT, "%02x", flags);
    }

    /** 派生下一跳：traceId 不变，spanId 新建。 */
    public TraceContext child() {
        return new TraceContext(traceId, newSpanId(), flags);
    }
}

/** 解析 traceparent；非法返回 empty（不要猜）。 */
public static Optional<TraceContext> parse(String header) {
    if (header == null) {
        return Optional.empty();
    }
    String[] parts = header.strip().split("-");
    if (parts.length != 4) {
        return Optional.empty();
    }
    String version = parts[0];
    String traceId = parts[1];
    String spanId = parts[2];
    if (!"00".equals(version) || traceId.length() != 32 || spanId.length() != 16) {
        return Optional.empty();
    }
    if (!isHex(traceId) || !isHex(spanId) || traceId.chars().allMatch(c -> c == '0')) {
        return Optional.empty();
    }
    try {
        int flags = Integer.parseInt(parts[3], 16);
        return Optional.of(new TraceContext(traceId, spanId, flags));
    } catch (NumberFormatException e) {
        return Optional.empty();
    }
}
```

### 4.2 时间线（`Tracer`）

```java
public <T> T span(String name, TraceContext ctx, Supplier<T> body) {
    long start = System.nanoTime();
    try {
        return body.get();
    } finally {
        spans.add(new Span(name, ctx.traceId(), ctx.spanId(), start, System.nanoTime()));
    }
}
```

### 4.3 测试

`obs/TracingTest` 共 5 个用例：往返一致、子 span 保持 traceId、非法头丢弃（5 种）、合法头解析、Tracer 共享同一 trace。

---

## 5. 逐块拆解

**① 为什么 traceId 不能每跳新建**

因为它的唯一作用就是**关联**。每跳新建 = 每段一个独立 trace，等于没有链路。**这是最常见、也最容易犯的错**（§8 坑 1）。

**② 为什么 spanId 必须每跳新建**

因为要靠它区分"哪一段花了多久"。复用 spanId 会让两段耗时叠在一起，时间线变成一坨。

**③ 为什么非法头要丢弃，而不是"尽力解析"**

因为猜错会**把两条无关的链路连起来**。丢掉的代价是"这次没关联"，猜错的代价是"关联错了"——后者更难排查。

**④ 为什么 `00` 版本才收**

版本位是**扩展点**：未来 `01` 可能改变格式。接受未知版本等于按当前格式解读未来格式，必然出错。

**⑤ 为什么 flags 是十六进制两位**

W3C 规范里它是位图：`01` = sampled。本节只解析不用，但**打印时必须保留**——否则下游会以为没采样。

**⑥ 为什么时间线要打印百分比**

因为绝对毫秒**不说明优先级**。`233ms` 和 `124ms` 看起来都还好，但**49.2% 与 26.2%** 立刻告诉你该先优化谁。

---

## 6. 「故意改坏它」对照实验

### 实验 A：每段用 `newTrace()`

四段各有自己的 traceId，`sameTrace()` 变 `false`——**这就是"没有链路"的样子**。

### 实验 B：四段共用一个 spanId

时间线能打印，但四行 span 相同，**你无法回答"哪一段慢"**。

### 实验 C：猜非法头

把 `00-abc-def-01` "尽力解析"成 traceId=`abc`、spanId=`def`，然后带着它继续调用。下游若严格校验会拒收，若不校验会存进一条**永远拼不上的链路**——两种都比丢掉更糟。

---

## 7. 验证与预期输出

```powershell
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.TracingDemo
```

实测输出（原文，完整）：

```
入口 traceparent: 00-844b1873fb76fe381303807b11bda488-01f3b196e76553c8-01

=== 时间线 ===
  retrieve     83ms  17.5%  span=9958fdfe13a0c287
  llm         233ms  49.2%  span=ba9b7842154fa408
  tool        124ms  26.2%  span=e5f68aea1795ea9c
  writeback    31ms   6.5%  span=43da72653842307a
  总计 474ms，同一条链路: true

=== 跨进程传递（真实 HTTP 一跳）===
  发出: 00-844b1873fb76fe381303807b11bda488-d29c1762875c5ac0-01
  收到: 00-844b1873fb76fe381303807b11bda488-d29c1762875c5ac0-01
  traceId 一致: true

=== 非法头：丢弃而不猜 ===
  ""                                             解析结果=false
  "00-abc-def-01"                                解析结果=false
  "ff-844b1873fb76fe381303807b11bda488-01f3b196e76553c8-01" 解析结果=false
  "00-00000000000000000000000000000000-01f3b196e76553c8-01" 解析结果=false
```

**四个读数**

| 读数 | 含义 |
|---|---|
| `llm 49.2%` | **模型是大头**——优化顺序应该是 llm > tool > retrieve |
| `总计 474ms`，四段和 471ms | 串行执行，总耗时≈各段之和（并行时会小于） |
| 发出与收到逐字节相同 | 跨进程传播成立 |
| 四种非法头全 `false` | 不猜、不污染 |

跑测试：

```
[INFO] Tests run: 5 ... TracingTest
[INFO] Tests run: 181, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：只在入口生成，忘了往下传

**现象**：网关有 trace，Agent 日志里没有。

**根因**：入口解析了 header，但调用下游时没再写回去。

**修法**：**统一出口**（拦截器/HTTP 客户端包装）自动带 header，而不是每个调用点手写。

### 坑 2：跨线程/线程池丢失上下文

**现象**：虚拟线程里打日志，traceId 是空的。

**根因**：`ThreadLocal` 不继承到线程池里的新线程。

**修法**：显式传 `TraceContext`（本节做法）或用支持上下文传播的 executor；**2.5 的虚拟线程执行器尤其要注意**。

### 坑 3：把 traceId 当业务 id

**现象**：客服拿 traceId 查工单，查不到；重试后 traceId 变了。

**根因**：trace 是**观测标识**，重试会新建；业务要用 3.4 的 `requestId`。

**修法**：审计/幂等用 `requestId`，排查性能用 `traceId`，两者都打日志但不要混用。

### 坑 4：采样后仍打全量日志

**现象**：链路数据把磁盘写满。

**根因**：flags 说"没采样"，日志照打。

**修法**：按 flags 决定日志级别（未采样只打 WARN/ERROR）；**采样是成本控制，不是可选项**。

---

## 9. 自检与作业

**Q1：为什么并行调用时"总耗时 < 各段之和"？**

<details><summary>答案</summary>

因为 span 有重叠。本节是串行演示（474 ≈ 83+233+124+31=471）；2.1 的并列工具调用并行时，两个 200ms 的 span 重叠，总耗时约 200ms 而不是 400ms。**所以时间线必须能画并行，不能只看求和。**

</details>

**Q2：traceId 需要加密/签名吗？**

<details><summary>答案</summary>

不需要加密（它不含敏感信息），但要**防伪造**：内部服务间应校验格式并只信任来自网关的 traceparent，否则外部可以注入任意 traceId 污染链路。

</details>

**Q3：本节实现能直接上生产吗？**

<details><summary>答案</summary>

不能，它缺：采样、span 父子关系、导出（OTLP）、 baggage。**它的价值是让你理解 header 语义**；生产用 Micrometer Tracing / OpenTelemetry SDK，但语义与本节一致。

</details>

**动手任务（做到这步算通过）**

把 `traceparent` 接进 4.2 的 A2A 调用：`A2aClient.delegate` 带上当前 trace 的 header，`A2aServer` 读取并打印。

通过标准：

- 客户端与服务端日志里的 traceId 相同；
- 服务端把收到的 spanId 作为 parent，生成自己的 spanId；
- `mvn test` 断言：两次调用分别是两条 trace（traceId 不同），但每条内部一致。

**拓展挑战**

实现**简单概率采样**：`Tracer.newTrace(sampleRate)`，按比例决定 flags 是 `01` 还是 `00`；跑 1000 次统计比例。

然后回答：**如果下游只在"采样"时才记 span，你怎么保证错误请求一定被记录？**（提示：错误优先采样——先记，出错时强制标记。）

---

## 10. 本节小结与延伸

**三行回顾**

1. **一条 trace 靠两个 id**：traceId 不变（关联）、spanId 每跳新建（分段）；非法头丢弃，不猜。
2. **时间线要带百分比**：`474ms` 里 `llm 49.2%`——**优化顺序由占比决定，不由绝对耗时决定**。
3. **跨进程靠 header**：本节真实 HTTP 一跳验证"发出=收到"；进程内靠显式传递（`ThreadLocal` 在线程池里会丢）。

**延伸阅读**

- W3C Trace Context 规范：<https://www.w3.org/TR/trace-context/>
- OpenTelemetry 的上下文传播与采样：<https://opentelemetry.io/docs/concepts/signals/traces/>
- 我们的实现：`servicedesk-agent-java/src/main/java/com/example/servicedesk/obs/Tracing.java`

**下一节预告**：5.6 **护栏**——输入输出双向拦截：注入、越权、批量提取、PII 泄露。质量有门禁、性能有追踪，接下来要防"被恶意使用"。

---

## 修订记录

- 2026-12-06 初稿（实测：四段 474ms，llm 49.2%；跨进程 echo 逐字节一致；四种非法头全部丢弃；181 个测试）
