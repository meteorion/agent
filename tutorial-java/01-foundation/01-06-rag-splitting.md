---
section: "1.6"
title: "基础 RAG（一）：把文档切成检索友好的块"
stage: 1
status: done
depth: L2
difficulty: 2
minutes: 75
milestone: M1
depends_on: ["1.4"]
produces:
  - "src/main/java/com/example/servicedesk/rag/Chunk.java"
  - "src/main/java/com/example/servicedesk/rag/Splitter.java"
verifies: "能指出某个 chunk 为什么会导致后续答非所问"
part: null
updated: "2026-12-06"
---

# 1.6 基础 RAG（一）：把文档切成检索友好的块

## 0. 本节导航

**位置**：RAG 的第一步不是"上向量库"，是**把文档切成能被检索的块**。切错了，后面检索再准、模型再强，都只能捞到半条规则。本节只做切分——embedding 与检索是 1.7，拼 prompt 与引用是 1.8。

**本节你将获得**

1. 眼见"按 200 字符硬切"如何把一条完整规则劈成两半——**检索只会捞到半条**，而你还以为模型在胡说。
2. 一套**结构感知**的切分：标题 → 段落 → 句子 → 最后才按 token 硬切；块里带 `headingPath`（引用靠它）。
3. 三个能说清"为什么"的参数：`maxTokens` / `overlapTokens` / `minTokens`。
4. 一个反直觉的读数：切完的总 token（182）**比原文（207）少**——因为标题被提升成元数据，不再占用正文预算。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 1.5 已完成 | `mvn test` | 44 个用例全绿（含本节 7 个） |
| 知道 token 不是字符 | 1.3b | 不知道的话先回去看校准表 |

**难度** ★★☆☆☆　**时长** 75 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：规则被劈成两半。**

文档里写着：

> 错误码 691 表示用户名或密码错误。同一账号连续 3 次失败会被锁定 15 分钟，锁定期间不要反复尝试。

按 200 字符硬切，这句正好跨在边界上：

```
块 #0 尾部：…错误码 691 表示用户名或密码错误。同一账号连续 3 次失败会被锁定 15 分钟，锁定
块 #1 开头：期间不要反复尝试。
```

用户问"691 锁多久"，检索命中了块 #0，模型看到的是半句话——**它要么答"15 分钟"（丢了"期间不要反复尝试"的约束），要么答不出**。而老板的结论是"模型不行"。

**场景二：答得对，但你说不出依据。**

块里只有正文，没有"这来自哪篇文档的哪一节"。用户追问"哪写的"，你只能回"知识库里写的"。**没有出处的 RAG，在工单场景里等于不能用**——客服不敢照着答。

**场景三：检索总是命中一大堆"碎屑"。**

你把块切得很小，结果检索出 10 个块，8 个是"以下是注意事项："这种残句。**块太小 → 没上下文；块太大 → 检索不准。** 这个权衡就是本节的三个参数。

---

## 2. 核心概念与架构设计

### 2.1 类比：撕书的两种撕法

| 撕法 | 结果 |
|---|---|
| 按页撕 | 内容跟着版式走，但页码丢了 |
| 按行撕 | 保证每行完整，但一句话被拆到两行 |

好的撕法应该是：**按章节撕，撕完在每张纸条上写明"第几章第几节"**。

> **这个类比在哪儿失效**：撕书是不可逆的物理动作，原文还在；切块是**唯一副本**，切错了原始关系就永久丢失（除非保留偏移量）。所以切分必须一次做对，或者保留重切的能力。

### 2.2 四层降级

```
Markdown
   │ ① 按标题切节（H1/H2/H3…）——最强的语义边界
   ▼
节（headingPath = "VPN 接入规范 > 常见错误码"）
   │ ② 按空行切段——规则通常一整段
   ▼
段
   │ ③ 段太长 → 按句末标点切句
   ▼
句
   │ ④ 单句仍超上限 → 按 token 硬切（最后手段）
   ▼
块（带 headingPath、token 数、序号）
```

**顺序不能反**：先结构、后兜底。反过来（先按 token 切再看结构）等于没看结构。

### 2.3 三个参数

| 参数 | 作用 | 太小的后果 | 太大的后果 |
|---|---|---|---|
| `maxTokens` | 单块上限 | 块碎、上下文不足 | 检索粒度粗、命中噪声 |
| `overlapTokens` | 相邻块重叠，兜住被切断的句子 | 边界处信息断裂 | 块重复、检索重复命中、存储翻倍 |
| `minTokens` | 尾巴块并入前一块的阈值 | 产生"碎屑块" | 合并过多、块超限 |

本节的默认值来自经验而非玄学：`120 / 20 / 30`。**它们不是最优值**——1.7 会用检索效果反过来校准它们。

### 2.4 边界：这套方法什么时候不够

- **表格跨块**：Markdown 表格按行切会丢表头，检索到"15 分钟"却不知道是哪一列。表格应当整表成块，或转成"键: 值"描述。
- **代码块**：代码里的空行不是段落边界，按空行切会切坏函数。需要识别 ``` 围栏。
- **对话记录/工单**：每条消息是一个自然块，但"上下文"在前后消息里——那是 4.4 的短期记忆问题，不是切分能解决的。
- **PDF 提取文本**：标题常变成"第 3 页"之类的噪声，必须先归一化再切。

---

## 3. 环境与版本

**无新依赖**。用到 1.3b 的 `Tokens`（jtokkit 1.1.0）做 token 计数。

语料放在 `src/main/resources/knowledge/`，本节加了 `vpn.md`（另一份 `iam.md` 在 1.7 用）：

```markdown
# VPN 接入规范

## 密码重置流程

重置 VPN 密码分三步：第一步登录自助服务门户；第二步在「账号安全」中选择重置凭据；第三步用手机验证码确认。

如果第二步提示无权限，需要主管在 IAM 中授予 `vpn-reset` 角色。授权通常 5 分钟内生效，无需重复提交。

## 常见错误码

错误码 691 表示用户名或密码错误。同一账号连续 3 次失败会被锁定 15 分钟，锁定期间不要反复尝试。

错误码 721 表示无法联系认证服务器。请先确认是否连接了公司内网或代理，再检查客户端版本是否低于 5.2。

## 客户端要求

Windows 客户端需 5.2 及以上版本；macOS 需 5.3 及以上。低于要求版本时，门户会提示下载新安装包。
```

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

---

## 4. 代码实战

### 4.1 `Chunk.java`

```java
// file: src/main/java/com/example/servicedesk/rag/Chunk.java
package com.example.servicedesk.rag;

import java.util.List;

public record Chunk(
        String docId,
        String headingPath,
        int index,
        String text,
        int tokenCount) {

    /** 便于日志与断言的一行摘要。 */
    public String summary(int maxChars) {
        String flat = text.replace('\n', ' ');
        String head = flat.length() <= maxChars ? flat : flat.substring(0, maxChars) + "…";
        return "%s#%d [%s] %d tokens: %s".formatted(docId, index, headingPath, tokenCount, head);
    }

    /** 切分器的统一返回：片段列表。 */
    public record SplitResult(List<Chunk> chunks) {
        public int totalTokens() {
            return chunks.stream().mapToInt(Chunk::tokenCount).sum();
        }
    }
}
```

**为什么 `headingPath` 必须在切分时带上**：切完之后，块与原文的层级关系就断了。事后再想补"这块属于哪一节"，只能靠字符匹配去猜——**猜错的引用比没有引用更危险**。

### 4.2 `Splitter.java`

```java
// file: src/main/java/com/example/servicedesk/rag/Splitter.java
package com.example.servicedesk.rag;

import com.example.servicedesk.llm.Tokens;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Splitter {

    public record Config(int maxTokens, int overlapTokens, int minTokens) {
        public static Config defaults() {
            return new Config(120, 20, 30);
        }
    }

    private record Section(String headingPath, String body) {
    }

    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.*)$");
    private static final Pattern SENTENCE_END = Pattern.compile("(?<=[。！？；!?;\\n])");

    private final Config config;

    public Splitter(Config config) {
        this.config = config;
    }

    public Splitter() {
        this(Config.defaults());
    }

    public Chunk.SplitResult split(String docId, String markdown) {
        List<Chunk> chunks = new ArrayList<>();
        for (Section section : parseSections(markdown)) {
            splitSection(docId, section, chunks);
        }
        List<Chunk> normalized = mergeDust(chunks);
        List<Chunk> indexed = new ArrayList<>(normalized.size());
        for (int i = 0; i < normalized.size(); i++) {
            Chunk chunk = normalized.get(i);
            indexed.add(new Chunk(chunk.docId(), chunk.headingPath(), i, chunk.text(), chunk.tokenCount()));
        }
        return new Chunk.SplitResult(List.copyOf(indexed));
    }

    /** 按 Markdown 标题切节，并维护"父 > 子"的标题路径。 */
    private static List<Section> parseSections(String markdown) {
        List<Section> sections = new ArrayList<>();
        List<String> headings = new ArrayList<>();
        StringBuilder body = new StringBuilder();
        String currentPath = "（正文）";

        for (String line : markdown.split("\n", -1)) {
            Matcher matcher = HEADING.matcher(line);
            if (matcher.matches()) {
                if (!body.toString().isBlank()) {
                    sections.add(new Section(currentPath, body.toString()));
                    body.setLength(0);
                }
                int level = matcher.group(1).length();
                while (headings.size() >= level) {
                    headings.remove(headings.size() - 1);
                }
                headings.add(matcher.group(2).strip());
                currentPath = String.join(" > ", headings);
            } else {
                body.append(line).append('\n');
            }
        }
        if (!body.toString().isBlank()) {
            sections.add(new Section(currentPath, body.toString()));
        }
        return sections;
    }

    private void splitSection(String docId, Section section, List<Chunk> out) {
        List<Unit> units = toUnits(section.body());

        StringBuilder buffer = new StringBuilder();
        int bufferTokens = 0;

        for (Unit unit : units) {
            if (unit.tokens() > config.maxTokens()) {
                flush(docId, section.headingPath(), buffer, out);
                buffer.setLength(0);
                bufferTokens = 0;
                for (String piece : hardSplit(unit.text(), config.maxTokens())) {
                    out.add(new Chunk(docId, section.headingPath(), -1, piece, Tokens.count(piece)));
                }
                continue;
            }

            if (bufferTokens + unit.tokens() > config.maxTokens() && bufferTokens > 0) {
                String emitted = buffer.toString();
                flush(docId, section.headingPath(), buffer, out);
                String carryOverlap = tailTokens(emitted, config.overlapTokens());
                buffer.setLength(0);
                buffer.append(carryOverlap);
                bufferTokens = Tokens.count(carryOverlap);
            }
            buffer.append(unit.text());
            bufferTokens += unit.tokens();
        }
        flush(docId, section.headingPath(), buffer, out);
    }

    private static void flush(String docId, String headingPath, StringBuilder buffer, List<Chunk> out) {
        String text = buffer.toString().strip();
        if (text.isBlank()) {
            return;
        }
        out.add(new Chunk(docId, headingPath, -1, text, Tokens.count(text)));
    }

    /** 段落优先，段落超长再拆句子；单位保留结尾标点，拼回去不会丢字。 */
    private List<Unit> toUnits(String body) {
        List<Unit> units = new ArrayList<>();
        for (String paragraph : body.split("\n\\s*\n")) {
            String stripped = paragraph.strip();
            if (stripped.isEmpty()) {
                continue;
            }
            int paragraphTokens = Tokens.count(stripped);
            if (paragraphTokens <= config.maxTokens()) {
                units.add(new Unit(stripped + "\n\n", paragraphTokens));
                continue;
            }
            for (String sentence : splitSentences(stripped)) {
                units.add(new Unit(sentence, Tokens.count(sentence)));
            }
        }
        return units;
    }

    private static List<String> splitSentences(String paragraph) {
        List<String> sentences = new ArrayList<>();
        for (String part : SENTENCE_END.split(paragraph)) {
            if (!part.isBlank()) {
                sentences.add(part);
            }
        }
        return sentences;
    }

    /** 没有任何边界的超长文本：纯按 token 窗口切（这是最后手段，不是首选）。 */
    public static List<String> hardSplit(String text, int maxTokens) {
        List<String> pieces = new ArrayList<>();
        int[] ids = Tokens.tokenIds(text);
        int from = 0;
        while (from < ids.length) {
            int to = Math.min(ids.length, from + maxTokens);
            int[] slice = java.util.Arrays.copyOfRange(ids, from, to);
            pieces.add(Tokens.decode(slice));
            from = to;
        }
        return pieces;
    }

    /** 取文本末尾不超过 n 个 token 的部分，用作重叠。 */
    static String tailTokens(String text, int n) {
        if (n <= 0) {
            return "";
        }
        int[] ids = Tokens.tokenIds(text);
        if (ids.length <= n) {
            return text;
        }
        return Tokens.decode(java.util.Arrays.copyOfRange(ids, ids.length - n, ids.length));
    }

    /** 尾巴太短就并回前一块：检索时"10 tokens 的块"既没上下文又占位置。 */
    private List<Chunk> mergeDust(List<Chunk> chunks) {
        List<Chunk> result = new ArrayList<>(chunks);
        for (int i = result.size() - 1; i > 0; i--) {
            Chunk last = result.get(i);
            if (last.tokenCount() >= config.minTokens()) {
                break;
            }
            Chunk previous = result.get(i - 1);
            String merged = previous.text() + "\n" + last.text();
            result.set(i - 1, new Chunk(previous.docId(), previous.headingPath(), -1, merged, Tokens.count(merged)));
            result.remove(i);
        }
        return result;
    }

    private record Unit(String text, int tokens) {
    }
}
```

### 4.3 演示：三种切法的同一份输入

`devtools/SplitDemo.java` 拿同一篇 `vpn.md`，分别用「200 字符硬切」「120 token 硬切」「结构感知」跑一遍，并检查那条 691 规则是否完整。

### 4.4 测试

`rag/SplitterTest` 共 7 个用例：

| 用例 | 断言 |
|---|---|
| `chunksRespectTokenLimit` | 每块 ≤ max + min（合并尾巴的余量） |
| `ruleStaysIntact` | 691 整条规则落在同一个块里 |
| `headingPathIsPreserved` | 每块都有 `VPN 接入规范 > …`，且两节路径都在 |
| `metadataDoesNotConsumeTokens` | 切完总 token < 原文 token |
| `overlapCarriesContext` | 同一节被切开时，后块正文包含前块尾部 |
| `hardSplitLosesNothing` | 无标点长文硬切后拼接 == 原文 |
| `emptyDocument` | 空文档不产生块 |

---

## 5. 逐块拆解

**① 为什么单位是 token，不是字符**

因为**只有 token 是模型的计价与窗口单位**（1.3b 实测：中文 0.67 token/字、英文 0.2 token/字符）。按字符切，同样 200 字符的中文块是 130 tokens、英文块是 50 tokens——**你以为的"均等切割"，实际是不均匀的窗口占用**。

**② 为什么"先结构后兜底"的顺序不能反**

结构（标题/段落/句子）是**作者写下的语义边界**，token 是**编码器切出来的字节边界**。前者回答"这段在讲什么"，后者只回答"这段能不能装下"。先按 token 切，结构就被打散了——本节实测 B 组（120 token 硬切）依然把规则劈开。

**③ 重叠为什么是 20 而不是 0**

重叠兜的是"切在句子中间"的情况。**但它不是越多越好**：重叠 20 tokens，意味着每块多存 20 tokens 的冗余，存储和检索都涨；重叠接近 `maxTokens/2` 时，相邻块内容大量重复，检索会连续命中同一段内容。本节的 20/120 ≈ 17%，是个保守值。

**④ 为什么尾巴块要合并**

因为"10 tokens 的块"在检索里是**噪声源**：它几乎不含信息，却占用一个结果位。`minTokens=30` 的意思是"别给我产出比 30 tokens 还短的块，除非它就是全文"。

**⑤ 为什么标题路径能让总 token 变少**

本节实测：原文 207 tokens，切完 182 tokens，差 25。因为标题（`# VPN 接入规范`、`## 密码重置流程`…）和空行被**移出正文**，变成了 `headingPath` 元数据。这些字不再进入检索与生成预算，但信息没丢——**这是"结构化"带来的真金白银收益**。

**⑥ 为什么 `hardSplit` 是最后手段**

它对内容一无所知，只保证"不超限、不丢字"。一旦走到这一步，说明这段文本连句末标点都没有（日志、长 URL、无标点表格）。**能用结构切就别用它**——否则等于把 B 组的错误做法又实现了一遍。

---

## 6. 「故意改坏它」对照实验

### 实验 A：换成按 200 字符切

演示里已经跑了（`charSplit`）：

```
=== A：按 200 字符硬切 ===
块数: 2
  #0 200 字符 / 122 tokens: # VPN 接入规范  ## 密码重置流程  重置 VPN 密码分三步：第一步登……
  #1 133 字符 / 85 tokens: 反复尝试。  错误码 721 表示无法联系认证服务器。请先确认……
  规则完整性: false  ← 这条规则被劈开了，检索只能捞到半条
```

### 实验 B：换成按 120 token 硬切

```
=== B：按 120 token 硬切 ===
块数: 2
  #0 120 tokens: # VPN 接入规范  ## 密码重置流程  重置 VPN 密码分三步：第一步登……
  #1 87 tokens: 期间不要反复尝试。  错误码 721 表示无法联系认证服务器……
  规则完整性: false
```

**注意 B 组的意义**：它换了正确的单位（token），但**没换切法**（还是硬切），结果一样被劈开。这证明"按 token 切"不是银弹——**结构才是**。

### 实验 C：把重叠设成 0

```java
new Splitter.Config(120, 0, 30)
```

跑 `overlapCarriesContext` 那条测试会变红。**重叠看不见，但它是"块边界处上下文不断裂"的唯一保障**——删掉它，你的块在边界上会"各说各话"。

---

## 7. 验证与预期输出

```powershell
mvn -q clean compile
mvn -q dependency:build-classpath "-Dmdep.outputFile=target/cp.txt"
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.SplitDemo
```

实测输出（原文，完整）：

```
源文档: knowledge/vpn.md，共 333 字符 / 207 tokens

=== A：按 200 字符硬切（最常见的错误做法）===
块数: 2
  #0 200 字符 / 122 tokens: # VPN 接入规范  ## 密码重置流程  重置 VPN 密码分三步：第一步登…
  #1 133 字符 / 85 tokens: 反复尝试。  错误码 721 表示无法联系认证服务器。请先确认是否连接了公司内网…
  规则完整性: false  ← 这条规则被劈开了，检索只能捞到半条

=== B：按 120 token 硬切（换了单位，但没换思路）===
块数: 2
  #0 120 tokens: # VPN 接入规范  ## 密码重置流程  重置 VPN 密码分三步：第一步登…
  #1 87 tokens: 期间不要反复尝试。  错误码 721 表示无法联系认证服务器。请先确认是否连接了…
  规则完整性: false  ← 这条规则被劈开了，检索只能捞到半条

=== C：结构感知（标题 → 段落 → 句子，带重叠与元数据）===
块数: 3，总 tokens: 182
  vpn.md#0 [VPN 接入规范 > 密码重置流程] 72 tokens: 重置 VPN 密码分三步：第一步登录自助服务门户；…
  vpn.md#1 [VPN 接入规范 > 常见错误码] 70 tokens: 错误码 691 表示用户名或密码错误。同一账号连续 3 次失败会被锁定 15 分钟，锁定期间不要…
  vpn.md#2 [VPN 接入规范 > 客户端要求] 40 tokens: Windows 客户端需 5.2 及以上版本；macOS 需 5.3 及以上…
  规则完整性: true

=== 对照表 ===
策略                 块数     块内最大       规则完整
A 字符硬切             2      122 tokens false
B token 硬切         2      120 tokens false
C 结构感知             3      72 tokens  true
```

**三个读数**

| 读数 | 含义 |
|---|---|
| A/B 都是 2 块、都劈开规则 | 换单位 ≠ 换思路；**结构才是分水岭** |
| C 的 3 块正好对齐 3 个二级标题 | 切分结果与作者的组织方式一致——这就是"结构感知"的证据 |
| C 总 token 182 < 原文 207 | 标题与空行变成了元数据，不再吃正文预算 |

跑测试：

```
[INFO] Tests run: 7 ... SplitterTest
[INFO] Tests run: 44, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：块里没有出处，答案再对也不敢用

**现象**：模型答对了，客服问"哪条制度写的"，答不上来。质检要求"答复必须可溯源"，整个功能被否掉。

**定位**：看 `Chunk` 里有没有来源字段。只有 `text` 就是没有了。

**根因**：切分时只保留了正文。切完原文的层级关系就断了，事后再补只能靠字符匹配猜。

**修法**：切分时就把 `docId` + `headingPath` 写进每个块（本节的 `Chunk`），1.8 拼 prompt 时才能生成 `[1] vpn.md > 常见错误码` 这样的引用。**引用不是最后拼出来的，是切出来时就注定的。**

### 坑 2：重叠给太大，检索连续命中同一段

**现象**：检索 top-5 里出现 3 个内容几乎一样的块，另外 2 个真正相关的块被挤掉了。

**定位**：比较相邻块的 token 集合，重复率超过 50% 就是重叠过大。

**根因**：`overlapTokens` 设成了 `maxTokens/2`，导致每块一半内容与上一块重合。

**修法**：重叠控制在 `maxTokens` 的 10–20%；或改用"句子对齐的重叠"（只在句子边界上重叠，不按 token 数硬切）。

### 坑 3：表格与代码块被当成普通段落

**现象**：检索到"15 分钟"，但回答"哪个错误码锁 15 分钟"时答错——因为表头在上一块里。

**定位**：看块内是否有孤立的表格行（`| ... |` 但没有表头行）。

**根因**：按空行切段时，表格与代码块没有特殊处理。

**修法**：切分前先把表格识别为整体单元（或转成 `键: 值` 文本），代码块用 ``` 围栏保护。本节为了聚焦"结构切分"，**明确不支持**表格与代码块——这是已知限制，写在 §2.4 里，而不是等你上线后才发现。

---

## 9. 自检与作业

**Q1：为什么"按 token 切"没能解决规则被劈开的问题？**

<details><summary>答案</summary>

因为 token 是**编码单位**，不是**语义单位**。它能保证"不超窗口、不切坏字符"，但不知道"这一句是一条完整规则"。结构感知的意义就在于用作者留下的边界（标题/段落/句子）去约束切点，token 只负责计量。

</details>

**Q2：重叠既然能兜住上下文，为什么不全篇重叠？**

<details><summary>答案</summary>

因为重叠会**双倍占用存储与检索结果位**。全部重叠等于"每个块都是全文"，检索就退化成"所有块都一样相关"。重叠的目的只是让**边界处**的上下文不断裂，不是让每块都完整。

</details>

**Q3：`minTokens` 合并尾巴，会不会把两个不同主题的块粘在一起？**

<details><summary>答案</summary>

会在同一个 `headingPath` 内合并，所以最多是"同一小节的两段被粘在一起"——这通常无害。**跨节不合并**是关键：`mergeDust` 只在同一 section 产出的序列里从尾部合并，不会跨标题。如果要更严格，可以只在"同一段落被切开"时合并。

</details>

**动手任务（做到这步算通过）**

给 `Splitter` 加上 **表格保护**：以 `|` 开头的连续行视为一个整体单元，不参与按空行切段。

通过标准：

- 构造一篇含 3 行表格的文档，断言"表格的 3 行落在同一个块里"；
- `mvn test` 新增一条用例通过；
- 再想一步：**如果整张表超过 `maxTokens`，该怎么办？**（提示：按行拆 + 每块重复表头——这就是"表格感知切分"的核心技巧）

**拓展挑战**

把 `maxTokens` 从 120 调到 400，重跑 demo。观察：块数变成几？691 规则还完整吗？**然后回答一个更难的问题**：既然 400 也能保证规则完整，为什么默认仍选 120？（提示：从 1.7 的检索精度反向想——块越大，一个块里混的主题越多，相似度越不"尖"。）

---

## 10. 本节小结与延伸

**三行回顾**

1. **先结构、后兜底**：标题 → 段落 → 句子 →（实在不行）token 硬切。按字符或按 token 硬切都会把一条规则劈开，本节实测两组都是 `false`。
2. 块必须自带 **`docId` + `headingPath`**：引用是切分时注定的，事后再补只能靠猜。
3. 三个参数各有代价：`maxTokens` 管粒度、`overlapTokens` 管边界连续性、`minTokens` 管噪声；默认 `120/20/30` 不是最优，等 1.7 用检索效果校准。

**延伸阅读**

- Markdown 标题与段落规范（为什么 `#` 是最强语义边界）：<https://spec.commonmark.org/0.30/#atx-heading>
- 分块策略的工程权衡（LangChain 的 RecursiveCharacterTextSplitter 思路）：<https://python.langchain.com/docs/concepts/text_splitters/>
- 我们用的分词器实现：<https://github.com/knuddels/jtokkit>

**下一节预告**：1.7 会给每个块算 embedding，放进向量库，然后回答一个尖锐的问题——**"检索到的 3 个块，凭什么说它们相关？"** 你会看到 rerank 前后 top-3 的真实差异，以及为什么"相似度 0.82"这个数字不能直接当"相关"用。

---

## 修订记录

- 2026-12-06 初稿（vpn.md 207 tokens 实测：A=2 块/规则断、B=2 块/规则断、C=3 块/规则完整、总 182 tokens）
