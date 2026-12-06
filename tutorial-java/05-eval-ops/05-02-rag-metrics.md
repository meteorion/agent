---
section: "5.2"
title: "自己实现 RAG 四指标（Java 没有 RAGAS）"
stage: 5
status: done
depth: L2
difficulty: 4
minutes: 100
milestone: M5
depends_on: ["5.1"]
produces:
  - "src/main/java/com/example/servicedesk/eval/RagMetrics.java"
verifies: "只改检索就把 Context Recall 拉高并给出前后数字"
part: null
updated: "2026-12-06"
---

# 5.2 自己实现 RAG 四指标（Java 没有 RAGAS）

## 0. 本节导航

**位置**：5.1 有了评测集，但没有"打分"能力。RAGAS 是 Python 生态，Java 侧要么调外服、要么自己写——本节自己写，并把每个指标的**归因方向**说清。

**本节你将获得**

1. 四个可单测的指标：`contextRecall` / `contextPrecision` / `faithfulness` / `answerRelevance`。
2. 五种典型病的实测数字：健康 `1.00/1.00/1.00/0.50`、检索漏 `recall=0.67`、幻觉 `faithfulness=0.00`、跑题 `relevance=0.00`。
3. 一个我当场纠正的错误预期：**"只改检索时 faithfulness 不该动"是错的**——答案固定时，检索补齐会让同一句答案重新"有据"（实测 0.67 → 1.00）。
4. 一张"哪个指标掉下来该修哪一层"的归因表。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 5.1 已完成 | `mvn test` | 167 个用例全绿（含本节 6 个） |
| 知道 1.8 的引用与拒答 | —— | —— |

**难度** ★★★★☆　**时长** 100 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一："感觉答得不好"——然后呢？**

没有指标时，你的所有判断都停在"感觉"。**是检索没找到？是找到了但没排前面？是模型编了？还是模型根本没回答问题？** 四种病，四层修法，靠感觉永远修错层。

**场景二：你想用 RAGAS，但项目是 Java。**

RAGAS 是 Python 库；接它要么启动一个 Python 服务（多一套运行时），要么把数据导出去跑（无法进 CI）。**一个 200 行能写完的东西，不值得引入一个新运行时。**

**场景三：指标掉了一点，你把 prompt 改了。**

结果别的地方崩了。**因为掉的可能不是 prompt 层**——`contextRecall` 掉说明检索/切分有问题，改 prompt 只会掩盖。

---

## 2. 核心概念与架构设计

### 2.1 四指标与归因

| 指标 | 定义 | 掉下来该修哪层 | 本节实测 |
|---|---|---|---|
| **Context Recall** | 必须命中的要点里，有多少出现在检索结果中 | 检索 / 切分 / 索引 | 漏一条 → `0.67` |
| **Context Precision@k** | 相关块排得越靠前分越高 | 排序 / 噪音过滤 | 相关块靠后 → 分数下降 |
| **Faithfulness** | 答案提到的要点，有多少能在上下文里找到依据 | 生成（模型在编） | 无依据 → `0.00` |
| **Answer Relevance** | 答案是否覆盖问题里的实词 | 生成（跑题） | 答账单 → `0.00` |

**一句话**：前两个指标管"材料"，后两个管"作文"。**材料不对，改作文没用。**

### 2.2 类比：开卷考试

| 考试 | 本节 |
|---|---|
| 带错了书（recall 低） | 检索没召回关键段落 |
| 书带对了但翻不到（precision 低） | 相关段落排在末尾 |
| 答案里写了书上没有的（faithfulness 低） | 模型编造 |
| 答非所问（relevance 低） | 跑题 |

> **这个类比在哪儿失效**：开卷考试里"书上有没有"是客观的；**这里"要点"是人挑的**（`mustMention`）。所以指标的可信度上限 = 评测集的质量（5.1）。

### 2.3 确定性 vs 语义判分

本节的指标全部基于**词元覆盖**（中文按单字、ASCII 按词），因此：
- ✅ 可复现、可单测、可进 CI、零成本；
- ❌ 判"字面覆盖"而非"语义等价"（换个说法就判错）。

**这是刻意的取舍**：CI 门禁需要确定性；语义质量交给 5.3 的判分器（它的输出是概率性的，只用于人工复核与趋势）。

### 2.4 边界：这些指标不测什么

- **不测事实正确性**：`faithfulness=1` 只说明"答案能在上下文里找到依据"，**上下文本身可能是错的**（1.8 的"引用有效 ≠ 引用支持"同一个问题）。
- **不测语气/格式**：这些靠 5.3 的行为指标。
- **不适用于多轮**：单问单答；多轮指代需要会话级评测（4.7 的压测管那部分）。

---

## 3. 环境与版本

**无新依赖**。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

**本节验证过的版本组合**：JDK 21.0.8 / 167 个测试。

---

## 4. 代码实战

### 4.1 `RagMetrics.java`（核心）

```java
// file: src/main/java/com/example/servicedesk/eval/RagMetrics.java（核心节选）
public record Sample(String question, List<String> mustMention, List<String> contexts, String answer) {
}

public record Scores(double contextRecall, double contextPrecision, double faithfulness,
                     double answerRelevance, List<String> missedPoints) {
}

public static Scores score(Sample sample) {
    Set<String> points = new LinkedHashSet<>(sample.mustMention());
    String allContext = String.join("\n", sample.contexts()).toLowerCase(Locale.ROOT);
    String answer = sample.answer().toLowerCase(Locale.ROOT);
    String question = sample.question().toLowerCase(Locale.ROOT);

    // ① Context Recall：要点有多少被检索到的上下文覆盖
    List<String> missed = new ArrayList<>();
    int covered = 0;
    for (String point : points) {
        if (allContext.contains(point.toLowerCase(Locale.ROOT))) {
            covered++;
        } else {
            missed.add(point);
        }
    }
    double recall = points.isEmpty() ? 1.0 : (double) covered / points.size();

    // ② Context Precision@k：命中块排得越前越好
    double precision = contextsPrecision(sample.contexts(), points);

    // ③ Faithfulness：答案里出现的要点，有多少能在上下文里找到依据
    int mentioned = 0;
    int grounded = 0;
    for (String point : points) {
        if (answer.contains(point.toLowerCase(Locale.ROOT))) {
            mentioned++;
            if (allContext.contains(point.toLowerCase(Locale.ROOT))) {
                grounded++;
            }
        }
    }
    double faithfulness = mentioned == 0 ? 1.0 : (double) grounded / mentioned;

    // ④ Answer Relevance：答案覆盖了多少问题里的实词
    Set<String> questionTerms = terms(question);
    double relevance = questionTerms.isEmpty() ? 1.0
            : (double) questionTerms.stream().filter(answer::contains).count() / questionTerms.size();

    return new Scores(recall, precision, faithfulness, relevance, List.copyOf(missed));
}

/** precision@k：每个相关块所在位置的精确率取平均。 */
private static double contextsPrecision(List<String> contexts, Set<String> points) {
    if (contexts.isEmpty() || points.isEmpty()) {
        return 0.0;
    }
    double sum = 0;
    int relevant = 0;
    for (int i = 0; i < contexts.size(); i++) {
        String chunk = contexts.get(i).toLowerCase(Locale.ROOT);
        boolean hit = points.stream().anyMatch(p -> chunk.contains(p.toLowerCase(Locale.ROOT)));
        if (hit) {
            relevant++;
            sum += (double) relevant / (i + 1);
        }
    }
    return relevant == 0 ? 0.0 : sum / relevant;
}
```

### 4.2 测试

`eval/RagMetricsTest` 共 6 个用例：健康高分、检索漏要点只掉 recall、幻觉掉 faithfulness、跑题掉 relevance、**改检索同时抬 recall 与 faithfulness**、precision 奖励靠前命中。

---

## 5. 逐块拆解

**① 为什么 `contextRecall` 用"要点命中"而不是"整句匹配"**

因为答案措辞会变，**要点是稳定的**。用整句匹配（"三步：登录门户、选择重置凭据、验证码确认"）意味着模型换个语序就判 0 分——**指标会变成"背答案"检测器**。

**② 为什么 `faithfulness` 分母是"答案里提到的要点"，不是"全部要点"**

因为漏答（recall 层）不该算作编造。分母只看"答案说了什么"，才能把**"没答"与"乱答"分开**——这两件事的修法完全不同。

**③ 为什么本节纠正了"改检索只动 recall"**

最初我断言"只改检索时 faithfulness 不变"，测试直接打脸：**答案一个字没改，但检索补齐后它重新有据了**（0.67 → 1.00）。这说明四指标**不是正交的**——在"答案固定"的对比实验里，检索与忠实度会一起动。**教训：指标之间的耦合必须实测，不能靠定义想当然。**

**④ 为什么 precision 要按位置加权**

因为 RAG 的上下文有**长度预算**：排在第 5 位的相关块，很可能在截断时被丢掉。`precision@k` 让"相关块靠前"得分更高，这才对应用户真实的收益。

**⑤ 为什么 relevance 用单字而不是词**

因为中文分词需要词典，而单字重叠**无需外部依赖且对短问题更稳**。代价是"重"、"置"这种常见字会虚高——所以本节实测健康样本只有 `0.50`，我在测试里把阈值定成 `>= 0.5` 并注明"词面重叠是粗指标"。**诚实的阈值比漂亮的数字重要。**

**⑥ 为什么 `missedPoints` 要返回**

因为指标只给"0.67"没法修。**"缺的是凭据"才能直接去查切分或索引**。诊断信息比分数值钱。

---

## 6. 「故意改坏它」对照实验

### 实验 A：全部改用语义判分（LLM-as-judge）

同一输入跑两次得到不同分数，CI 无法稳定门禁。**这就是为什么 CI 用确定性指标、语义判分只做趋势与复核**（5.3 会展开）。

### 实验 B：recall 改成整句匹配

`mustMention` 拼成一句去匹配上下文。健康样本立刻从 1.00 掉到 0——**指标失效，不是因为系统变差，而是因为断言方式错了**。

### 实验 C：去掉 precision

往上下文里塞 20 条噪音（全部含要点），recall 仍是 1.00，系统实际不可用。**没有 precision，你就只能靠"运气好"来控制上下文长度。**

---

## 7. 验证与预期输出

```powershell
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.RagMetricsDemo
```

实测输出（原文，完整）：

```
=== ① 健康样本：检索准、答案有据 ===
  healthy        recall=1.00 precision=1.00 faithfulness=1.00 relevance=0.50 missed=[]

=== ② 检索漏了：只有一条上下文，缺凭据 ===
  retrieval-miss recall=0.67 precision=1.00 faithfulness=0.67 relevance=0.50 missed=[凭据]

=== ③ 模型在编：上下文没有依据，答案却给了细节 ===
  hallucination  recall=0.00 precision=0.00 faithfulness=0.00 relevance=0.50 missed=[门户, 凭据, 验证码]

=== ④ 跑题：检索和答案都关于账单 ===
  off-topic      recall=0.00 precision=0.00 faithfulness=1.00 relevance=0.00 missed=[门户, 凭据, 验证码]

=== ⑤ 只改检索：召回两条后 Context Recall 拉回 1.00 ===
  改动前: recall=0.67 faithfulness=0.67
  改动后: recall=1.00 faithfulness=1.00
  注意：答案一个字没改，faithfulness 也回升了——检索补齐后，同一句话才重新「有据」。
  所以「改了检索却只有 recall 动」的预期是错的：答案固定时，faithfulness 会跟着动。
```

**五个读数**

| 读数 | 含义 |
|---|---|
| ① `1.00/1.00/1.00/0.50` | 健康基线；relevance 0.50 是**单字重叠**的诚实上限 |
| ② `recall=0.67 missed=[凭据]` | 检索漏一条，**直接指出缺哪个** |
| ③ `faithfulness=0.00` | 答案全是编的（上下文仅一句"联系服务台"） |
| ④ `relevance=0.00` | 答的是账单，与问题零重叠 |
| ⑤ `0.67 → 1.00`（两个指标） | **指标不独立**，改检索会同时抬 recall 与 faithfulness |

跑测试：

```
[INFO] Tests run: 6 ... RagMetricsTest
[INFO] Tests run: 167, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：把 `faithfulness` 当"事实正确性"

**现象**：`faithfulness=1.00`，但答案与事实相反——因为**上下文本身就是错的**（旧文档）。

**修法**：faithfulness 只回答"有没有据"；"据对不对"要靠数据治理与 5.3 的抽样人工复核。**别给它加戏。**

### 坑 2：relevance 低就改 prompt

**现象**：改了十版 prompt，relevance 只从 0.50 到 0.52。

**根因**：问题本身模糊（"这个东西怎么弄"），实词太少，任何答案都难覆盖。**这是输入质量问题，不是生成问题。**

**修法**：先看 `missedPoints` 与问题文本；必要时在入口做"澄清追问"，而不是硬调 prompt。

### 坑 3：只跑一次，没有基线

**现象**：有人说"recall 0.85 挺高了"，你无法反驳——因为不知道上周是多少。

**修法**：每次评测把四指标写进报告（5.4 进 CI 后就是历史曲线）；**没有基线的指标只是数字。**

### 坑 4：指标全绿但用户仍不满

**现象**：四指标都很高，投诉"答非所问"。

**根因**：评测集没覆盖那类问题（5.1 的覆盖度问题），或问题在"语气/格式"（5.3 的领域）。

**修法**：指标全绿时，去补样本而不是改代码——**指标高于评测集覆盖度是没有意义的**。

---

## 9. 自检与作业

**Q1：为什么四个指标要用同一份 `mustMention`？**

<details><summary>答案</summary>

因为它们从不同角度考察**同一组要点**：recall 看"材料有没有"，faithfulness 看"答案有没有超出材料"，relevance 看"有没有回应问题"。**共用要点让四个数可以互相解释**；如果各用各的，你无法判断差异来自哪里。

</details>

**Q2：`contextPrecision` 为什么不是"相关块数 / 总块数"？**

<details><summary>答案</summary>

因为位置重要。同样 2 个相关块，"第 1、2 位"和"第 9、10 位"对用户价值完全不同（后者常被截断）。`precision@k` 通过按位置加权惩罚后者。**简单比例会掩盖排序问题。**

</details>

**Q3：如果模型拒答，四个指标怎么算？**

<details><summary>答案</summary>

`faithfulness` 视为 1（没有编造），`relevance` 会低（答案不含问题实词），`recall` 反映材料是否齐全。**所以"该拒答的题"不能用这四个指标评价**——要用 5.1 的 `expectRefusal` 单独判定。**指标要按样本类型分别看。**

</details>

**动手任务（做到这步算通过）**

把 5.1 的 20 条评测集跑过四指标：给每条一个 `Sample`（上下文用知识库真实片段，答案用你的实现或手写参考答案），产出一张"指标 × 类别"的表。

通过标准：

- `REFUSAL` 类的题单独统计（不混进四指标均值）；
- 至少发现 1 条"recall=1 但 faithfulness<1"的样本（说明材料齐全但模型在编）；
- 在笔记里写：**这条样本该修哪一层？**

**拓展挑战**

给 `contextPrecision` 加**截断点**（比如只看前 5 条），并对比"全量 precision"与"top-5 precision"的差距。然后回答：**如果 top-5 明显低于全量，说明什么？**（提示：相关块被排到了 5 名之后，你的上下文预算实际上拿不到它们。）

---

## 10. 本节小结与延伸

**三行回顾**

1. **四指标各盯一层**：recall/precision 管材料，faithfulness/relevance 管作文；**掉哪个修哪层**，`missedPoints` 直接告诉你去查什么。
2. **指标不独立**：答案固定时，改检索会同时抬 recall 与 faithfulness（实测 0.67 → 1.00）——**耦合关系要实测，别靠定义想当然**。
3. **确定性指标用于门禁，语义判分用于趋势**：CI 需要可复现；"答得好不好"交给 5.3。

**延伸阅读**

- RAGAS 的指标定义（Python 版对照，看它怎么把"语义"变成可计算）：<https://docs.ragas.io/en/stable/concepts/metrics/>
- 检索评估的经典指标（Recall@k / MRR / nDCG）：<https://en.wikipedia.org/wiki/Evaluation_measures_(information_retrieval)>
- 我们自己的实现：`servicedesk-agent-java/src/main/java/com/example/servicedesk/eval/RagMetrics.java`

**下一节预告**：5.3 处理四指标管不了的部分——**行为与安全**：工具选得对不对、该拒答有没有拒、注入有没有挡住。那需要一套"判分器"（本节刻意没用），以及"不可复现的测试怎么进 CI"这个难题。

---

## 修订记录

- 2026-12-06 初稿（实测：健康 1.00/1.00/1.00/0.50、漏检 0.67、幻觉 0.00、跑题 relevance 0.00、改检索 0.67→1.00；167 个测试）
- 2026-12-06 修：原断言"改检索时 faithfulness 不变"错误，实测会从 0.67 升到 1.00；同步修正 demo 叙述与测试
- 2026-12-06 修：中文分词从二元组改为单字（二元组下健康样本 relevance 只有 0.17，指标对短问句过于苛刻）
