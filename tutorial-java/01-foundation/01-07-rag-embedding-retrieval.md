---
section: "1.7"
title: "基础 RAG（二）：embedding、向量库与检索"
stage: 1
status: done
depth: L2
difficulty: 3
minutes: 100
milestone: M1
depends_on: ["1.6"]
produces:
  - "src/main/java/com/example/servicedesk/rag/HashEmbeddingModel.java"
  - "src/main/java/com/example/servicedesk/rag/VectorStore.java"
  - "src/main/java/com/example/servicedesk/rag/Retriever.java"
verifies: "能演示「无 rerank vs 有 rerank」的 top-3 差异"
part: null
updated: "2026-12-06"
---

# 1.7 基础 RAG（二）：embedding、向量库与检索

## 0. 本节导航

**位置**：1.6 把文档切成了块，本节给块算向量、建索引、做检索。到这一节结束，你已经有一个能"查得到"的 RAG；1.8 负责"查到了怎么答、怎么给引用、查不到怎么说"。

**本节你将获得**

1. 一个**离线、确定性**的嵌入实现（特征哈希），零 API key 跑通整条检索链。
2. 亲眼看到 **余弦 0.000 的块被提到第一**——这直接回答"相似度高的块凭什么说它相关"。
3. 两段式检索（粗排 → 精排）的代码与取舍：为什么精排只在候选池里做。
4. 一个反直觉的实测：**相似度可以是负数**（本节实测 -0.026 / -0.027），所以不能直接拿余弦当权重。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 1.6 已完成 | `mvn test` | 50 个用例全绿（含本节 6 个） |
| 知道余弦相似度是什么 | —— | 不知道也没关系，§2.1 会讲 |

**难度** ★★★☆☆　**时长** 100 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：你按"相似度 > 0.8"过滤，结果一条都捞不到。**

本节实测：最相关的那条块，余弦只有 **0.207**；而一个完全无关的块，余弦能到 0.073。**相似度的绝对值没有意义**——它取决于模型、维度、文本长度，不是一个 calibrated 的"相关度"。用固定阈值过滤，等于闭着眼睛设卡。

**场景二：问"720 报错"，检索第一条是"IAM 角色说明"。**

本节实测（真实输出）：

```
[A] 只按向量相似度
  1. iam.md:常见角色   cos=0.073   ← 完全无关
  3. vpn.md:常见错误码  cos=0.000   ← 正确答案在这里
```

因为哈希向量对不上"720"这个词，却对上了"角色/权限"的某些碎片。**纯向量检索会漏掉精确词**——而工单场景里，精确词（错误码、角色名、版本号）恰恰最关键。

**场景三：你以为 rerank 是"再算一次相似度"。**

不是。rerank 通常是**换一种信号**：向量擅长"语义相近"，词法擅长"这个词必须出现"。两者互补，才是检索系统的常态。

---

## 2. 核心概念与架构设计

### 2.1 类比：图书馆的两套目录

| 目录 | 本节对应 |
|---|---|
| 主题目录：按内容归类的书架 | 向量检索（embedding 相似度） |
| 关键词卡片盒：按字面检索 | 词法重排（token 覆盖度 + IDF） |
| 先查主题、再翻卡片确认 | **粗排 → 精排** |

> **这个类比在哪儿失效**：图书馆的两套目录都由人编，语义一致；向量与词法**由两套完全不同的机制产生**，它们的分数不可直接比较（0.2 的余弦和 0.2 的词法分毫无可比性）。所以融合时必须**先各自归一化，再加权**——这就是 §4.3 里那个 `(cos+1)/2` 的来历。

### 2.2 两段式检索

```
query
  │
  ├──▶ embed(query) ──▶ 向量库线性扫描 ──▶ top-coarseK（便宜、可能错）
  │                                              │
  │                                              ▼
  └──▶ tokenize(query) ──▶ IDF 加权覆盖度 ──▶ 重排 top-finalK（贵、更准）
```

**为什么不在全库上精排**：精排要算每个候选的词法权重，成本随库大小线性涨；而"先用便宜的筛出候选、再用贵的挑结果"是检索系统的通用套路。**本节实测的翻盘案例，恰恰是"候选池里有正确答案"才救回来的**（见 §6 实验 B）。

### 2.3 三个分数，各有各的用

| 分数 | 范围 | 用途 |
|---|---|---|
| `vectorScore`（余弦） | **[-1, 1]** | 语义相近度；**不可直接当相关度** |
| `lexicalScore`（词法覆盖） | [0, 1] | 精确词命中；对错误码/角色名极有效 |
| `finalScore` | [0, 1] | 加权融合后用于排序 |

本节融合公式：`final = (1-w) × (cos+1)/2 + w × lexical`，`w=0.6`。

**为什么要 `(cos+1)/2`**：余弦可以是负数（本节实测 -0.026）。如果直接乘权重，一个"负相关"的块会和"零相关"的块得到几乎一样的分数，甚至把排序搅乱。映射到 [0,1] 之后，两者才有可比的"零"。

### 2.4 边界：这套方法的局限

- **哈希嵌入不懂同义词**："重启"和"重开"在它眼里毫不相干。真模型才行。本节用替身是为了**零成本 + 可复现**，不是因为它更好。
- **线性扫描 O(N)**：几千块没问题；上万块要上 HNSW/IVF 索引（或直接用 Qdrant）。
- **维度碰撞**：256 维、6 个块时几乎不碰撞；10 万块时哈希冲突会显著拉高噪声——维度要随规模涨。
- **IDF 是全局统计**：语料一变，历史查询的分数就会漂——评测时要固定语料快照（5.2 会讲）。

---

## 3. 环境与版本

**无新依赖**。复用 1.3b 的 `Tokens`（jtokkit 1.1.0）做分词。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

**本节验证过的版本组合**：JDK 21.0.8 / jtokkit 1.1.0（词表 `o200k_base`）/ 向量维度 256 / 语料 2 篇共 6 块。

---

## 4. 代码实战

### 4.1 `HashEmbeddingModel.java`

```java
// file: src/main/java/com/example/servicedesk/rag/HashEmbeddingModel.java
package com.example.servicedesk.rag;

import com.example.servicedesk.llm.Tokens;

public final class HashEmbeddingModel {

    /** 维度。太小会大量碰撞，太大在内存里占地方；256 是演示够用的折中。 */
    public static final int DEFAULT_DIM = 256;

    private final int dim;

    public HashEmbeddingModel() {
        this(DEFAULT_DIM);
    }

    public HashEmbeddingModel(int dim) {
        if (dim <= 0) {
            throw new IllegalArgumentException("维度必须为正: " + dim);
        }
        this.dim = dim;
    }

    public int dim() {
        return dim;
    }

    public float[] embed(String text) {
        float[] vector = new float[dim];
        int[] ids = Tokens.tokenIds(text);
        for (int i = 0; i < ids.length; i++) {
            add(vector, ids[i], 1.0f);                                  // 单 token
            if (i + 1 < ids.length) {
                add(vector, ids[i] * 31 + ids[i + 1], 0.5f);            // 相邻 token 对，带一点语序信息
            }
        }
        normalize(vector);
        return vector;
    }

    /** 两个哈希：一个定位置，一个定正负——这是特征哈希避免"只增不减"偏置的标准做法。 */
    private void add(float[] vector, int key, float weight) {
        int position = Math.floorMod(mix(key), dim);
        int sign = (mix(key ^ 0x9E3779B9) & 1) == 0 ? 1 : -1;
        vector[position] += sign * weight;
    }

    private static int mix(int value) {
        int x = value * 0x9E3779B1;
        x ^= x >>> 16;
        x *= 0x85EBCA6B;
        x ^= x >>> 13;
        return x;
    }

    private static void normalize(float[] vector) {
        double sum = 0;
        for (float v : vector) {
            sum += (double) v * v;
        }
        if (sum == 0) {
            return;
        }
        float norm = (float) Math.sqrt(sum);
        for (int i = 0; i < vector.length; i++) {
            vector[i] /= norm;
        }
    }

    public static double cosine(float[] a, float[] b) {
        if (a.length != b.length) {
            throw new IllegalArgumentException("维度不一致: " + a.length + " vs " + b.length);
        }
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            na += (double) a[i] * a[i];
            nb += (double) b[i] * b[i];
        }
        if (na == 0 || nb == 0) {
            return 0;
        }
        return dot / (Math.sqrt(na) * Math.sqrt(nb));
    }
}
```

### 4.2 `VectorStore.java`

```java
// file: src/main/java/com/example/servicedesk/rag/VectorStore.java
package com.example.servicedesk.rag;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class VectorStore {

    /** 一条召回结果：块 + 相似度。 */
    public record Scored(Chunk chunk, double score) {
    }

    private final List<Chunk> chunks = new ArrayList<>();
    private final List<float[]> vectors = new ArrayList<>();

    public void add(Chunk chunk, float[] vector) {
        chunks.add(chunk);
        vectors.add(vector);
    }

    public int size() {
        return chunks.size();
    }

    /** 只读视图：重排需要扫全库统计词频（演示规模够用，生产应预建倒排）。 */
    public List<Chunk> allChunks() {
        return List.copyOf(chunks);
    }

    /** 朴素的线性扫描。几千块以内够用；上万块就该换索引了（见 §2.4）。 */
    public List<Scored> search(float[] query, int topK) {
        List<Scored> all = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            all.add(new Scored(chunks.get(i), HashEmbeddingModel.cosine(query, vectors.get(i))));
        }
        all.sort(Comparator.comparingDouble(Scored::score).reversed());
        return List.copyOf(all.subList(0, Math.min(topK, all.size())));
    }
}
```

### 4.3 `Retriever.java`

```java
// file: src/main/java/com/example/servicedesk/rag/Retriever.java
package com.example.servicedesk.rag;

import com.example.servicedesk.llm.Tokens;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class Retriever {

    public record Config(int coarseK, int finalK, double lexicalWeight) {
        public static Config defaults() {
            return new Config(10, 3, 0.6);
        }
    }

    public record Hit(
            Chunk chunk,
            double vectorScore,
            double lexicalScore,
            double finalScore,
            int coarseRank) {
    }

    private final HashEmbeddingModel model;
    private final VectorStore store;
    private final Config config;

    public Retriever(HashEmbeddingModel model, VectorStore store, Config config) {
        this.model = model;
        this.store = store;
        this.config = config;
    }

    public Retriever(HashEmbeddingModel model, VectorStore store) {
        this(model, store, Config.defaults());
    }

    /** 建索引：把块编码进向量库。1.8 起由启动流程自动做。 */
    public int index(List<Chunk> chunks) {
        for (Chunk chunk : chunks) {
            store.add(chunk, model.embed(chunk.text()));
        }
        return store.size();
    }

    public List<Hit> retrieve(String query) {
        List<VectorStore.Scored> coarse = store.search(model.embed(query), config.coarseK());
        double[] cosines = coarse.stream().mapToDouble(VectorStore.Scored::score).toArray();

        Map<String, Double> idf = inverseDocumentFrequency();
        Set<String> queryTerms = new HashSet<>(termKeys(query));

        List<Hit> hits = new ArrayList<>(coarse.size());
        for (int i = 0; i < coarse.size(); i++) {
            Chunk chunk = coarse.get(i).chunk();
            double lexical = lexicalScore(queryTerms, chunk, idf);
            double vector = (cosines[i] + 1.0) / 2.0;          // 余弦可负，映射到 [0,1] 便于加权
            double finalScore = (1 - config.lexicalWeight()) * vector + config.lexicalWeight() * lexical;
            hits.add(new Hit(chunk, cosines[i], lexical, finalScore, i + 1));
        }

        hits.sort(java.util.Comparator.comparingDouble(Hit::finalScore).reversed());
        return List.copyOf(hits.subList(0, Math.min(config.finalK(), hits.size())));
    }

    /** 词法覆盖度：查询里的词，在块里出现了多少（按 IDF 加权）。 */
    private double lexicalScore(Set<String> queryTerms, Chunk chunk, Map<String, Double> idf) {
        if (queryTerms.isEmpty()) {
            return 0;
        }
        Set<String> chunkTerms = new HashSet<>(termKeys(chunk.text()));
        double total = 0;
        double matched = 0;
        for (String term : queryTerms) {
            double weight = idf.getOrDefault(term, 1.0);
            total += weight;
            if (chunkTerms.contains(term)) {
                matched += weight;
            }
        }
        return total == 0 ? 0 : matched / total;
    }

    /** 文档频率：某个词出现在多少个块里。 */
    private Map<String, Double> inverseDocumentFrequency() {
        Map<String, Integer> df = new HashMap<>();
        for (Chunk chunk : store.allChunks()) {
            for (String term : new HashSet<>(termKeys(chunk.text()))) {
                df.merge(term, 1, Integer::sum);
            }
        }
        int n = Math.max(1, store.size());
        Map<String, Double> idf = new HashMap<>(df.size());
        df.forEach((term, freq) -> idf.put(term, Math.log(1.0 + (double) n / (1 + freq))));
        return idf;
    }

    /** 词的字符串形式：直接用 token id，避免再做一次分词。 */
    private static List<String> termKeys(String text) {
        int[] ids = Tokens.tokenIds(text);
        List<String> keys = new ArrayList<>(ids.length);
        for (int id : ids) {
            keys.add(Integer.toString(id));
        }
        return keys;
    }
}
```

### 4.4 测试

`rag/RetrieverTest` 共 6 个用例：

| 用例 | 断言 |
|---|---|
| `embeddingIsDeterministicAndNormalized` | 同一文本两次向量完全相同、模长 = 1、自相似 = 1 |
| `similarTextsScoreHigher` | 相关文本的余弦 > 不相关文本 |
| `searchIsOrderedAndBounded` | 结果按分数降序、数量 ≤ topK |
| `zeroLexicalWeightKeepsCoarseOrder` | `w=0` 时顺序与粗排一致（证明精排没偷偷改顺序） |
| `rerankCanPromoteZeroCosineChunk` | 粗排第一是 IAM 块、精排第一是「常见错误码」块，且它的向量分 < 0.1 |
| `finalKLimitsResults` | 结果数 ≤ finalK |

---

## 5. 逐块拆解

**① 为什么用"两个哈希"（位置 + 符号），而不是直接取模**

只取模会有一个偏置：所有 token 都往向量里"加"，于是长文本的向量模长普遍更大、余弦更容易虚高。符号哈希让一部分特征做减法，把偏置抵消掉。**这是特征哈希的经典技巧，不是细节癖。**

**② 为什么加了"相邻 token 对"**

单 token 的集合丢失语序："VPN 重置"和"重置 VPN"会得到同一个向量。加入 bigram 后，它们至少不完全相同。**代价是向量维度更容易碰撞**——所以 bigram 权重给 0.5，不是 1.0。

**③ 为什么 `search` 全量算完再排序，而不是维护堆**

演示规模 6 个块，全排最简单。真实系统里 topK 很小、库很大，会用最大堆或 ANN 索引。**这里的"朴素"是刻意的**：让检索语义一眼可见，不被数据结构遮住。

**④ 为什么 IDF 要用 `log(1 + N/(1+freq))`**

`freq` 越大（越常见的词），权重越低；`+1` 防止除零。本节语料里 `vpn-reset` 只出现在 1 个块、而"权限"出现在多块——**IDF 让前者在打分时更值钱**，这正是"720 查询"能翻盘的原因。

**⑤ 为什么 `final` 里要把余弦映射到 [0,1]**

本节实测出现 `cos=-0.026` 和 `-0.027`。如果不映射，负余弦乘上 0.4 权重会得到负贡献，让一个"无关甚至反向"的块比"零相关"的块分更低——排序会变得不可解释。**映射之后，`0` 才真正表示"没有相似性"。**

**⑥ 为什么 `Hit` 要保留 `coarseRank`**

因为它回答"这块是被精排提上来的，还是本来就在前面"。**线上排查"为什么答案错了"时，第一个要看的就是这个**：如果正确答案连候选池都没进（coarseRank 不存在），那问题在粗排；如果进了池却没排上来，问题在精排权重。

---

## 6. 「故意改坏它」对照实验

### 实验 A：把 `lexicalWeight` 设成 1.0（完全按词法）

```java
new Retriever.Config(10, 3, 1.0)
```

720 那条查询会**更快地翻盘**（词法分直接决定排序），但"691 锁定多久"这种查询会开始丢语义——因为纯词法不懂"锁定"和"连续失败"是一回事。**这就是为什么 0.6 而不是 1.0：词法补精确性，向量补语义，缺一不可。**

### 实验 B：把 `coarseK` 缩到 2（候选池小于正确答案的位置）

```java
new Retriever.Config(2, 3, 0.6)
```

看本节 720 查询的粗排列表：

```
  1. iam.md:常见角色   cos=0.073
  2. iam.md:审计要求   cos=0.036
  3. vpn.md:常见错误码  cos=0.000   ← 正确答案在粗排第 3
```

**池子只有 2，正确答案压根进不了精排**——无论权重怎么调，top-1 都救不回来。这是本节最重要的一条工程结论：

> **精排只能"在候选里挑"，不能"把没进候选的捞回来"。粗排决定上限，精排决定下限。**

### 实验 C：把维度降到 8

```java
new HashEmbeddingModel(8)
```

碰撞急剧增加，多个不相关块的余弦都会变高，top-1 开始随机漂移。**维度不是"随便设"，它和语料规模挂钩**（经验值见 §2.4）。

---

## 7. 验证与预期输出

```powershell
mvn -q clean compile
mvn -q dependency:build-classpath "-Dmdep.outputFile=target/cp.txt"
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.RetrievalDemo
```

实测输出（原文，节选最关键的一段；完整见仓库）：

```
索引: 6 块, 维度 256, 词表 o200k_base

========================================
查询: 720 报错连不上认证服务器
----------------------------------------
[A] 只按向量相似度（top-5）
  1. iam.md:常见角色                  cos=0.073  `vpn-reset` 允许重置他人 VPN 凭据，仅限 IT 服务…
  2. iam.md:审计要求                  cos=0.036  高危权限每季度复核一次。复核由安全组发起，未在 5 个工作日内确认的…
  3. vpn.md:常见错误码                 cos=0.000  错误码 691 表示用户名或密码错误。同一账号连续 3 次失败会被锁…
  4. vpn.md:客户端要求                 cos=-0.026  Windows 客户端需 5.2 及以上版本；macOS 需 5.3…
  5. iam.md:角色申请                  cos=-0.027  所有生产系统权限必须通过 IAM 申请，审批人为直属主管。临时权限最…

[B] 向量粗排 → 词法精排（top-3）
  1. vpn.md:常见错误码                 cos=0.000 lex=0.316 final=0.390 粗排第3  错误码 691 表示用户名或密码错误。同一账号连续 3 次失败会被锁…
  2. iam.md:常见角色                  cos=0.073 lex=0.000 final=0.215 粗排第1  `vpn-reset` 允许重置他人 VPN 凭据，仅限 IT 服务…
  3. iam.md:审计要求                  cos=0.036 lex=0.000 final=0.207 粗排第2  高危权限每季度复核一次。复核由安全组发起，未在 5 个工作日内确认的…

  top-1 变化: iam.md:常见角色  →  vpn.md:常见错误码（重排改变了结果）
```

**四个读数**

| 读数 | 含义 |
|---|---|
| 粗排 top-1 是 IAM 块 | 纯向量在这个查询上**完全错了** |
| 正确答案 `cos=0.000` | **余弦 0 不代表不相关**，只代表哈希向量没撞上 |
| `cos=-0.026` 存在 | 余弦会是负数，所以必须映射到 [0,1] 再加权 |
| `粗排第3 → 第1` | 精排只能在候选池内翻盘；`coarseK` 必须大于正确答案的位置 |

另一条查询（`怎么申请 vpn-reset 角色`）展示了"中段翻转"：`密码重置流程` 从粗排第 4 升到第 2——**词法把"角色/重置"的精确命中提了上来**，而 top-1 未变。

跑测试：

```
[INFO] Tests run: 6 ... RetrieverTest
[INFO] Tests run: 50, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：把余弦相似度当"相关度阈值"

**现象**：线上用 `if (score > 0.8) 认为相关`。结果有的问题一条都召回不到，有的问题召回 10 条无关内容。

**定位**：打印 top-10 的分数分布。本节实测：最相关 0.207、无关 0.073——**满分 1 的余弦在这套向量下普遍很低**。

**根因**：余弦是**相对量**，它的绝对值取决于模型、维度、文本长度、归一化方式。同一模型下不同查询的分数可比，**不同模型/不同维度之间不可比**。

**修法**：不要设绝对阈值，改成**相对判据**：① top-1 与 top-2 的差距（断层）；② 与全库均值的 z-score；③ 用带标注的评测集校准阈值（阶段五）。本节用"断层"这个思路：如果 top-1 明显高于其余，才敢说"找到了"。

### 坑 2：候选池太小，精排再准也救不回来

**现象**：加了 rerank，指标只涨了 1–2 个点，远低于预期。

**定位**：看 `Hit.coarseRank` 的分布。如果正确答案经常"根本没出现"，说明它没进候选池。

**根因**：`coarseK` 设得比 `finalK` 大不了多少（比如 10 和 5，看似合理）。**粗排的召回率决定了天花板**：候选池里没有的，精排永远挑不出来。

**修法**：`coarseK` 通常是 `finalK` 的 3–10 倍（本节 10 → 3）。代价是精排成本上升——这正是"两段式"要算的账：**用便宜的粗排扩大候选，用贵的精排保证精度**。

### 坑 3：负余弦直接乘权重，排序变得不可解释

**现象**：某次请求的 top-1 是个明显无关的块，而且它和查询"毫不相似"。

**定位**：打印 `vectorScore`——是 `-0.03` 这种负数。

**根因**：融合公式直接写 `final = (1-w)*cos + w*lexical`。负余弦成了负贡献，把本应"零相似"的块压到了不该在的位置，或让另一个块以微弱优势胜出。

**修法**：先映射到 [0,1]：`(cos+1)/2`。**任何"加权融合"之前，先确认两个分量的取值范围一致。**

---

## 9. 自检与作业

**Q1：余弦 0.000 的块排到了第一，这算 bug 吗？**

<details><summary>答案</summary>

不算。余弦衡量的是"这组哈希特征重叠多少"，不是"语义相关多少"。哈希嵌入对精确词（错误码、角色名）可能完全不产生重叠——但只要词法层命中，它就是最相关的。**这恰恰说明单一信号不可靠，融合才有必要**；换成真 embedding 后，这类"零余弦"会少见，但"低余弦高相关"依然存在。

</details>

**Q2：为什么精排不直接在全部块上做？**

<details><summary>答案</summary>

成本。词法分要算 IDF、要对每个候选做集合运算，随库大小线性涨。向量粗排可以预先算好（离线建索引），查询时才便宜。**用"便宜但可能漏"的粗排把 N 降到 K，再用"贵但准"的精排在 K 里挑**——这是所有大规模检索系统的共同结构。

</details>

**Q3：`lexicalWeight=0.6` 是怎么定的？**

<details><summary>答案</summary>

本节是经验值，不是最优值。正确做法是**用评测集扫参**：0、0.2、0.4、0.6、0.8、1.0 各跑一遍，看 top-k 命中率与 MRR 的变化。这正是阶段五要做的事；本节先用一个"向量为主、词法为辅"的合理默认，把链路跑通。

</details>

**动手任务（做到这步算通过）**

给 `Retriever` 加一个 **"断层判据"**：返回结果时附带 `boolean confident`——当 `top1.finalScore - top2.finalScore > 0.15` 时为 true。

通过标准：

- `720 报错连不上认证服务器` → `confident=true`（实测 0.390 vs 0.215，差 0.175）；
- `691 错误码锁定多久` → 打印实际差值，观察它是多少；
- 用 `mvn test` 加一条断言：差值阈值取 0.15 时，720 查询为 true。

**这个 `confident` 就是 1.8 证据门（"查不到就说查不到"）的雏形。**

**拓展挑战**

把 `HashEmbeddingModel` 换成"字符 bigram 向量"（不用 token，直接用字符对哈希），重跑三条查询。比较：① 哪个查询变好了？② 哪个变差了？③ 这说明"分词粒度"对检索的影响有多大？

---

## 10. 本节小结与延伸

**三行回顾**

1. **余弦相似度是相对量**：本节最相关的块只有 0.207，无关块能到 0.073，还有 -0.026 的负值——不能当阈值用，也不能直接乘权重。
2. **两段式检索**：粗排决定上限（进不了候选池就永远没机会），精排决定下限（在候选里挑出最相关的）；`coarseK` 要给到 `finalK` 的 3–10 倍。
3. **单一信号不可靠**：向量懂语义但漏精确词，词法懂精确词但不懂同义；融合前先把两个分数都映射到 [0,1]。

**延伸阅读**

- 特征哈希（feature hashing）的原始论文与直觉：<https://en.wikipedia.org/wiki/Feature_hashing>
- 余弦相似度与归一化：<https://en.wikipedia.org/wiki/Cosine_similarity>
- BM25 / IDF 加权（精排的理论基础）：<https://en.wikipedia.org/wiki/Okapi_BM25>
- Spring AI 的 `VectorStore` 抽象（生产替代方案）：<https://docs.spring.io/spring-ai/reference/api/vectordbs.html>

**下一节预告**：1.8 把"检索"接成"回答"——你会面对三个问题：**检索到的段落怎么塞进 prompt 才不超预算？引用编号怎么保证不错位？以及最重要的——检索结果都不相关时，怎么让它说"查不到"而不是编一段？**

---

## 修订记录

- 2026-12-06 初稿（6 块 / 256 维 / o200k_base 实测：720 查询粗排 top-1 为 IAM 块 cos=0.073，精排翻盘为错误码块 cos=0.000 lex=0.316 final=0.390）
- 2026-12-06 修：测试改为断言"相对关系"（向量分 < 0.1 且词法分 > 0），不再断言精确分值
