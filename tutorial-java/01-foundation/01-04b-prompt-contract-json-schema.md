---
section: "1.4b"
title: "prompt 契约：让模型「必须」按这个形状输出"
stage: 1
status: done
depth: L2
difficulty: 3
minutes: 90
milestone: M1
depends_on: ["1.4"]
produces:
  - "src/main/java/com/example/servicedesk/llm/PromptContract.java"
  - "src/main/java/com/example/servicedesk/devtools/ContractDemo.java"
verifies: "同一份 record 能生成 schema、拦住越界字段、把纠错提示回喂"
part: null
updated: "2026-12-06"
---

# 1.4b prompt 契约：让模型「必须」按这个形状输出

## 0. 本节导航

**位置**：1.4 能解析了，但"模型该输出什么"只写在 prompt 的一句人话里。本节把它变成**可检查的 JSON Schema**，并补上闭环的关键一步：**不合格就纠错回喂**。下一节 1.5 才给客户端加超时与重试——那是"网络层可靠性"，本节是"语义层可靠性"，两件事。

**本节你将获得**

1. 从 record **反射生成** JSON Schema（Java 没有 pydantic 那种一行 `model_json_schema()`），改字段自动改契约。
2. 一个能收敛的**纠错回喂循环**：人话 → 缺字段 → 多余字段 → 正确，**4 轮内收敛**（实测输出见 §7）。
3. 看清"契约错但演示绿"的可怕之处——本节我会亲手制造这个 bug，并展示**只有一条断言拦住了它**。
4. 纠错提示的三条硬规矩：**具体、短、只让它输出 JSON**。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 1.4 已完成 | `mvn test` | 30 个用例全绿（含本节 8 个） |
| 会读 JSON Schema | —— | 知道 `properties` / `required` / `additionalProperties` 是什么 |

**难度** ★★★☆☆　**时长** 90 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：三份真相。**

- 文档里写着"输出 ticke_id、title、priority"
- prompt 里写着"请用 JSON 格式返回工单信息"
- 代码里 `Ticket` 的字段是 `ticketId`

三份东西各说各话。模型按文档输出 `ticket_id`，你的代码等 `ticketId`，测试用的是你手写的 JSON——**三方都自洽，线上就是错的**。

**场景二：模型就是不听话，你只能人工兜。**

它今天回一段人话，明天多给一个 `confidence`，后天把 `HIGH` 写成 `high`。你的代码要么 500，要么静默丢字段。**没有"回喂纠错"这一步，所有异常都只能靠人肉修。**

**场景三：重试了，但还是同一个错。**

你写了"失败了就再问一次"，但重试时发的是**一模一样的 prompt**。模型没有新信息，当然给一模一样的错。**不带纠错信息重试 = 烧钱**。

本节要建的就是闭环：**schema 定义形状 → 校验判定合格 → 不合格就把"错在哪"喂回去**。

---

## 2. 核心概念与架构设计

### 2.1 类比：合同 + 验收单

| 合同 | 本节对应 |
|---|---|
| 合同正文（要交付什么） | JSON Schema |
| 验收单（不合格退回，写清哪一条不符合） | 纠错回喂提示 |
| 甲方不接受口头承诺 | `additionalProperties: false` + 严格校验 |
| 反复退回的上限（比如三次） | `maxRounds` |

> **这个类比在哪儿失效**：合同一旦签了就有效；**schema 对模型没有强制力**。它只是"强烈建议"，最终仍然要靠你**自己校验**。把 schema 当成保证，是本节最容易犯的错。

### 2.2 闭环长什么样

```
        ┌──────────────────────────────────────────┐
        │ ① renderPrompt(task, schema)             │
        │    任务 + 硬性要求 + 完整 schema          │
        └──────────────────────────────────────────┘
                        │
                        ▼
        ┌──────────────────────────────────────────┐
        │ ② model(prompt)  →  raw text             │
        └──────────────────────────────────────────┘
                        │
                        ▼
        ┌──────────────────────────────────────────┐
        │ ③ TicketParser.parse(raw)                │
        │    ok && unknownFields.isEmpty() ?       │
        └──────────────────────────────────────────┘
              │ 合格                    │ 不合格
              ▼                          ▼
        返回 Ticket            ┌──────────────────────────┐
                              │ ④ repairPrompt(           │
                              │      task, 上次原文, 问题) │
                              └──────────────────────────┘
                                        │
                                        └──▶ 回到 ②（最多 maxRounds 次）
```

### 2.3 契约的三要素

| 要素 | 作用 | 缺了会怎样 |
|---|---|---|
| **schema** | 定义字段、类型、必填、枚举、封闭性 | 模型自由发挥，代码只能猜 |
| **格式要求**（人话补充） | schema 表达不了的东西：时间格式、大小写、禁止解释 | 模型输出 json + 一段"我帮您整理好了" |
| **纠错通道** | 不合格时的第二轮输入 | 每次失败都要人工介入 |

**注意**：schema 能表达 `type: string, format: date-time`，但表达不了"必须是 UTC"；能表达 `enum`，但表达不了"必须全大写"的**理由**。所以人话补充不能省。

### 2.4 边界：什么时候这套不够

- **模型支持原生结构化输出（strict mode / response_format）** 时，优先用厂商能力，别靠 prompt 自律——本节的方法是可移植的"最低保障"，不是最优解。
- **任务需要多步推理**（先查知识库再填工单）时，单轮契约不够，那是 1.8 与阶段三的事。
- **纠错轮次不宜超过 3**：每一轮都是一次完整调用（费用 + 延迟），且实测第 4 轮以后的收益极低。

---

## 3. 环境与版本

**无新依赖**。用到的都在已有依赖里：

| 能力 | 来源 |
|---|---|
| record 反射 | `java.lang.reflect.RecordComponent`（JDK 16+） |
| schema 序列化 | Jackson 3（1.4 已引入） |
| 解析与校验 | `TicketParser`（1.4 已建立） |

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean compile
mvn -q dependency:build-classpath "-Dmdep.outputFile=target/cp.txt"
```

**本节验证过的版本组合**：JDK 21.0.8 / Jackson 3.1.8 / Hibernate Validator 9.1.6.Final。

---

## 4. 代码实战

### 4.1 `PromptContract.java`

```java
// file: src/main/java/com/example/servicedesk/llm/PromptContract.java
package com.example.servicedesk.llm;

import com.example.servicedesk.models.Ticket;
import com.example.servicedesk.models.TicketParser;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

public final class PromptContract {

    /** 一次尝试：模型给了什么、解析出了什么。 */
    public record Attempt(int round, String rawOutput, boolean ok, List<String> problems) {
    }

    /** 整轮结果：最终是否成功、试了几次、每次错在哪。 */
    public record Run(boolean ok, Ticket ticket, List<Attempt> attempts) {
    }

    private final TicketParser parser;
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final Map<String, Object> schema;

    public PromptContract(TicketParser parser) {
        this.parser = parser;
        this.schema = buildSchema(Ticket.class);
    }

    public Map<String, Object> schema() {
        return schema;
    }

    public String schemaJson() {
        return mapper.writerWithDefaultPrettyPrinter().writeValueAsString(schema);
    }

    public String renderPrompt(String task) {
        return """
                你是企业 IT 工单解析器。把下面的工单描述转成 JSON。
                只输出一个 JSON 对象，不要解释、不要 markdown 代码块、不要在 JSON 前后加任何文字。

                必须严格符合这个 JSON Schema（additionalProperties=false，多一个字段都算不合格）：
                %s

                额外要求：
                - 时间必须是 ISO-8601 的 UTC 时间，例如 2026-12-06T09:30:00Z
                - priority 只能取 LOW / NORMAL / HIGH / URGENT（全大写）
                - 不要输出 null 值；没有的字段就不要出现在 JSON 里

                工单描述：
                \"\"\"%s\"\"\"
                """.formatted(schemaJson(), task);
    }

    public String repairPrompt(String task, String badOutput, TicketParser.ParseResult result) {
        List<String> issues = new ArrayList<>(result.problems());
        if (!result.unknownFields().isEmpty()) {
            issues.add("出现了 schema 之外的字段: " + result.unknownFields());
        }
        return """
                你上一次的输出不能作为工单使用。请**只输出修正后的 JSON**，不要解释。

                【上一次的输出】
                %s

                【问题】
                %s

                【仍然要遵守的 schema】
                %s

                【原始工单描述】
                \"\"\"%s\"\"\"
                """.formatted(truncate(badOutput, 600), bullet(issues), schemaJson(), task);
    }

    /**
     * 完整流程：生成提示 → 让模型回答 → 解析 → 不合格就纠错回喂，最多 maxRounds 轮。
     *
     * @param model 一个"会回答的模型"。本节用脚本化替身，1.5 起换成真客户端。
     */
    public Run runWithRepair(String task, java.util.function.Function<String, String> model, int maxRounds) {
        List<Attempt> attempts = new ArrayList<>();
        String prompt = renderPrompt(task);

        for (int round = 1; round <= maxRounds; round++) {
            String raw = model.apply(prompt);
            TicketParser.ParseResult parsed = parser.parse(raw);

            boolean clean = parsed.ok() && parsed.unknownFields().isEmpty();
            List<String> problems = new ArrayList<>(parsed.problems());
            if (!parsed.unknownFields().isEmpty()) {
                problems.add("多余字段: " + parsed.unknownFields());
            }
            attempts.add(new Attempt(round, raw, clean, List.copyOf(problems)));

            if (clean) {
                return new Run(true, parsed.ticket(), List.copyOf(attempts));
            }
            prompt = repairPrompt(task, raw, parsed);
        }
        return new Run(false, null, List.copyOf(attempts));
    }

    // ---------- 从 record 生成 JSON Schema ----------

    static Map<String, Object> buildSchema(Class<?> recordType) {
        if (!recordType.isRecord()) {
            throw new IllegalArgumentException(recordType + " 不是 record，无法生成 schema");
        }
        Map<String, Object> properties = new LinkedHashMap<>();
        List<String> required = new ArrayList<>();

        for (RecordComponent component : recordType.getRecordComponents()) {
            String name = jsonName(component);
            properties.put(name, typeSchema(component.getType(), component.getGenericType()));
            required.add(name);
        }
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", required);
        schema.put("additionalProperties", false);
        return schema;
    }

    /**
     * 取字段在 JSON 里的名字。
     *
     * <p>坑：@JsonProperty 的 @Target 不包含 RECORD_COMPONENT，
     * 所以 component.getAnnotation(JsonProperty.class) 永远是 null。
     * 注解实际传播到了访问器方法和字段上，得从那里读。
     */
    private static String jsonName(RecordComponent component) {
        JsonProperty annotation = component.getAccessor().getAnnotation(JsonProperty.class);
        return annotation == null || annotation.value().isBlank() ? component.getName() : annotation.value();
    }

    private static Map<String, Object> typeSchema(Class<?> type, java.lang.reflect.Type genericType) {
        Map<String, Object> node = new LinkedHashMap<>();

        if (type == String.class) {
            node.put("type", "string");
        } else if (type == Instant.class) {
            node.put("type", "string");
            node.put("format", "date-time");
        } else if (type == int.class || type == Integer.class || type == long.class || type == Long.class) {
            node.put("type", "integer");
        } else if (type == boolean.class || type == Boolean.class) {
            node.put("type", "boolean");
        } else if (type.isEnum()) {
            node.put("type", "string");
            List<String> values = new ArrayList<>();
            for (Object constant : type.getEnumConstants()) {
                values.add(((Enum<?>) constant).name());
            }
            node.put("enum", values);
        } else if (List.class.isAssignableFrom(type)) {
            node.put("type", "array");
            node.put("items", typeSchema(listElementType(genericType), null));
        } else {
            // 未知类型不猜——宁可报错，也别生成一个"看起来对"的 schema
            throw new IllegalArgumentException("schema 生成器还不支持类型: " + type.getName());
        }
        return node;
    }

    private static Class<?> listElementType(java.lang.reflect.Type genericType) {
        if (genericType instanceof ParameterizedType parameterized
                && parameterized.getActualTypeArguments().length == 1) {
            return (Class<?>) parameterized.getActualTypeArguments()[0];
        }
        throw new IllegalArgumentException("List 必须写明元素类型（不能是裸 List）: " + genericType);
    }

    private static String bullet(List<String> issues) {
        if (issues.isEmpty()) {
            return "- （无具体问题，但输出不是合法 JSON 对象）";
        }
        StringBuilder sb = new StringBuilder();
        for (String issue : issues) {
            sb.append("- ").append(issue).append('\n');
        }
        return sb.toString().stripTrailing();
    }

    /** 回喂的原文必须截断：模型上下文是稀缺资源，20KB 的原文只会让它更糊涂。 */
    public static String truncate(String text, int maxChars) {
        if (text == null) {
            return "(空)";
        }
        String flat = text.strip();
        return flat.length() <= maxChars ? flat : flat.substring(0, maxChars) + "…（已截断）";
    }
}
```

### 4.2 演示：脚本化模型

`devtools/ContractDemo.java` 用四条**预设回复**模拟模型：人话 → 缺字段 → 多余字段 → 正确。

**为什么不用真模型**：真模型没法保证"第一次一定不乖"，而本节要演示的恰恰是"不乖之后怎么办"。脚本化让失败路径**可复现**——这也是后面写测试的前提。

### 4.3 测试

`llm/PromptContractTest` 共 8 个用例，其中两条是本节的关键：

| 用例 | 拦住了什么 |
|---|---|
| `schemaUsesJsonPropertyNames` | **schema 字段名与解析器不一致**（§6 真跑出来的 bug） |
| `schemaIsClosedAndComplete` | 少了 `additionalProperties:false` 或某个 required |
| `unsupportedTypeFailsLoudly` | schema 生成器静默猜类型 |
| `repairLoopConverges` | 4 轮内收敛、每轮错误可追溯 |
| `unknownFieldFailsDespiteSuccessfulParse` | 多余字段被放过 |
| `givesUpAfterMaxRounds` | 死循环 / 无限重试 |
| `repairPromptIsSpecificAndBounded` | 回喂不含问题、或原样塞超长原文 |
| `schemaOrderMatchesRecordOrder` | 字段顺序漂移（可读性） |

---

## 5. 逐块拆解

**① 为什么 schema 用 `Map` 拼，而不是字符串模板**

字符串模板（`"{\"type\":\"object\",...}"`）有两个问题：转义容易错（1.3 已经踩过），且**没法被程序检查**。用 `Map` 拼、由 Jackson 序列化，你得到的是可断言的**数据结构**——测试里可以直接 `schema().get("additionalProperties")`。

**② 为什么 `additionalProperties: false` 是核心**

它是"封闭契约"的开关。不写它，模型多给字段是"合法"的，你的校验也只能放行——于是 `confidence` 这种东西会一路传进业务。写了它，**schema 与 1.4 的 `unknownFields` 判定才对得上**，闭环才闭合。

**③ 为什么 `required` 要包含所有字段**

因为 `Ticket` 是 record——**record 没有"可选字段"这个概念**。所有组件都在构造器里，都有值（可能是 null）。如果契约允许字段缺失，代码就得处理 null，而 null 一旦漏判就是 NPE（1.4 坑 3）。**要么契约要求全给，要么代码用 Optional 显式表达可选**，别两头都不清。

**④ 纠错提示为什么必须带"上次原文"**

只告诉模型"你错了"没用——它不知道上一轮自己说了什么（无状态调用）。所以回喂必须包含：**你上次的输出** + **具体哪条不合格** + **规则**。三者缺一，模型只能重新猜一次。

**⑤ 为什么原文要截断到 600 字符**

因为回喂的提示会**再乘以一轮 token 费用**。1.3b 算过账：输出 token 比输入贵 4 倍（本例 ¥8 vs ¥2）。一次 20KB 的原文回喂 ≈ 5000 token，光纠错就比正常调用贵。而且超长原文会让模型注意力分散——**截断既是省钱，也是提质**。

**⑥ 为什么 `maxRounds` 必须是参数而不是常量**

因为不同任务能容忍的轮次不同：解析工单可以试 3 次；写生产库的操作试 3 次就是灾难。**它是策略，不是配置**，所以放在方法签名里，让调用方显式决定。

**⑦ 为什么用 `Function<String,String>` 而不是定义接口**

本节只需要"给 prompt 还文本"这一个能力。等到 1.5 引入真实客户端（带超时、重试、成本统计）时再抽接口，那时才有足够信息决定接口该长什么样。**过早抽接口会造出一个只用一次的形状。**

---

## 6. 「故意改坏它」对照实验

### 实验 A：把 schema 的字段名改回"驼峰"——本节最值钱的坑

1.4 的 `Ticket` 里，`ticketId` 上有 `@JsonProperty("ticket_id")`。schema 生成时我一开始写的是：

```java
// 错误写法
JsonProperty annotation = component.getAnnotation(JsonProperty.class);
```

改这一行，重新编译运行演示。**演示会让你以为一切正常**：

```
=== ① 从 record 生成的 JSON Schema ===
    "ticketId" : {
  "required" : [ "ticketId", "title", "priority", "requester", "tags", "createdAt" ]
...
=== ④ 最终结果 ===
成功: true
工单: SD-2026-103 / VPN 连不上，需重置密码 / HIGH / [vpn, password]
```

**契约里要求 `ticketId`，解析器只认 `ticket_id`，而演示仍然成功**——因为脚本化模型第 4 轮恰好给的是 `ticket_id`（我手写的示例）。**演示只能证明"我喂的这些输入能过"，证明不了"契约与解析器一致"。**

真正拦住它的是测试：

```
[ERROR] Tests run: 30, Failures: 4, Errors: 0, Skipped: 0
  schemaUsesJsonPropertyNames      <<< FAILURE!
  schemaIsClosedAndComplete        <<< FAILURE!
  schemaOrderMatchesRecordOrder    <<< FAILURE!
  repairPromptIsSpecificAndBounded <<< FAILURE!
```

**根因**：`@JsonProperty` 的 `@Target` 里**没有 `RECORD_COMPONENT`**，所以 `RecordComponent.getAnnotation(...)` 永远返回 null；注解只传播到了**访问器方法和字段**上。正确写法是从访问器读：

```java
// 正确写法
JsonProperty annotation = component.getAccessor().getAnnotation(JsonProperty.class);
```

**这个坑的真实杀伤力**：如果我只跑演示、不写断言，上线后模型会忠实地按 `ticketId` 输出——然后 1.4 的解析器把它当未知字段忽略，`ticketId` 变 null，工单落库时才炸。**"契约错、演示绿"是最难查的一类 bug。**

### 实验 B：把 `maxRounds` 设成 1

```java
contract.runWithRepair(task, model, 1)
```

第一轮只要模型说了句人话，整轮直接失败。实测（`givesUpAfterMaxRounds` 的简化版）：`ok=false`、`attempts=1`。

**这不是 bug，是策略选择**——但你必须知道它意味着"用户第一次遇到不听话的模型就会看到失败"。1.8 会给这种情况一个"证据门"，明确告诉用户"没解析出来"，而不是假装成功。

### 实验 C：把回喂里的"上次输出"删掉

删掉 `【上一次的输出】` 那一段，只留【问题】。模型拿到的是"你错了，请输出 JSON"——**它没有任何可修正的锚点**，只能重新生成一份，很可能错在别的地方。这就是为什么"不带上下文的纠错"等于重试。

---

## 7. 验证与预期输出

```powershell
mvn -q clean compile
mvn -q dependency:build-classpath "-Dmdep.outputFile=target/cp.txt"
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.ContractDemo
```

实测输出（原文，节选；完整见仓库）：

```
=== ① 从 record 生成的 JSON Schema ===
{
  "type" : "object",
  "properties" : {
    "ticket_id" : { "type" : "string" },
    "title" : { "type" : "string" },
    "priority" : { "type" : "string", "enum" : [ "LOW", "NORMAL", "HIGH", "URGENT" ] },
    "requester" : { "type" : "string" },
    "tags" : { "type" : "array", "items" : { "type" : "string" } },
    "created_at" : { "type" : "string", "format" : "date-time" }
  },
  "required" : [ "ticket_id", "title", "priority", "requester", "tags", "created_at" ],
  "additionalProperties" : false
}

首轮 prompt 长度: 986 字符

=== ③ 三轮往返：人话 → 缺字段 → 多余字段 → 正确 ===
第 1 轮: ok=false, 问题=[不是合法 JSON: Unrecognized token '好的': was expecting (JSON String, Number, Array, Object or token 'null', 'true' or 'false')]
第 2 轮: ok=false, 问题=[title: title 不能为空]
第 3 轮: ok=false, 问题=[多余字段: [confidence]]
第 4 轮: ok=true, 问题=[]

=== ④ 最终结果 ===
成功: true
工单: SD-2026-103 / VPN 连不上，需重置密码 / HIGH / [vpn, password]
总轮次: 4（每多一轮，就多一次 token 费用）

=== ⑤ 纠错提示长什么样（第一次失败后）===
纠错 prompt 长度: 927 字符
你上一次的输出不能作为工单使用。请**只输出修正后的 JSON**，不要解释。

【上一次的输出】
好的，我已经帮你把这张工单记下来了，优先级比较高。

【问题】
- 不是合法 JSON: Unrecognized token '好的': was expecting (...)

【仍然要遵守的 schema】
{ ... 与首轮同一个 schema ... }
```

**三个值得注意的数**

| 数 | 含义 |
|---|---|
| 首轮 prompt **986 字符** | schema 长度约为任务的 3 倍——契约本身也是成本 |
| 纠错 prompt **927 字符** | 比首轮短，因为原文被截到 600 字符 |
| 4 轮才收敛 | 每一轮都是一次完整调用：**总 token 约是成功的 4 倍** |

最后一条是本章最现实的结论：**契约越严，失败轮次越多，钱越贵**。所以 1.4b 的工程目标不是"把 schema 写到最严"，而是"严到模型能稳定满足"。

跑测试：

```
[INFO] Tests run: 3  ... AsyncDemoTest
[INFO] Tests run: 2  ... AppPropertiesBindingTest
[INFO] Tests run: 8  ... PromptContractTest
[INFO] Tests run: 4  ... RawLlmClientTest
[INFO] Tests run: 6  ... TokensTest
[INFO] Tests run: 7  ... TicketParserTest
[INFO] Tests run: 30, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：契约说 `ticketId`，解析器认 `ticket_id`

**现象**：模型严格照 schema 输出，字段名全对，但落库时 `ticket_id` 是 null。人工检查 JSON，明明有值。

**定位**：打印 schema 与 `KNOWN_FIELDS`（1.4 里那份白名单）做对照。

```java
System.out.println(contract.schemaJson());
System.out.println(TicketParser.KNOWN_FIELDS);
```

两份列表字段名对不上 → 契约与解析器已经分叉。

**根因**：`@JsonProperty` 读不到——`@Target` 不含 `RECORD_COMPONENT`（§6 实验 A 的完整复现）。

**修法**：从访问器或字段读注解；**并且加一条断言**：

```java
assertThat(properties.keySet())
        .containsExactly("ticket_id", "title", "priority", "requester", "tags", "created_at");
```

这条断言的价值在 §6 里已经证明了：演示全绿的时候，只有它变红。

### 坑 2：纠错时把整段堆栈回喂，token 直接翻倍

**现象**：加上纠错后，单次失败请求的费用从 ¥0.0005 涨到 ¥0.02（40 倍）。日志里提示长度 2 万多字符。

**定位**：打印 `repairPrompt(...).length()`。

**根因**：把 `e.printStackTrace()` 的结果、完整的工具输出、整个响应体都塞进了纠错提示。**模型不需要堆栈**——它需要的是"哪个字段、什么原因"。

**修法**（三条一起做）：

1. 只回喂**结构化的问题列表**（`problems` + `unknownFields`），不回堆栈；
2. 原文截断到 600 字符（`truncate`）；
3. 记录每轮的 prompt 长度与 token 数，**把"纠错成本"变成一个可观测指标**（1.5 会做 token 统计）。

### 坑 3：纠错重试带来重复副作用

**现象**：解析失败 → 纠错重试 → 成功 → 但工单系统里出现了两条记录。

**根因**：把"解析"和"写工单"放在同一个重试循环里。第一次解析其实成功了，只是格式不对；写操作已经发生，第二轮又写了一次。

**修法**：**重试只包住"模型调用 + 解析"，不包住任何写操作**。写操作要么等解析稳定后再执行，要么带幂等键（3.5 的人工审批会正式处理这件事）。

---

## 9. 自检与作业

**Q1：schema 已经是 `additionalProperties: false` 了，为什么还要在代码里判 `unknownFields`？**

<details><summary>答案</summary>

因为 **schema 对模型没有强制力**。它只是一个很强的提示，模型仍可能多输出字段。`additionalProperties` 的真正作用对象是**你的校验器**（strict 模式的 Jackson / 或 JSON Schema 校验库），不是模型。所以判定必须在代码里，schema 是"期望"，校验是"事实"。

</details>

**Q2：为什么纠错循环里"成功"的定义是 `ok() && unknownFields.isEmpty()`，而不是只看 `ok()`？**

<details><summary>答案</summary>

因为 1.4 的解析器对未知字段是**宽松**的（Jackson 3 默认忽略）。只判 `ok()` 会把"多输出字段"当成功，于是契约里写的 `additionalProperties:false` 形同虚设。**严格性必须由调用方显式加上**，这就是"契约"和"解析器配置"要对齐的地方。

</details>

**Q3：4 轮才成功，值得吗？**

<details><summary>答案</summary>

要看失败率。如果 90% 的任务一次就过，那 4 轮的**平均**成本只比 1 轮高一点；如果一半任务要 4 轮，说明契约写得太严或任务太难，应该**放宽契约或拆任务**，而不是继续加轮次。判断依据是"每轮成功率"这个分布，不是"最长轮次"。

</details>

**动手任务（做到这步算通过）**

给 `PromptContract` 加一个 `stats()`：跑一批（≥5 条）任务后，统计"一次通过率 / 平均轮次 / 每轮失败原因分布"。

通过标准：

- 打印出形如 `一次通过: 3/5, 平均轮次: 1.8, 失败原因: {不是合法JSON=1, title缺失=1}` 的报告；
- 用 `mvn test` 加一条断言：喂 5 个"始终返回人话"的假模型，`平均轮次 == maxRounds`；
- 这个 `stats` 就是 5.3（评测）里"行为指标"的雏形。

**拓展挑战**

把 `renderPrompt` 的 schema 部分，从"完整 JSON Schema"换成"精简版"（只给字段名 + 类型 + 枚举，不给 `required`/`additionalProperties`），对比两种写法的：

1. 首轮 prompt 长度（省了多少 token）；
2. 一次通过率（掉了多少）。

**这个权衡没有标准答案**——它取决于你的模型有多听话。而"怎么量出来"，正是阶段五要做的事。

---

## 10. 本节小结与延伸

**三行回顾**

1. 契约 = **schema（机器可检查）+ 人话补充（schema 表达不了的）+ 纠错通道（不合格怎么办）**；三者缺一，模型就只能靠猜。
2. 从 record 反射生成 schema 的坑在**注解读不到**：`@JsonProperty` 的 `@Target` 不含 `RECORD_COMPONENT`，必须从 `getAccessor()` 读——否则契约说 `ticketId`、解析器认 `ticket_id`，**演示全绿、线上全错**。
3. 纠错回喂三原则：**具体**（字段 + 原因）、**短**（原文截断）、**只让它输出 JSON**；并且 `maxRounds` 是策略不是常量。

**延伸阅读**

- JSON Schema 规范（`additionalProperties` / `required` / `format` 的准确含义）：<https://json-schema.org/understanding-json-schema/>
- `java.lang.reflect.RecordComponent`：<https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/reflect/RecordComponent.html>
- `@JsonProperty` 的 `@Target` 定义（注意没有 `RECORD_COMPONENT`）：<https://javadoc.io/doc/com.fasterxml.jackson.core/jackson-annotations/latest/com/fasterxml/jackson/annotation/JsonProperty.html>

**下一节预告**：1.5 会给客户端装上三件事：**超时、重试、异常分层**。你会看到本节这个"4 轮纠错"在真实网络下会变成什么——超时要重试、429 要退避、401 必须立刻失败，而**纠错轮次消耗的是另一个预算**（语义预算），两者不能混在一个循环里。

---

## 修订记录

- 2026-12-06 初稿（脚本化模型 4 轮往返实测；schema/prompt 长度 986/927 字符）
- 2026-12-06 修：schema 字段名从"驼峰"改为读 `@JsonProperty` 的值（原写法读不到注解，演示仍绿、4 条测试红——已作为 §6 实验 A 保留）
