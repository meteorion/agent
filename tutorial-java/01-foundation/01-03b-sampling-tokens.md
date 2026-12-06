---
section: "1.3b"
title: "采样参数、token 计数与「被截断的输出」"
stage: 1
status: done
depth: L2
difficulty: 3
minutes: 75
milestone: M1
depends_on: ["1.3"]
produces:
  - "src/main/java/com/example/servicedesk/llm/Tokens.java"
  - "src/main/java/com/example/servicedesk/devtools/TokensDemo.java"
verifies: "能用真实分词器校准成本，并说清 temperature/seed/max_tokens/stop 各自解决什么"
part: null
updated: "2026-12-06"
---

# 1.3b 采样参数、token 计数与「被截断的输出」

## 0. 本节导航

**位置**：1.3 跑通了裸调用，但那次报的"89 token / ¥0.000730"是**土办法估的**。本节换成真正的 BPE 分词器，把这个数校准；同时把五个采样参数逐个跑出可观测的后果——尤其是 `max_tokens`，它会让回答**腰斩却又不报错**。

**本节你将获得**

1. 用 jtokkit（`o200k_base` 词表）算出真实 token：**1.3 报的 89，实际是 64**，费用从 ¥0.000730 修正为 ¥0.000530（土办法高估约 38%）。
2. 看清土办法在三种文本上的误差：英文 +22.2%、中文 +36.4%、混合 +16.7%。
3. 说清 `temperature` / `top_p` / `seed` / `max_tokens` / `stop` 各自解决什么、什么时候会害你。
4. 学会唯一可靠的截断判据：**`finish_reason == "length"`**，而不是"我觉得句子没说完"。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 1.3 已完成 | `mvn test` | 15 个用例全绿（含本节 6 个） |
| 能拉新依赖 | `mvn -q dependency:resolve` | 不报 `Could not transfer artifact` |

**难度** ★★★☆☆　**时长** 75 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：账单比你的日志高 38%。**

1.3 里客户端报 `completion=89 tokens`、费用 `¥0.000730`。那是用"ASCII 4 字符 1 token、中文 1 字符 1 token"数出来的。真分词器算完整回答是 **64 tokens**——你的月账单如果按 10 万次调用算，差的是几十块钱；按百万次算，差的是一个季度的预算。**估算法本身没错，错在没人校准过它。**

**场景二：回答看着挺顺，其实是半句。**

你把 `max_tokens` 设成 20，接口返回 200、有内容、没有异常。用户拿到的是：

```
重置 VPN 密码分三步：第一，打开自助服务门
```

——"门"后面没了。**接口不会告诉你它被截断了**，除非你看 `finish_reason`。而绝大多数代码只读 `content`。

**场景三：以为 `temperature=0` 就等于可复现。**

你把温度调到 0，跑两遍，结果还是不一样。因为确定性还依赖 `seed`（而且很多实现根本不保证跨版本稳定）。**采样参数不是"调一调试试"，每个都有明确的适用条件。**

三件事都指向同一个技能：**知道这些数字和参数从哪来、边界在哪。**

---

## 2. 核心概念与架构设计

### 2.1 类比：切菜

分词器不是"按字符数分"，而是**按词表里出现过的片段切**，像厨师切菜：

| 切菜 | 分词 |
|---|---|
| 菜谱里有哪些刀法，决定怎么切 | 词表里有哪些子词（BPE 合并出来的），决定怎么切 |
| "西红柿"可能一刀，也可能先切"西红"再切"柿" | "重置"可能 1 token，也可能 2 token |
| 换一把刀（换词表）切法就变了 | 换模型（换词表）token 数就变了 |

> **这个类比在哪儿失效**：厨师切完还是那道菜；分词器切完**会丢失原始字节边界**——`decode` 回来的字符串可能不再是合法 UTF-8 前缀（这正是 §6 里"末尾断在词中间"的原因）。

### 2.2 一次调用里，钱花在哪

```
请求 ──▶ [ prompt tokens × 输入单价 ] ──▶ 模型
                                        │
                                        ├─ 生成 N 个 token（each = 一次前向）
                                        │    └─ 命中 max_tokens 就停，finish_reason=length
                                        │    └─ 命中 stop 序列就停，finish_reason=stop
                                        ▼
响应 ◀── [ completion tokens × 输出单价 ]
```

**关键**：`max_tokens` 限制的是**输出**，不是输入。输入超长是另一个问题（上下文窗口），报错方式完全不同。

### 2.3 五个参数，各自解决什么

| 参数 | 解决什么 | 典型值 | 什么时候害你 |
|---|---|---|---|
| `temperature` | 输出随机性。低=稳定，高=发散 | 工单类 0.0–0.3 | 调到 1.0 还要求"回答必须一致"——自相矛盾 |
| `top_p` | 只从累积概率前 p 的候选里采样（核采样） | 0.9–1.0 | 与 temperature 同时大幅调整，效果互相抵消，调参变成玄学 |
| `seed` | 请求确定性（同 seed 尽量同输出） | 固定整数 | 以为它保证**跨版本/跨厂商**稳定——不保证 |
| `max_tokens` | 输出上限（也影响成本上限） | 512–2048 | 设太小 → 回答腰斩且不报错；设太大 → 单次成本失控 |
| `stop` | 遇到指定序列立即停 | `["\n\n", "。"]` | 用会出现在正文里的词当 stop（如 `"的"`），回答被莫名截断 |

### 2.4 边界：这些结论什么时候不成立

- **token ≠ 字数 ≠ 字符数**。中文平均约 0.67 token/字（本节实测 22/33），但生僻字、emoji、代码会显著更高。
- **词表会变**。本节用 `o200k_base`（GPT-4o 系列词表）；换到别的模型，同一段话的 token 数可能差 20% 以上。所以本节测试断言的是**关系**（"真分词 < 土办法"），不是具体数字。
- **本节的 mock 是按 token 上限裁字符**，真实模型是按 token 边界裁——两者"截断效果"一致，但边界位置会有细微差别。

---

## 3. 环境与版本

本节引入第一个**不由 Spring Boot BOM 管理**的依赖。

### 3.1 加依赖（版本必须自己写）

```xml
<!-- pom.xml -->
<properties>
  <java.version>21</java.version>
  <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
  <!-- 不由 Spring Boot BOM 管理的依赖，版本必须自己写在这里 -->
  <jtokkit.version>1.1.0</jtokkit.version>
</properties>

<dependencies>
  <!-- 1.3b：真正的 BPE 分词器（cl100k / o200k） -->
  <dependency>
    <groupId>com.knuddels</groupId>
    <artifactId>jtokkit</artifactId>
    <version>${jtokkit.version}</version>
  </dependency>
</dependencies>
```

**为什么不能像前面那样省略 `<version>`**：`spring-boot-starter-parent` 的 BOM 只覆盖 Boot 选定的库；`jtokkit` 不在里面。省略版本会直接报：

```
[ERROR] 'dependencies.dependency.version' for com.knuddels:jtokkit:jar is missing
```

验证：

```powershell
mvn -q dependency:resolve
```

预期无输出（`-q` 下成功即静默）。实测 `EXIT=0`。

### 3.2 本节验证过的版本组合

| 组件 | 版本 | 来源 |
|---|---|---|
| JDK | 21.0.8 | 本机 |
| jtokkit | **1.1.0** | Maven Central（实测可解析） |
| 词表 | `o200k_base`（`ModelType.GPT_4O`） | jtokkit 内置 |

---

## 4. 代码实战

### 4.1 `Tokens.java`（新增）

```java
// file: src/main/java/com/example/servicedesk/llm/Tokens.java
package com.example.servicedesk.llm;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingResult;
import com.knuddels.jtokkit.api.ModelType;

public final class Tokens {

    private static final Encoding ENCODING =
            Encodings.newDefaultEncodingRegistry().getEncodingForModel(ModelType.GPT_4O);

    private Tokens() {
    }

    /** 词表名字，例如 o200k_base。它决定了同一段文字会数出多少 token。 */
    public static String encodingName() {
        return ENCODING.getName();
    }

    public static int count(String text) {
        return text == null || text.isEmpty() ? 0 : ENCODING.countTokens(text);
    }

    /**
     * 按 token 上限截断文本。
     *
     * <p>返回的是"解码回来的字符串"，它可能比原文本短、且末尾刚好断在词中间。
     */
    public static String truncate(String text, int maxTokens) {
        if (text == null || text.isEmpty() || maxTokens <= 0) {
            return "";
        }
        EncodingResult result = ENCODING.encode(text, maxTokens);
        return ENCODING.decode(result.getTokens());
    }

    /** 1.3 的土办法，保留下来只为对照。 */
    public static int naiveCount(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        double tokens = 0;
        for (int i = 0; i < text.length(); i++) {
            tokens += text.charAt(i) < 128 ? 0.25 : 1.0;
        }
        return Math.max(1, (int) Math.ceil(tokens));
    }

    /** 土办法相对真实值的误差百分比（正数表示高估）。 */
    public static double naiveErrorPercent(String text) {
        int real = count(text);
        if (real == 0) {
            return 0;
        }
        return (naiveCount(text) - real) * 100.0 / real;
    }
}
```

### 4.2 在 1.3 的客户端上加三个增量

**增量一：`ChatResult` 增加 `finishReason`，并给一个语义化判断**

```java
    /** 一次调用的结果：内容 + 用量 + 耗时 + 花的钱 + 为什么结束。 */
    public record ChatResult(
            String content,
            int promptTokens,
            int completionTokens,
            long elapsedMillis,
            double costCny,
            boolean streamed,
            String finishReason) {

        /** 被 max_tokens 截断。这是"回答看起来正常、其实少了半句"的唯一可靠信号。 */
        public boolean truncated() {
            return "length".equals(finishReason);
        }
    }
```

**增量二：`Sampling` 记录采样参数（不可变，带 `withXxx` 链式写法）**

```java
    public record Sampling(
            double temperature,
            double topP,
            int maxTokens,
            Integer seed,
            java.util.List<String> stop) {

        public static Sampling defaults() {
            return new Sampling(0.2, 1.0, 1024, null, java.util.List.of());
        }

        public Sampling withMaxTokens(int value) {
            return new Sampling(temperature, topP, value, seed, stop);
        }

        public Sampling withSeed(int value) {
            return new Sampling(temperature, topP, maxTokens, value, stop);
        }

        public Sampling withStop(java.util.List<String> value) {
            return new Sampling(temperature, topP, maxTokens, seed, value);
        }
    }
```

**增量三：请求体由 `buildBody` 统一拼，并对外暴露预览**

```java
    /** 请求体的真实样子。"参数到底发出去没有"，打印它比猜快。 */
    public String requestBodyPreview(String prompt, Sampling sampling) {
        return buildBody(prompt, false, sampling);
    }

    String buildBody(String prompt, boolean stream, Sampling sampling) {
        StringBuilder sb = new StringBuilder(160 + prompt.length());
        sb.append("{\"model\":\"").append(escape(model)).append("\",");
        sb.append("\"stream\":").append(stream).append(',');
        sb.append("\"temperature\":").append(sampling.temperature()).append(',');
        sb.append("\"top_p\":").append(sampling.topP()).append(',');
        sb.append("\"max_tokens\":").append(sampling.maxTokens()).append(',');
        if (sampling.seed() != null) {
            sb.append("\"seed\":").append(sampling.seed()).append(',');
        }
        if (!sampling.stop().isEmpty()) {
            sb.append("\"stop\":[");
            for (int i = 0; i < sampling.stop().size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append('"').append(escape(sampling.stop().get(i))).append('"');
            }
            sb.append("],");
        }
        sb.append("\"messages\":[{\"role\":\"user\",\"content\":\"").append(escape(prompt)).append("\"}]}");
        return sb.toString();
    }

    private static String findFinishReason(String text) {
        Matcher matcher = FINISH_REASON.matcher(text);
        return matcher.find() ? matcher.group(1) : null;
    }
```

对应的正则与重载签名（与 1.3 的 `complete`/`stream` 并存，不破坏旧调用）：

```java
    private static final Pattern FINISH_REASON = Pattern.compile("\"finish_reason\"\\s*:\\s*\"([^\"]*)\"");

    public ChatResult complete(String prompt) { return complete(prompt, Sampling.defaults()); }
    public ChatResult complete(String prompt, Sampling sampling) { /* ... */ }
    public ChatResult stream(String prompt, Consumer<String> onToken) { return stream(prompt, Sampling.defaults(), onToken); }
    public ChatResult stream(String prompt, Sampling sampling, Consumer<String> onToken) { /* ... */ }
```

### 4.3 服务端要真的"听话"（`MockLlmServer` 增量）

```java
    // 1.3b 起，服务端要真的尊重 max_tokens 与 stop，否则"截断"这件事无从观察
    java.util.List<String> stops = stopSequencesOf(body);
    int maxTokens = intOf(body, MAX_TOKENS, Integer.MAX_VALUE);
    String answer = applyStop(CANNED_ANSWER, stops);
    String finishReason = "stop";
    if (roughTokens(answer) > maxTokens) {
        answer = cutToTokens(answer, maxTokens);
        finishReason = "length";
    }

    /** 遇到任一 stop 序列就截到它前面——这就是"模型自己停住"的本地等价物。 */
    static String applyStop(String answer, java.util.List<String> stops) {
        int cut = -1;
        for (String stop : stops) {
            if (stop.isEmpty()) {
                continue;
            }
            int index = answer.indexOf(stop);
            if (index >= 0 && (cut < 0 || index < cut)) {
                cut = index;
            }
        }
        return cut < 0 ? answer : answer.substring(0, cut);
    }

    /** 按 token 上限裁字符（替身足够用；真实模型是按 token 边界裁的）。 */
    static String cutToTokens(String answer, int maxTokens) {
        String candidate = answer;
        while (!candidate.isEmpty() && roughTokens(candidate) > maxTokens) {
            candidate = candidate.substring(0, candidate.length() - 1);
        }
        return candidate;
    }
```

流式还要补一帧 `finish_reason`（OpenAI 的形状是单独一帧、`delta` 为空）：

```java
            String finishFrame = "data: {\"id\":\"mock-1\",\"choices\":[{\"index\":0,\"delta\":{},"
                    + "\"finish_reason\":\"" + finishReason + "\"}]}\n\n";
            out.write(finishFrame.getBytes(StandardCharsets.UTF_8));
```

### 4.4 演示入口

`devtools/TokensDemo.java`（完整文件在仓库里）依次打印：词表名、三种文本的校准表、按 40 token 截断的效果、请求体预览、`max_tokens=20` 的腰斩、`stop=["。"]` 的提前停、流式下的 `finish_reason`、以及"1.3 那笔账的真实值"。

---

## 5. 逐块拆解

**① 为什么 `ModelType.GPT_4O` 而不是写死 `CL100K_BASE`**

词表跟着模型走。`GPT_4O` 对应 `o200k_base`，`GPT_3_5_TURBO` 对应 `cl100k_base`。**写死词表名而不绑定模型，等于假设"换模型时 token 数不变"**——这个假设在跨代模型上经常不成立（o200k 对中文更友好，同一段话 token 数明显更少）。

**② `encode(text, maxTokens)` 比 `encode(text)` 好在哪**

`EncodingResult` 同时给你三样东西：截断后的 token 列表、`isTruncated()`、`getLastProcessedCharacterIndex()`。**它保证"按 token 边界切"，不会把一个 token 切成两半**。自己用 `substring` 截字符是错的——你会切出半个 UTF-8 字符，或者切在一个 token 中间让下一次请求的 token 数对不上。

**③ 为什么截断后的末尾会"断在词中间"**

因为 token 是**字节级 BPE** 的产物，不是字符。`decode` 把 token 还原成字符时，最后一个 token 可能只是某个词的一部分（本节的例子停在 `开通 vpn-reset`，后面的"角色"没了）。所以：**截断文本只能当"发送上限"，不能当"完整句子的前缀"** 展示给用户。

**④ `finish_reason` 的三个取值**

| 值 | 含义 | 你该做什么 |
|---|---|---|
| `stop` | 正常结束（模型自己说完，或命中 stop 序列） | 正常落库 |
| `length` | 撞上 `max_tokens` 被切断 | **不要当完整回答**：重试加长、或明确告诉用户"回答不完整" |
| `content_filter`（部分厂商） | 被内容策略截停 | 走拒答/人工分支 |

本节实测：`max_tokens=20` → `length`；`stop=["。"]` → `stop` 且内容不含句号。

**⑤ 为什么 `seed` 是 `Integer` 而不是 `int`**

因为"不传"和"传 0"是两件事。用包装类型表达"没有这个字段"，`buildBody` 里就是 `if (sampling.seed() != null)`。**用 `int` 默认 0 会让每次请求都带上 `"seed":0`**——有的实现会因此进入确定性模式，行为与你以为的默认值完全不同。

**⑥ 为什么 `top_p` 默认 1.0**

`top_p=1.0` 表示不裁剪候选集，即"核采样关闭"。默认关闭、需要时才开，比默认 0.9 更安全：**两个随机性旋钮（temperature 与 top_p）同时被调低，会让输出变得又呆又不稳定**，而新手往往不知道自己在同时拧两个。

---

## 6. 「故意改坏它」对照实验

### 实验 A：把 `max_tokens` 设成 20

```powershell
java -cp "target\classes;$env:USERPROFILE\.m2\repository\com\knuddels\jtokkit\1.1.0\jtokkit-1.1.0.jar" `
  com.example.servicedesk.devtools.TokensDemo
```

实测输出（原文，节选）：

```
=== ⑤ max_tokens=20：回答被腰斩，但接口不报错 ===
完整回答 : 89 tokens（土办法口径）, finish_reason=stop, truncated=false
完整内容 : 重置 VPN 密码分三步：第一，打开自助服务门户并登录；第二，在「账号安全」里选择重置 VPN 凭据；第三，用手机验证码确认后重新连接。如果第二步提示无权限，请让主管在 IAM 里给你开通 vpn-reset 角色。
受限回答 : 20 tokens（土办法口径）, finish_reason=length, truncated=true
受限内容 : 重置 VPN 密码分三步：第一，打开自助服务门
内容缩短 : 79%（用户看到的东西少了这么多）
```

**注意**：HTTP 200、无异常、`content` 非空。**如果你只读 `content`，你会把这句话原样写进工单**，用户照着做，做到"打开自助服务门"就没了。

### 实验 B：`stop=["。"]`

```
=== ⑥ stop=["。"]：模型在句号前自己停住 ===
finish_reason=stop, 内容长度=67, 含句号=false
停在 : 重置 VPN 密码分三步：第一，打开自助服务门户并登录；第二，在「账号安全」里选择重置 VPN 凭据；第三，用手机验证码确认后重新连接
```

`finish_reason` 是 `stop`（不是 `length`）——**同样是"没说完"，原因完全不同**。判断"要不要补一句"时，这两个值的处理策略不一样：`length` 可以加大上限重试，`stop` 重试只会得到同样的结果。

### 实验 C：把 stop 设成会出现在正文里的词

把 `withStop(List.of("。"))` 改成 `withStop(List.of("的"))`。你会发现回答在第一个"的"之前就断了（如果正文里有"的"）。**这就是"用高频字当 stop"的代价**——它不会报错，只是让回答莫名其妙短一截。

---

## 7. 验证与预期输出

### 7.1 校准表（本节最重要的一张表）

```
=== ① 分词器 ===
词表: o200k_base（不同模型的词表不同，token 数也不同）

=== ② 土办法 vs 真分词器 ===
类型     字符数    土办法      真分词器     土办法误差
英文     44       11         9          +22.2%
中文     33       30         22         +36.4%
混合     60       21         18         +16.7%
```

读法：**土办法在三种文本上都高估**，中文最狠（+36.4%）。高估意味着"预检通过、实际更省"——听起来无害，但它同时意味着你**对成本没有准确的数**，做预算和告警阈值时全靠猜。

### 7.2 截断

```
=== ③ 按 40 token 截断 ===
原文     : 100 字符 / 62 tokens
截断后   : 69 字符 / 40 tokens
截断后末尾: 开通 vpn-reset
```

100 字符 → 69 字符，因为中文平均 0.62 token/字符，40 token 大约对应 65 字符。

### 7.3 回到 1.3 那笔账

```
=== ⑧ 回到 1.3 的账：89 token 到底是多少 ===
1.3 报的 89 是土办法；真分词器算完整回答 = 64 tokens
所以 1.3 那次调用真实费用应为 ¥0.000530（而非 ¥0.000730）
```

**这正是本节的验收点**：同一个回答，两种口径差 ¥0.0002；放大到百万次调用，差 ¥200。

### 7.4 跑测试

```powershell
mvn test
```

实测输出（节选）：

```
[INFO] Tests run: 3, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 2.147 s -- in com.example.servicedesk.concurrency.AsyncDemoTest
[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 4.641 s -- in com.example.servicedesk.config.AppPropertiesBindingTest
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.749 s -- in com.example.servicedesk.llm.RawLlmClientTest
[INFO] Tests run: 6, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 0.634 s -- in com.example.servicedesk.llm.TokensTest
[INFO] Tests run: 15, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：把"回答没说完"当成模型能力问题

**现象**：工单里存的答复经常在中间断掉；用户投诉"答到一半"。你换了更大的模型、改了 prompt，都没用。

**定位**：查 `finish_reason`。

```java
if (result.truncated()) {
    log.warn("回答被截断: {} tokens, max_tokens={}", result.completionTokens(), sampling.maxTokens());
}
```

**根因**：`max_tokens` 设得太小（很多人从示例里抄了 `max_tokens: 256` 就再没改过）。**它是输出上限，不是"建议长度"**，撞上就硬切。

**修法**：按业务给足（工单答复 1024 起），并且**把 `truncated()` 当成一等状态处理**——要么加大上限重试一次，要么在答复里明说"内容不完整"。

### 坑 2：用字符数估 token，预算报警从第一天就不准

**现象**：成本告警阈值按 `字符数 / 4` 估，结果预算执行率永远偏低，季度末突然超支。

**定位**：拿 10 条真实请求，分别用 `Tokens.count()` 与你的估算方式算，打印差值分布。

**根因**：中文平均约 0.67 token/字符、英文约 0.2 token/字符，而"4 字符 1 token"对中文是 +36% 的高估、对英文是 +22%。**同一个公式不可能同时拟合两种语言。**

**修法**：本地估算只用于"发请求前预检"，最终账以服务端 `usage` 为准；需要精确预算的地方直接调 `Tokens.count()`（本节实测误差 0%）。

### 坑 3：`max_tokens` 与"上下文窗口"混为一谈

**现象**：为了"防止超长"，把 `max_tokens` 调到很小，结果回答质量断崖式下降。

**根因**：`max_tokens` 管的是**输出**；输入超上下文窗口是另一种错误（通常 400，`context_length_exceeded`），两者没有关系。

**修法**：输入侧用 `Tokens.count()` 预检 + 切分（1.6 的 RAG 切分就是干这个的）；输出侧按"一个完整答复需要多少"来设。

---

## 9. 自检与作业

**Q1：为什么土办法对中文高估 36%，对英文只高估 22%？**

<details><summary>答案</summary>

土办法对非 ASCII 一律按"1 字符 1 token"算，而 `o200k_base` 词表里常见汉字经常整字成词（1 字 = 1 token 或 2 字 = 1 token），实际约 0.67 token/字，于是高估约 50% 的"每字符成本"；英文的 `4 字符 1 token` 接近真实（约 4.9 字符/token），误差小。**结论：估算公式必须按语言分开校准。**

</details>

**Q2：`finish_reason=length` 时能不能直接重试？**

<details><summary>答案</summary>

能，但要**换策略**：加大 `max_tokens` 重试，或让模型"续写剩余部分"。原样重试只会得到同样的截断。另外要注意：重试会产生新的费用，且如果任务带副作用（写工单），重试必须幂等。

</details>

**Q3：`seed` 固定了，为什么两次输出还可能不同？**

<details><summary>答案</summary>

`seed` 只是"尽量确定性"的请求，不是契约。厂商侧批处理、并行采样、模型版本升级、浮点累加顺序都可能让结果变化。**要真正可复现，只能把"输入+模型版本+参数"全部固定，并把输出缓存下来**——而不是指望 seed。

</details>

**动手任务（做到这步算通过）**

给 `Tokens` 加一个 `fitToWindow(prompt, contextWindow, reserveForOutput)`：当 `prompt + 输出预留` 超过窗口时，**从尾部按 token 截断 prompt**，返回 `(截断后的 prompt, 被丢掉的 token 数)`。

通过标准：

- `上下文窗口=1000`、`输出预留=200`、prompt 为 1500 token 时，返回的 prompt ≤ 800 token；
- 用一条 JUnit 断言 `Tokens.count(结果) <= 800`；
- 打印"被丢掉 700 token"——**这个数就是你要在日志里记的"信息损失量"**。

**拓展挑战**

把 `Tokens` 的词表从 `GPT_4O` 换成 `GPT_3_5_TURBO`（`cl100k_base`），重新跑校准表。比较同一段中文在两种词表下的 token 数差异，并回答：**如果你的供应商悄悄换了模型，你的成本监控会第一时间发现吗？**

---

## 10. 本节小结与延伸

**三行回顾**

1. 土办法（4 字符/1 token）在中文上高估 36%、英文 22%；真实分词器把 1.3 的 89 token 修正为 64，费用从 ¥0.000730 降到 ¥0.000530。
2. `max_tokens` 撞上限时接口**照常返回 200**，唯一可靠判据是 `finish_reason == "length"`；被腰斩的回答会少 79% 的内容。
3. 五个参数各管一件事：`temperature`/`top_p` 管随机性，`seed` 管"尽量可复现"，`max_tokens` 管成本与长度，`stop` 管"停在哪"。**别同时拧两个随机性旋钮。**

**延伸阅读**

- jtokkit（Java 版 BPE 分词器）与词表说明：<https://github.com/knuddels/jtokkit>
- OpenAI 分词器说明（o200k_base / cl100k_base 的差异）：<https://platform.openai.com/docs/guides/text-generation>
- `finish_reason` 的语义：<https://platform.openai.com/docs/api-reference/chat/object>

**下一节预告**：1.4 会把 1.3 里那些"用正则从 JSON 里抠字段"的代码全部删掉——引入 Jackson，并且你会发现一个 Java 版独有的坑：**Spring Boot 4.2 默认给的是 Jackson 3，包名从 `com.fasterxml` 变成了 `tools.jackson`**，网上九成的 Jackson 教程直接抄会编译不过。

---

## 修订记录

- 2026-12-06 初稿（jtokkit 1.1.0 / o200k_base 实测：中文 22 tokens、英文 9、截断 62→40）
- 2026-12-06 修：拆开"max_tokens 截断"与"stop 提前停"两个实验（合并时 stop 被截断掩盖，观察不到）
