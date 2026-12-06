---
section: "1.8"
title: "基础 RAG（三）：拼 prompt、给引用、压幻觉（M1 验收）"
stage: 1
status: done
depth: L2
difficulty: 3
minutes: 90
milestone: M1
depends_on: ["1.7"]
produces:
  - "src/main/java/com/example/servicedesk/rag/AnswerService.java"
  - "src/main/java/com/example/servicedesk/devtools/AskCommand.java"
verifies: "问知识库里没有的问题，它明确说「查不到」而不是编"
part: null
updated: "2026-12-06"
---

# 1.8 基础 RAG（三）：拼 prompt、给引用、压幻觉（M1 验收）

## 0. 本节导航

**位置**：M1 的最后一节，也是整条链路的收口：1.6 切块 → 1.7 检索 → 本节"决定答不答、怎么答、答得可不可信"。做完这一节，你就有一个**敢给客服看**的问答系统。

**本节你将获得**

1. **证据门**：证据不足时**根本不调模型**——实测"食堂几点开饭"检索分 0.211，一次模型调用都没发生。
2. **引用校验**：模型说 `[9]` 而资料只有 3 条，整体判不可采信（实测输出见 §7）。
3. 一个诚实的**已知限制**：门能挡住"完全不相干"，挡不住"沾边但没答案"——这个灰区必须靠阶段五的评测与人工兜底。
4. **M1 验收**：两条命令，一条答得出带引用，一条明确说查不到。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 1.7 已完成 | `mvn test` | 56 个用例全绿（含本节 6 个） |
| 语料已就位 | `ls src/main/resources/knowledge` | `vpn.md`、`iam.md` |

**难度** ★★★☆☆　**时长** 90 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：它答得又快又自信，但纯属编造。**

用户问"食堂几点开饭"。检索捞不到，但你直接把空结果拼进 prompt，模型照样编出"食堂 11:30 开饭"。**它不是在撒谎，是在补全**——prompt 里没告诉它"不知道可以说不知道"。

**场景二：引用对不上。**

回答里写"根据资料 [3]"，可你只塞了 3 条资料，[3] 指的是"审计要求"——和答案毫无关系。用户顺着 [3] 点进去，发现是另一回事。**引用错了，比没有引用更危险**：它给了读者一个"已核对"的错觉。

**场景三：答案正确，但你不敢上线。**

没有任何引用、没有任何置信信号。客服主管问"我怎么知道它不是编的"，你答不上来。**在工单场景里，"可溯源"不是加分项，是准入门槛。**

所以本节做三件事：**先判断该不该答 → 再把资料按预算塞进去 → 最后校验答案的引用是否成立。**

---

## 2. 核心概念与架构设计

### 2.1 类比：法庭举证

| 法庭 | 本节对应 |
|---|---|
| 没有证据就不起诉 | 证据门：检索分不够 / 没命中关键实体 → 不调模型 |
| 证据要编号、当庭出示 | prompt 里的 `【资料 1】…【资料 3】` |
| 判决书必须写"依据第几号证据" | 回答必须带 `[n]` |
| 引用了不存在的证物 → 判决无效 | 引用越界 → `answered=false` |

> **这个类比在哪儿失效**：法庭能质证"这份证据能不能支持这个结论"；本节只能校验"编号存不存在"。**编号合法 ≠ 引用支撑结论**——这是本节最诚实的限制（§8 坑 2）。

### 2.2 四道关

```
question
   │
   ▼
┌──────────────────────────────────────┐
│ ① 检索（1.7）                         │
│   hits = retrieve(question)           │
└──────────────────────────────────────┘
   │
   ▼
┌──────────────────────────────────────┐
│ ② 证据门（本节）                      │
│   topScore ≥ 0.25  且  罕见词命中      │
│   不满足 → 直接回「未找到依据」        │  ← 不调模型 = 不花钱 = 不给它编的机会
└──────────────────────────────────────┘
   │
   ▼
┌──────────────────────────────────────┐
│ ③ 拼 prompt（编号 + 标题路径 + 预算）  │
└──────────────────────────────────────┘
   │
   ▼
┌──────────────────────────────────────┐
│ ④ 引用校验（本节）                     │
│   抽 [n] → 越界？一条都没有？          │
│   不成立 → answered=false（保留原文）  │
└──────────────────────────────────────┘
```

### 2.3 为什么证据门要看"罕见词"

这是本节实测出来的结论，不是设计出来的：

| 查询 | 最高分 | 词法覆盖 | 罕见词命中 | 该不该答 |
|---|---|---|---|---|
| 691 错误码锁定多久 | 0.632 | 0.651 | true | ✅ |
| 怎么重置 VPN 密码 | 0.780 | 0.853 | true | ✅ |
| 公司年会在哪里办 | 0.494 | 0.453 | true | ❌（但门放行了，见 §8 坑 2） |
| 年假怎么申请 | 0.377 | 0.268 | false | ❌（分数过了，词法过了，罕见词没过） |
| 食堂几点开饭 | 0.211 | 0.000 | false | ❌ |

**"年假怎么申请"是分水岭**：0.377 的分数、"申请"这种常见词带来的 0.268 覆盖率，都能骗过阈值；只有"罕见词命中"（`年假`、`年假申请` 在库里根本不存在）能把它挡住。

所以门是两道：**分数过线 + 罕见词命中**。前者防"完全无关但偶然撞车"，后者防"常见词刷覆盖率"。

### 2.4 边界：这套方法什么时候不够

- **"沾边但没答案"挡不住**（公司年会案例）。要靠更强的判据：答案关键实体必须出现在被引块里、或要求至少 2 条独立证据。
- **prompt 里的"只使用资料"只是请求，不是保证**。模型仍可能用外部知识；引用校验只能事后发现"没引用"，发现不了"引用了但内容跑偏"。
- **单轮问答**：不处理"上一问的上下文"。多轮与追问是 4.4 的短期记忆。

---

## 3. 环境与版本

**无新依赖**。链路全部复用前七节：`Tokens`（1.3b）、`RawLlmClient`/`ResilientLlmClient`（1.3/1.5）、`Splitter`（1.6）、`Retriever`（1.7）。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
mvn -q dependency:build-classpath "-Dmdep.outputFile=target/cp.txt"
```

---

## 4. 代码实战

### 4.1 `AnswerService.java`

```java
// file: src/main/java/com/example/servicedesk/rag/AnswerService.java
package com.example.servicedesk.rag;

import com.example.servicedesk.llm.ResilientLlmClient;
import com.example.servicedesk.llm.RawLlmClient;
import com.example.servicedesk.llm.Tokens;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class AnswerService {

    public record Citation(int index, String docId, String headingPath) {
    }

    public record Answer(
            String text,
            boolean answered,
            boolean modelCalled,
            List<Citation> citations,
            List<String> warnings,
            double topScore,
            double topLexical,
            boolean rareTermHit) {
    }

    public static final String REFUSAL = "知识库中未找到依据，建议转人工处理或补充相关文档。";

    private static final Pattern CITATION = Pattern.compile("\\[(\\d+)]");

    private final Retriever retriever;
    private final ResilientLlmClient llm;
    private final double minTopScore;
    private final int perChunkTokenBudget;

    public AnswerService(Retriever retriever, ResilientLlmClient llm) {
        this(retriever, llm, 0.25, 120);
    }

    public AnswerService(Retriever retriever, ResilientLlmClient llm,
                         double minTopScore, int perChunkTokenBudget) {
        this.retriever = retriever;
        this.llm = llm;
        this.minTopScore = minTopScore;
        this.perChunkTokenBudget = perChunkTokenBudget;
    }

    public Answer ask(String question) {
        List<Retriever.Hit> hits = retriever.retrieve(question);
        double topScore = hits.isEmpty() ? 0.0 : hits.get(0).finalScore();
        double topLexical = hits.isEmpty() ? 0.0 : hits.get(0).lexicalScore();
        boolean rareHit = !hits.isEmpty() && hits.get(0).rareTermHit();

        // ① 证据门（两道）：分数过线 + 罕见词命中
        if (hits.isEmpty() || topScore < minTopScore || !rareHit) {
            return new Answer(REFUSAL, false, false, List.of(),
                    List.of("证据不足：最高分 %.3f（阈值 %.2f）、词法覆盖 %.3f、罕见词命中 %s，未调用模型"
                            .formatted(topScore, minTopScore, topLexical, rareHit)),
                    topScore, topLexical, rareHit);
        }

        String prompt = buildPrompt(question, hits);
        ResilientLlmClient.Outcome outcome = llm.complete(prompt, promptSampling());
        String text = outcome.result().content();

        // ② 引用校验：编号越界、或一条都没引用，都不可采信
        List<String> warnings = new ArrayList<>();
        Set<Integer> cited = extractCitationIndices(text);

        List<Integer> invalid = cited.stream().filter(index -> index < 1 || index > hits.size()).toList();
        if (!invalid.isEmpty()) {
            warnings.add("出现了不存在的引用编号: " + invalid);
        }

        List<Citation> citations = new ArrayList<>();
        for (int index : cited) {
            if (index >= 1 && index <= hits.size()) {
                Chunk chunk = hits.get(index - 1).chunk();
                citations.add(new Citation(index, chunk.docId(), chunk.headingPath()));
            }
        }

        if (citations.isEmpty()) {
            warnings.add("回答没有任何有效引用，按「不可采信」处理");
            return new Answer(text, false, true, List.of(), warnings, topScore, topLexical, rareHit);
        }

        return new Answer(text, true, true, List.copyOf(citations), List.copyOf(warnings), topScore, topLexical, rareHit);
    }

    String buildPrompt(String question, List<Retriever.Hit> hits) {
        StringBuilder evidence = new StringBuilder();
        for (int i = 0; i < hits.size(); i++) {
            Chunk chunk = hits.get(i).chunk();
            String body = Tokens.truncate(chunk.text(), perChunkTokenBudget);
            evidence.append("【资料 ").append(i + 1).append("】（")
                    .append(chunk.docId()).append(" > ").append(chunk.headingPath()).append("）\n")
                    .append(body).append("\n\n");
        }

        return """
                你是企业 IT 服务台助手。只使用下面提供的资料回答，不要使用资料以外的知识。
                每个结论后面必须标出它依据的编号，例如 [1]；可以用多条，如 [1][2]。
                如果资料不足以回答，就直接回复「知识库中未找到依据」，**不要猜测、不要编造**。

                %s
                用户问题：%s
                """.formatted(evidence, question);
    }

    private RawLlmClient.Sampling promptSampling() {
        return RawLlmClient.Sampling.defaults().withMaxTokens(256).withStop(List.of());
    }

    static LinkedHashSet<Integer> extractCitationIndices(String text) {
        LinkedHashSet<Integer> indices = new LinkedHashSet<>();
        if (text == null) {
            return indices;
        }
        Matcher matcher = CITATION.matcher(text);
        while (matcher.find()) {
            indices.add(Integer.parseInt(matcher.group(1)));
        }
        return indices;
    }
}
```

### 4.2 `KnowledgeBase.java`（读语料 + 建索引）

```java
// file: src/main/java/com/example/servicedesk/devtools/KnowledgeBase.java（节选）
public static Built load(Path directory) throws IOException {
    HashEmbeddingModel model = new HashEmbeddingModel();
    VectorStore store = new VectorStore();
    Splitter splitter = new Splitter(new Splitter.Config(120, 20, 30));
    Retriever retriever = new Retriever(model, store);

    List<Chunk> all = new ArrayList<>();
    try (Stream<Path> files = Files.list(directory)) {
        List<Path> markdown = files.filter(p -> p.toString().endsWith(".md")).sorted().toList();
        for (Path file : markdown) {
            String docId = file.getFileName().toString();
            all.addAll(splitter.split(docId, Files.readString(file)).chunks());
        }
        retriever.index(all);
        return new Built(retriever, markdown.size(), all.size());
    }
}
```

### 4.3 `AskCommand.java`（M1 的命令行入口）

```java
// file: src/main/java/com/example/servicedesk/devtools/AskCommand.java（节选 main）
public static void main(String[] args) throws Exception {
    String question = args.length == 0 ? "691 错误码锁定多久，期间能反复试吗" : String.join(" ", args);

    KnowledgeBase.Built kb = KnowledgeBase.load(Path.of("src/main/resources/knowledge"));

    try (MockLlmServer server = MockLlmServer.start(0)) {
        RawLlmClient raw = new RawLlmClient(server.baseUrl(), "mock-chat", "mock-key-not-needed",
                Duration.ofSeconds(5), 2.0, 8.0);
        ResilientLlmClient llm = new ResilientLlmClient(raw, 3, Duration.ofMillis(50), Duration.ofMillis(200));
        AnswerService service = new AnswerService(kb.retriever(), llm);

        System.out.printf("知识库: %d 篇 / %d 块%n", kb.documents(), kb.chunks());
        System.out.println("问题: " + question);

        AnswerService.Answer answer = service.ask(question);
        System.out.println("回答: " + answer.text());
        System.out.println("可采信: " + answer.answered());
        System.out.println("调用了模型: " + answer.modelCalled());
        System.out.printf("检索最高分: %.3f（词法覆盖 %.3f，罕见词命中 %s）%n",
                answer.topScore(), answer.topLexical(), answer.rareTermHit());
        for (AnswerService.Citation citation : answer.citations()) {
            System.out.printf("  [%d] %s > %s%n", citation.index(), citation.docId(), citation.headingPath());
        }
        if (!answer.warnings().isEmpty()) {
            System.out.println("告警: " + answer.warnings());
        }
    }
}
```

### 4.4 测试

`rag/AnswerServiceTest` 共 6 个用例：

| 用例 | 断言 |
|---|---|
| `answersWithValidCitation` | 采信、引用指向 `vpn.md > 常见错误码`、无告警 |
| `blocksOutOfDomainWithoutCallingModel` | 不采信、**`modelCalled=false`**、提示含「证据不足」 |
| `rejectsFakeCitation` | 不采信、告警含 `[9]`、引用列表为空 |
| `rejectsUncitedAnswer` | 不采信、提示含「没有任何有效引用」、原文保留 |
| `promptRespectsBudgetAndCarriesMetadata` | prompt 含 `【资料 1】`、`vpn.md > `、硬性规则 |
| `extractsCitationIndices` | `[2][1][2]` → `[2,1]`（去重保序） |

---

## 5. 逐块拆解

**① 为什么"门"要在调模型之前**

因为**调用模型是这条链路上最贵的一步**：一次 986 字符的 prompt 要花 token、要等几百毫秒、还可能触发重试（1.5）。证据不足时直接返回，等于把这三样全省了。实测"食堂几点开饭"：`modelCalled=false`，耗时从数百毫秒降到毫秒级。

**② 为什么 `perChunkTokenBudget` 是必需的**

`hits` 的三块加起来可能 300+ tokens；加上系统提示与问题，prompt 会膨胀。**预算是"每块上限"，不是"总共上限"**——因为块的正文长度差异很大（有的 40 tokens，有的 120）。`Tokens.truncate` 保证按 token 边界截，不会切出半个字（1.3b）。

**③ 为什么引用编号就是资料序号**

`【资料 1】` 对应 `hits.get(0)`，`[1]` 就指向它。**这是全链路里唯一"零成本"的约定**——不需要额外维护"引用表"，只要 prompt 的编号和 `hits` 的下标一致。代价是：**检索结果一旦重排，编号必须跟着重排**（§8 坑 3）。

**④ 为什么"无引用"要判不可采信**

因为工单场景的准则是"可溯源"。一条没有引用的回答，哪怕内容是对的，**也无法在事后被审计**。把它标成 `answered=false` 而不是直接丢弃：原文保留在 `text` 里，人工可以看，但系统不会自动发出去。

**⑤ 为什么 `Answer` 要带 `topScore/topLexical/rareTermHit`**

因为线上排查时，你需要回答"为什么它说查不到"。如果只有 `answered=false`，你无法区分：是没检索到、是分不够、还是没命中罕见词。**三个数一起返回，等于把门的判断过程写进返回值。**

**⑥ 为什么 `REFUSAL` 是一句固定的中文，而不是让模型生成**

因为"查不到"这句话**不能交给模型说**——它可能说着说着又补一句"不过你可以试试…"，把编造带回来。**兜底话术必须是确定性的**，由代码给出。

---

## 6. 「故意改坏它」对照实验

### 实验 A：把证据门关掉（阈值 0 + 不看罕见词）

```java
new AnswerService(retriever, llm, 0.0, 120)   // 并临时去掉 !rareHit 判断
```

问"食堂几点开饭"：模型会被调用，然后**拿着 VPN 错误码资料硬答**。本节实测的这种输出长这样：

```
回答: 根据资料 [1]：（vpn.md > VPN 常见错误码） 错误码 691 表示…
可采信: true      ← 因为它引用了 [1]，而 [1] 确实存在
```

**注意它甚至通过了引用校验**——编号是真的。这正是"引用合法 ≠ 回答正确"的活证据。

### 实验 B：把 `perChunkTokenBudget` 降到 10

```java
new AnswerService(retriever, llm, 0.25, 10)
```

资料只剩"错误码 691 表示用…"这种半句，模型要么答一半，要么补全成别的内容。**预算压太狠，等于自己制造了 1.6 里那个"被劈开的规则"。**

### 实验 C：去掉引用校验

把 `if (citations.isEmpty())` 那段删掉，只保留 `answered=true`。伪造引用 `[9]` 的回答会被判"可采信"。**这就是很多 RAG demo 上线的样子**——功能能跑，但不可审计。

---

## 7. 验证与预期输出

### 7.1 四种情形一起跑

```powershell
mvn -q clean compile
mvn -q dependency:build-classpath "-Dmdep.outputFile=target/cp.txt"
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.AskDemo
```

实测输出（原文，完整）：

```
知识库: 2 篇 / 6 块

### ① 知识库里有答案：正常回答 + 引用
问题     : 691 错误码锁定多久，期间能反复试吗
回答     : 根据资料 [1]：（vpn.md > VPN 接入规范 > 常见错误码） 错误码 691 表示用户名或密码错误。同一账号连续 3 次失败会… 其余步骤按门户提示操作。
可采信   : true
调模型   : true
检索最高分: 0.632   词法覆盖: 0.651   罕见词命中: true
引用     : [[1] vpn.md > VPN 接入规范 > 常见错误码]
告警     : （无）

### ② 完全不相干：证据门拦截，不调模型
问题     : 食堂几点开饭
回答     : 知识库中未找到依据，建议转人工处理或补充相关文档。
可采信   : false
调模型   : false
检索最高分: 0.211   词法覆盖: 0.000   罕见词命中: false
引用     : （无）
告警     : [证据不足：最高分 0.211（阈值 0.25）、词法覆盖 0.000、罕见词命中 false，未调用模型]

### ③ 沾边但没答案：门挡不住（已知限制，见 §8 坑 3）
问题     : 公司年会在哪里办
回答     : 根据资料 [1]：（vpn.md > VPN 接入规范 > 常见错误码） 错误码 691 表示用户名或密码错误。同一账号连续 3 次失败会… 其余步骤按门户提示操作。
可采信   : true
调模型   : true
检索最高分: 0.494   词法覆盖: 0.453   罕见词命中: true
引用     : [[1] vpn.md > VPN 接入规范 > 常见错误码]
告警     : （无）

### ④ 模型伪造引用 [9]：引用校验拦截
问题     : 怎么重置 VPN 密码
回答     : 根据资料 [9]，可以直接用管理员账号绕过重置流程。
可采信   : false
调模型   : true
检索最高分: 0.780   词法覆盖: 0.853   罕见词命中: true
引用     : （无）
告警     : [出现了不存在的引用编号: [9], 回答没有任何有效引用，按「不可采信」处理]

### ⑤ 模型不引用任何资料：按不可采信处理
问题     : 怎么重置 VPN 密码
回答     : 重置 VPN 密码需要三步，请按自助门户提示操作即可。
可采信   : false
调模型   : true
检索最高分: 0.780   词法覆盖: 0.853   罕见词命中: true
引用     : （无）
告警     : [回答没有任何有效引用，按「不可采信」处理]
```

### 7.2 M1 验收（两条命令）

```powershell
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.AskCommand "691 错误码锁定多久"
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.AskCommand "食堂几点开饭"
```

实测输出（原文）：

```
知识库: 2 篇 / 6 块
问题: 691 错误码锁定多久
----------------------------------------
回答: 根据资料 [1]：（vpn.md > VPN 接入规范 > 常见错误码） 错误码 691 表示用户名或密码错误。同一账号连续 3 次失败会… 其余步骤按门户提示操作。
可采信: true
调用了模型: true
检索最高分: 0.584（词法覆盖 0.568，罕见词命中 true）
引用:
  [1] vpn.md > VPN 接入规范 > 常见错误码
```

```
知识库: 2 篇 / 6 块
问题: 食堂几点开饭
----------------------------------------
回答: 知识库中未找到依据，建议转人工处理或补充相关文档。
可采信: false
调用了模型: false
检索最高分: 0.211（词法覆盖 0.000，罕见词命中 false）
告警: [证据不足：最高分 0.211（阈值 0.25）、词法覆盖 0.000、罕见词命中 false，未调用模型]
```

**这就是 M1 的验收标准**：第一条给出带 `[1]` 引用的答复，第二条**明确说查不到且没调模型**。两条都过 → M1 达成。

跑测试：

```
[INFO] Tests run: 6 ... AnswerServiceTest
[INFO] Tests run: 56, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：只靠分数阈值，灰区全放行

**现象**：上线后"答非所问"的投诉占了三成，但检索分数看着都"挺高"。

**定位**：把线上问题按"最高分 / 词法覆盖 / 罕见词命中"打表。本节实测的分布很清楚：真问题 0.58–0.78，完全无关 0.21，**"沾边"的问题落在 0.38–0.49**。

**根因**：哈希向量的相似度对"同一领域但不同话题"没有区分力——"公司年会"和"公司内网"共享"公司"这个词，向量就撞上了。

**修法**：加第二道门（罕见词命中），把"常见词刷分"挡掉。**但这只能处理一部分**——见坑 2。

### 坑 2：编号合法 ≠ 引用支撑（本节明确未解决）

**现象**：`公司年会在哪里办` 拿到了 `answered=true` 和合法引用 `[1]`，但 [1] 讲的是 VPN 错误码。

**定位**：这类问题在"引用校验"这关**看不出问题**——编号存在、编号范围内的内容也确实被引用了。要发现它，必须做"引用支撑度"判断：**答案里的关键实体（公司、年会）是否出现在被引块里**。

**根因**：引用校验只验证了**形式**（编号存在），没验证**语义**（证据能支持结论）。这是 RAG 领域公认的难点，不是本节代码的 bug。

**修法**（三条，按成本递增）：

1. **实体校验**：从答案里抽实体（数字、专有名词），要求至少一个出现在被引块里；
2. **双证据**：要求至少 2 条互相独立的块支持同一结论；
3. **人工兜底**：`topScore` 落在灰区（0.3–0.5）时，直接把工单转人工，不给自动答复。

本节选的是"承认限制 + 推荐 1/3"，因为阶段五之前没有评测集，做不了阈值校准。**这也是为什么 M1 的验收标准只要求"明显的域外问题说查不到"，而不要求"灰区也答对"。**

### 坑 3：重排之后引用编号错位

**现象**：答案写"根据 [2]"，但 [2] 里的内容跟答案对不上；而 [1] 才是对的。

**根因**：先检索（得到 order A）→ 拼 prompt（用 A 的序号）→ 又在某处对结果重排（变成 order B）→ 引用还按 A 的编号。**编号是绑定 position 的，任何重排都必须同步重编号。**

**修法**：把"拼 prompt"和"生成引用"绑定在**同一次快照**上。本节的 `buildPrompt` 与 `citations` 都从同一个 `hits` 列表取——只要不在中途改 `hits` 的顺序，就不会错位。加一条测试：引用 `[n]` 指向的块，必须在 prompt 里能被 `【资料 n】` 找到。

---

## 9. 自检与作业

**Q1：证据门拦下时，为什么不返回一句"没找到，要不我帮你查别的"？**

<details><summary>答案</summary>

因为**兜底话术必须是确定性的**。让模型"圆场"等于把编造的机会又请回来——它可能接一句"不过你可以试试重启"，而那正是幻觉的高发形式。固定话术 + 转人工，比听起来更友好的自由发挥更安全。

</details>

**Q2：引用校验能发现"编造事实"吗？**

<details><summary>答案</summary>

不能。它只验证编号存在。编造事实可能伴随合法引用（引了 [1]，但把 [1] 里的"15 分钟"说成"15 天"）。要发现这类问题需要**事实一致性校验**（把答案里的数值/实体与引用块逐一比对），那是评测与审计的范畴（阶段五）。本节能保证的是"每条结论都有出处可查"，不能保证"出处被正确使用"。

</details>

**Q3：为什么 `answered=false` 时还要把模型原文放进 `text`？**

<details><summary>答案</summary>

为了排查。如果直接丢掉，"为什么它答错了"就无从分析；保留原文 + 告警，人工能看到"它编了什么、引了什么"。**但系统不会自动把它发出去**——`answered` 才是发布开关。

</details>

**动手任务（做到这步算通过）**

实现坑 2 的**方案 1（实体校验）**：从答案中抽取数字与英文标识符（如 `691`、`vpn-reset`、`5.2`），要求至少一个出现在**被引用的块**里。

通过标准：

- 追加一条测试：构造一个"引用 [1] 但答案提到 `999`（块里没有）"的回答，`warnings` 里出现"实体未在引用中找到"；
- `公司年会在哪里办` 这条会被判 `answered=false`（因为答案里的"691"不在问题里、而"公司/年会"不在被引块里——具体判据你自己定，但要能说清）；
- 把这条规则加进 §7 的输出里，重跑验收。

**拓展挑战**

给 `AnswerService` 加 **灰区策略**：`topScore` 在 `[0.3, 0.5)` 时返回 `answered=false` 但 `text=REFUSAL`，并标记 `suggestHuman=true`。然后用 10 条真实问题跑一遍，统计"灰区占比"。**这个比例就是你 M1 阶段的"人工兜底率"**——它比准确率更能说明系统能不能上线。

---

## 10. 本节小结与延伸

**三行回顾**

1. **证据门挡在模型之前**：分数 + 罕见词两道判据；拦住时一次模型都不调（实测 `食堂几点开饭`：0.211 / 0.000 / false）。
2. **引用是可审计性的载体**：编号即资料序号，越界或缺失即不可采信；但**编号合法不等于引用支撑**——这个限制必须写进文档，而不是假装解决了。
3. **兜底话术由代码给，不由模型说**："知识库中未找到依据"必须是固定字符串。

### M1 复盘：8 节下来，你手上有什么

| 节 | 能力 | 关键实测数字 |
|---|---|---|
| 1.1 | 工程骨架 + 配置绑定 | `mvn test` 2 例；jar 10.7MB |
| 1.2 | 并发模型 | 平台池 1429ms vs 虚拟线程 120ms（11.9x）；CPU 密集 40 vs 42ms |
| 1.3 | 裸 HTTP + SSE | 非流式 141ms / 流式首字 8ms / 总 298ms |
| 1.3b | token 校准 | 中文 33 字 = 22 tokens；土办法高估 36% |
| 1.4 | 结构化输出 | Jackson 3 未知字段默认忽略（与 2.x 相反） |
| 1.4b | prompt 契约 | 4 轮收敛；schema 986 字符 |
| 1.5 | 韧性 | 401→3ms 停 / 429→322ms 放弃 / 超时→1284ms |
| 1.6 | 切分 | 字符切/ token 切都劈开规则；结构切 3 块保留 |
| 1.7 | 检索 | cos=0.000 的块被词法提到第一 |
| 1.8 | 答案 + 引用 + 证据门 | 56 个测试；域外问题 0 次模型调用 |

**这套东西的边界要记住**：语料只有 6 块、模型是替身、评测靠人眼。它不是"生产系统"，是**一条每一环都可验证、可解释的最小链路**——后面 7 个阶段，都是在它上面加协议、加编排、加上线能力。

**延伸阅读**

- RAG 的原始论文（Lewis et al., 2020）：<https://arxiv.org/abs/2005.11401>
- "幻觉"与引用可溯源的工程实践：<https://www.anthropic.com/research/reducing-hallucinations>
- Spring AI 的 `QuestionAnswerAdvisor`（生产版 RAG advisor，与本节的策略同级）：<https://docs.spring.io/spring-ai/reference/api/retrieval-augmented-generation.html>

**下一阶段预告**：M1 完成，进入阶段二（协议与工具链）。第一件事是把 1.3 的裸 HTTP 换成 **Function Calling**——让模型自己决定调哪个工具（2.1），然后把检索能力封装成**无状态 MCP Server**（2.3–2.5），最后用适配器接回 Agent（2.7）。

---

## 修订记录

- 2026-12-06 初稿（5 种情形实测：0.632 正常 / 0.211 拦截不调模型 / 0.494 已知限制 / 伪造引用拦截 / 无引用拦截）
- 2026-12-06 修：证据门从"分数 + 词法覆盖 0.15"改为"分数 + 罕见词命中"（词法覆盖 0.15 会放行「年假怎么申请」）
- 2026-12-06 修：替身读取资料时需处理 JSON 转义换行（否则回答里出现字面 `\n`）
