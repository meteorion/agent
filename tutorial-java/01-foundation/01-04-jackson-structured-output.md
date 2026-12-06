---
section: "1.4"
title: "用 Jackson + Validation 把一段文字变成结构化数据"
stage: 1
status: done
depth: L2
difficulty: 2
minutes: 75
milestone: M1
depends_on: ["1.3"]
produces:
  - "src/main/java/com/example/servicedesk/models/Ticket.java"
  - "src/main/java/com/example/servicedesk/models/TicketParser.java"
verifies: "喂多余字段/缺字段的 JSON，给出可读纠错而非崩溃"
part: null
updated: "2026-12-06"
---

# 1.4 用 Jackson + Validation 把一段文字变成结构化数据

## 0. 本节导航

**位置**：1.3 用正则从 JSON 里抠字段，只够应付一个 content。本节换成真正的反序列化，并补上"合法但业务不合规"这一层校验。1.4b 会把 `Ticket` 变成 JSON Schema 塞进 prompt。

**本节你将获得**

1. 认清一个 Java 版独有的坑：**Spring Boot 4.2 默认给的是 Jackson 3**（`tools.jackson.*`），网上九成教程是 Jackson 2（`com.fasterxml.jackson.databind.*`），照抄必编译失败。
2. 一张**实测出来的默认值对照表**：Jackson 3 的"未知字段"与"原始类型 null"两个默认行为，跟 Jackson 2 **正好相反**。
3. 分清"解析成功"和"数据合法"——缺字段时 Jackson 给 `null`，是 Validation 在兜底。
4. 五种烂输入（多余字段 / 缺字段 / 枚举错 / 时间错 / 根本是段人话）都能拿到**能读的错**，而不是带 300 字堆栈的异常。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 1.3b 已完成 | `mvn test` | 22 个用例全绿（含本节 7 个） |
| 依赖已解析 | `mvn -q dependency:resolve` | 不报错 |

**难度** ★★☆☆☆　**时长** 75 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：你照着教程写了 `import com.fasterxml.jackson.databind.ObjectMapper;`，然后 IDEA 一片红。**

不是你的错：Spring Boot 4.2 的 JSON 栈已经换成 **Jackson 3**，包名从 `com.fasterxml.jackson.databind` 变成 `tools.jackson.databind`。更麻烦的是——**注解还在 `com.fasterxml.jackson.annotation`**（Jackson 3 复用了 2.x 的注解包），所以你会看到"一半红一半不红"的诡异状态。

**场景二：模型多吐了一个字段，你的服务 500。**

```json
{"ticket_id": "SD-1", "title": "VPN 连不上", "priority": "HIGH", "confidence": 0.92}
```

Jackson 2 默认**报错**：`Unrecognized field "confidence"`。Jackson 3 默认**忽略**。同一份代码换个大版本，行为就反转了——**如果你的测试没覆盖这一条，你根本不知道它变了。**

**场景三：文档说"必填"，代码里却是 `null`。**

模型漏了 `title`，Jackson 反序列化**不报错**，给你一个 `title=null` 的工单。一路传到数据库，`NOT NULL` 约束把你拦下——但此时错误信息里已经没有"模型漏了 title"这个线索了。

本节要建立的就是这三层的分工：**Jackson 管形状，Validation 管规则，业务层只管用。**

---

## 2. 核心概念与架构设计

### 2.1 类比：报关

把模型输出当成一批进口货：

| 报关环节 | 本节对应 |
|---|---|
| 海关验单：单据是否能读懂 | Jackson 反序列化（JSON → 对象） |
| 商品检验：货是否符合标准 | Bean Validation（`@NotBlank` / `@NotNull` / `@Size`） |
| 入库上架 | 业务代码拿到 `Ticket` 使用 |

> **这个类比在哪儿失效**：海关不会"猜"你的单子。而 Jackson **会**——`"priority": 1` 可能被强行转成枚举、`"123"` 可能被转成数字 123。这种"体贴"在模型输出场景里是风险，不是便利（§8 坑 2）。

### 2.2 三层结构

```
模型吐出的文本
      │
      ▼
┌──────────────────────────┐
│ ① readTree：能解析成 JSON 吗 │  失败 → "不是合法 JSON: ..."
└──────────────────────────┘
      │
      ▼
┌──────────────────────────┐
│ ② treeToValue：形状对得上吗 │  失败 → "字段类型或取值不对: ..."
│    · 枚举值在不在列表里      │
│    · 时间能不能解析          │
│    · 未知字段 → 忽略但记录   │
└──────────────────────────┘
      │
      ▼
┌──────────────────────────┐
│ ③ Validator：业务规则满足吗  │  失败 → ["title: title 不能为空", ...]
│    · 该填的填了吗            │
│    · 长度/范围对不对         │
└──────────────────────────┘
      │
      ▼
   Ticket（可以安全使用）
```

**关键设计**：三步的失败**分开报告**。因为它们的处理方式不同——① 可以重试一次；② 说明 prompt 里的形状说明不够；③ 说明模型漏了信息，需要追问或补默认值。

### 2.3 Jackson 3 的默认值（本节实测）

| 行为 | Jackson 2 默认 | **Jackson 3 默认** | 影响 |
|---|---|---|---|
| 未知字段 | **报错**（`FAIL_ON_UNKNOWN_PROPERTIES=true`） | **忽略**（`false`） | 模型多吐字段不再炸，但也悄悄丢了信息 |
| 原始类型给 `null` | 允许（转成 0/false） | **报错**（`FAIL_ON_NULL_FOR_PRIMITIVES=true`） | `int` 字段缺失会失败，`String` 缺失仍是 null |
| `java.time` | 要注册 `JavaTimeModule` | **原生支持** | `Instant`/`LocalDate` 直接能用 |
| 异常类型 | **受检** `IOException` | **非受检** `JacksonException extends RuntimeException` | 不用再写 `throws`，但也更容易漏捕获 |

四条里前两条最容易踩，因为它们**方向相反**：你以为"升级后更严格了"，实际上是"未知字段更松、原始类型更严"。

### 2.4 边界：什么时候别这么写

- **模型输出结构会频繁变**（比如你在做实验）时，严格模式会让你每天都在改代码；先宽松 + 记住未知字段，稳定后再收紧。
- **需要保留原始 JSON**（审计、回放）时，解析后别丢原文——本节的 `ParseResult` 只留了解析结果，生产里应加 `rawJson` 字段。
- **字段超过 20 个**时，别用一个大 record；拆成嵌套 record，否则一个校验错误要滚三屏才能定位。

---

## 3. 环境与版本

### 3.1 加依赖（groupId 是 `tools.jackson`）

```xml
<!-- pom.xml -->
<dependency>
  <groupId>tools.jackson.core</groupId>
  <artifactId>jackson-databind</artifactId>
  <!-- 版本由 Spring Boot 4.2 的 BOM 管理：3.1.8 -->
</dependency>
```

**不要写 `com.fasterxml.jackson.core:jackson-databind`**：那是 Jackson 2 的坐标，虽然 BOM 里也还管着它（2.21.8），但 Boot 4.2 自己的 JSON 支持用的是 3.x。两者同时在类路径上时，你会遇到同名类两套、注解行为不一致的怪问题。

实测依赖形状：

```powershell
mvn -q dependency:tree "-Dincludes=*jackson*"
```

```
[INFO] \- tools.jackson.core:jackson-databind:jar:3.1.8:compile
[INFO]    +- com.fasterxml.jackson.core:jackson-annotations:jar:2.21:compile
[INFO]    \- tools.jackson.core:jackson-core:jar:3.1.8:compile
```

**注意第三行的 `com.fasterxml...jackson-annotations`**：Jackson 3 **复用了 2.x 的注解包**。所以你写 `@JsonProperty` 时 `import com.fasterxml.jackson.annotation.JsonProperty;` 是对的，而 `ObjectMapper` 要用 `tools.jackson.databind...`。一半新一半旧，这就是最容易抄错的地方。

### 3.2 本节验证过的版本组合

| 组件 | 版本 | 来源 |
|---|---|---|
| Spring Boot | 4.2.0 | parent |
| jackson-databind | **3.1.8** | BOM |
| jackson-annotations | 2.21 | databind 传递 |
| Hibernate Validator | **9.1.6.Final** | starter-validation 传递 |
| 表达式语言 | jakarta.el（传递） | Validation 需要 |

运行独立 demo 时，用 Maven 导出完整类路径，别手拼：

```powershell
mvn -q dependency:build-classpath "-Dmdep.outputFile=target/cp.txt"
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.StructuredOutputDemo
```

---

## 4. 代码实战

### 4.1 `Ticket.java`

```java
// file: src/main/java/com/example/servicedesk/models/Ticket.java
package com.example.servicedesk.models;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

public record Ticket(

        @NotBlank(message = "ticket_id 不能为空")
        @JsonProperty("ticket_id")
        String ticketId,

        @NotBlank(message = "title 不能为空")
        String title,

        @NotNull(message = "priority 不能为空")
        Priority priority,

        @NotBlank(message = "requester 不能为空")
        String requester,

        @Size(max = 5, message = "tags 最多 5 个")
        List<String> tags,

        @NotNull(message = "created_at 不能为空")
        @JsonProperty("created_at")
        Instant createdAt) {

    /** 优先级。故意用全大写：模型输出小写时必须报错，而不是猜。 */
    public enum Priority {
        LOW, NORMAL, HIGH, URGENT
    }
}
```

### 4.2 `TicketParser.java`

```java
// file: src/main/java/com/example/servicedesk/models/TicketParser.java
package com.example.servicedesk.models;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.util.List;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class TicketParser implements AutoCloseable {

    /** 解析结果。ticket 为 null 时，problems 一定有内容。 */
    public record ParseResult(Ticket ticket, List<String> unknownFields, List<String> problems) {
        public boolean ok() {
            return ticket != null && problems.isEmpty();
        }
    }

    /** 模型被要求输出的全部字段名。未知字段靠这张表识别。 */
    static final Set<String> KNOWN_FIELDS =
            Set.of("ticket_id", "title", "priority", "requester", "tags", "created_at");

    private final JsonMapper mapper;
    private final Validator validator;
    private final ValidatorFactory validatorFactory;

    /** 默认宽松模式：未知字段忽略（Jackson 3 的默认行为）。 */
    public TicketParser() {
        this(JsonMapper.builder().build());
    }

    public TicketParser(JsonMapper mapper) {
        this.mapper = mapper;
        this.validatorFactory = Validation.buildDefaultValidatorFactory();
        this.validator = validatorFactory.getValidator();
    }

    public ParseResult parse(String json) {
        if (json == null || json.isBlank()) {
            return new ParseResult(null, List.of(), List.of("输入为空"));
        }

        JsonNode root;
        try {
            root = mapper.readTree(json);
        } catch (JacksonException e) {
            return new ParseResult(null, List.of(), List.of("不是合法 JSON: " + firstLine(e.getMessage())));
        }

        if (root == null || !root.isObject()) {
            return new ParseResult(null, List.of(), List.of("顶层必须是 JSON 对象，实际是: " + root));
        }

        List<String> unknown = root.propertyNames().stream()
                .filter(name -> !KNOWN_FIELDS.contains(name))
                .sorted()
                .toList();

        Ticket ticket;
        try {
            ticket = mapper.treeToValue(root, Ticket.class);
        } catch (JacksonException e) {
            return new ParseResult(null, unknown, List.of("字段类型或取值不对: " + firstLine(e.getMessage())));
        }

        List<String> problems = validator.validate(ticket).stream()
                .map(TicketParser::describe)
                .sorted()
                .toList();

        return new ParseResult(ticket, unknown, problems);
    }

    private static String describe(ConstraintViolation<Ticket> violation) {
        return violation.getPropertyPath() + ": " + violation.getMessage();
    }

    private static String firstLine(String message) {
        if (message == null) {
            return "(无消息)";
        }
        int index = message.indexOf('\n');
        return index < 0 ? message : message.substring(0, index);
    }

    /** 供测试与演示复用：校验器工厂用完要关。 */
    @Override
    public void close() {
        validatorFactory.close();
    }
}
```

### 4.3 演示入口

`devtools/StructuredOutputDemo.java` 把六种输入依次喂进去：正常、缺 title、枚举错、时间错、非 JSON、以及宽松/严格对照。

### 4.4 测试

`models/TicketParserTest` 共 7 个用例：

| 用例 | 断言要点 |
|---|---|
| `parsesValidJsonAndReportsUnknownFields` | `ok()`；`unknownFields == [confidence]`；字段值正确 |
| `missingTitleIsValidationFailureNotParseFailure` | `ticket != null`（解析过了）但 `title == null` 且 `problems` 有 `title:` |
| `unknownEnumValueIsReadable` | 报错含 `CRITICAL` 与 `Enum` |
| `badInstantIsReadable` | 报错含 `Instant` |
| `nonJsonIsReadable` | 报错以「不是合法 JSON」开头 |
| `strictModeRejectsUnknownFields` | 严格模式下同一份 JSON 整体失败 |
| `jackson3DefaultsDifferFromJackson2` | 把 2.x/3.x 默认值反转固化成断言 |

---

## 5. 逐块拆解

**① 为什么先 `readTree` 再 `treeToValue`，而不是直接 `readValue`**

直接 `readValue` 有两个做不到的事：

- **分不清"不是 JSON"和"字段类型错"**——两者都会抛 `JacksonException`，但处理方式完全不同；
- **拿不到未知字段清单**。要"忽略但记录"，就得先有一棵能遍历的树。

多一次解析的代价可以忽略（毫秒级），换来的是可分类的错误。

**② 未知字段为什么要"记录"而不是"丢弃"**

因为模型多吐字段往往是**信号**：它以为说好的 schema 里有 `confidence`。如果你彻底静默，你永远不知道 prompt 和代码脱节了。记录之后可以打一条 `WARN`，再在 1.4b 把它补进 schema 或明确禁止。

**③ 缺字段为什么给 `null` 而不是报错**

Jackson 的默认策略：`FAIL_ON_MISSING_CREATOR_PROPERTIES=false`。对 `String`/`List` 字段，缺失 → `null`；对 `int` 这种原始类型，缺失 → 试图塞 null → 撞上 `FAIL_ON_NULL_FOR_PRIMITIVES=true` 而报错。**同一个"缺字段"，在两种类型上表现完全不同**，这是 Java 特有的不对称。

**④ 为什么在 record 上用 `@NotBlank`**

Bean Validation 对 record 直接按组件读值调用 getter 校验，不需要额外配置。**`@NotBlank` 比 `@NotNull` 更严格**：空串 `""` 也能过 `@NotNull`，但过不了 `@NotBlank`——模型很爱输出空串。

**⑤ 为什么 `@JsonProperty("ticket_id")` 而不是把 record 字段命名成 `ticket_id`**

Java 命名规范要求驼峰。用注解做映射，是"代码符合 Java 惯例、协议符合 API 惯例"的唯一干净解法。**反过来把字段叫 `ticket_id` 也能跑，但你会被 IDE 和代码评审反复提醒。**

**⑥ 为什么 `ParseResult` 三个字段并列**

`ticket` / `unknownFields` / `problems` 是三类信息，不是"成功/失败"布尔值。把它们并列，调用方可以：

```java
var r = parser.parse(text);
if (r.ticket() != null) { /* 形状对了，可以先落库草稿 */ }
if (!r.problems().isEmpty()) { /* 但内容不合规，要走追问 */ }
if (!r.unknownFields().isEmpty()) { log.warn("模型多吐了字段: {}", r.unknownFields()); }
```

---

## 6. 「故意改坏它」对照实验

### 实验 A：把 Jackson 2 的坐标抄进来

```xml
<!-- 改成 Jackson 2 -->
<dependency>
  <groupId>com.fasterxml.jackson.core</groupId>
  <artifactId>jackson-databind</artifactId>
</dependency>
```

然后保持 `import tools.jackson.databind.json.JsonMapper;` 不变。结果：编译期就红（`package tools.jackson.databind.json does not exist` 或类找不到）。**反过来，改 import 到 `com.fasterxml`、坐标用 `tools.jackson`，也一样红。** 这两个坐标不能各改一半。

### 实验 B：打开严格模式，看同一个 JSON 怎么死

前面 demo 的 ⑥ 已经跑了：

```
宽松(默认) -> ok=true, unknownFields=[confidence]
严格       -> ok=false, problems=[字段类型或取值不对: Unrecognized property "confidence" (class com.example.servicedesk.models.Ticket), not marked as ignorable (6 known properties: "ticket_id", "title", "priority", "requester", "tags", "created_at")]
```

**注意报错里带出了 6 个合法字段名**——这是 Jackson 3 的改进，排查时不用再去翻代码。

### 实验 C：把 `priority` 写成小写

把输入改成 `"priority": "high"`。结果：

```
字段类型或取值不对: Cannot deserialize value of type `...Ticket$Priority` from String "high": not one of the values accepted for Enum class: [URGENT, HIGH, LOW, NORMAL]
```

**枚举是大小写敏感的**。模型很爱输出小写或 `High`，这要么在 prompt 里写死"必须全大写"（1.4b），要么在解析层做归一化——**不要靠"Jackson 应该能懂"**。

---

## 7. 验证与预期输出

```powershell
mvn -q clean compile
mvn -q dependency:build-classpath "-Dmdep.outputFile=target/cp.txt"
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.StructuredOutputDemo
```

实测输出（原文，完整）：

```
12:09:49.355 [main] INFO org.hibernate.validator.internal.util.Version -- HV000001: Hibernate Validator 9.1.6.Final

=== ① 正常 JSON（但多了一个 confidence 字段） ===
ok          : true
ticket      : SD-2026-001 / VPN 连不上 / HIGH / tags=[vpn, network] / 2026-12-06T09:30:00Z
多余字段    : [confidence]

=== ② 缺 title ===
ok          : false
ticket      : SD-2026-002 / null / NORMAL / tags=null / 2026-12-06T10:00:00Z
问题        : [title: title 不能为空]

=== ③ priority 给了不认识的值 CRITICAL ===
ok          : false
问题        : [字段类型或取值不对: Cannot deserialize value of type `com.example.servicedesk.models.Ticket$Priority` from String "CRITICAL": not one of the values accepted for Enum class: [URGENT, HIGH, LOW, NORMAL]]

=== ④ created_at 不是时间 ===
ok          : false
问题        : [字段类型或取值不对: Cannot deserialize value of type `java.time.Instant` from String "昨天下午": Failed to deserialize `java.time.Instant` (with format 'ParseCaseSensitive(false)Instant()'): (java.time.format.DateTimeParseException) Text '昨天下午' could not be parsed at index 0]

=== ⑤ 模型直接回了一段人话 ===
ok          : false
问题        : [不是合法 JSON: Unrecognized token '好的': was expecting (JSON String, Number, Array, Object or token 'null', 'true' or 'false')]

=== ⑥ 同一个 JSON，宽松 vs 严格 ===
宽松(默认) -> ok=true, unknownFields=[confidence]
严格       -> ok=false, problems=[字段类型或取值不对: Unrecognized property "confidence" (class com.example.servicedesk.models.Ticket), not marked as ignorable (6 known properties: "ticket_id", "title", "priority", "requester", "tags", "created_at")]
```

**读懂第 ② 组的怪现象**：`ok=false` 但 `ticket` 不是 null，`title` 是 null。**解析层没失败，失败的是校验层。** 这就是 §2.2 说的"三步分开报告"的价值——如果合成一个 `Optional.empty()`，你就不知道是该重试、改 prompt 还是追问用户。

跑测试：

```
[INFO] Tests run: 3 ... AsyncDemoTest
[INFO] Tests run: 2 ... AppPropertiesBindingTest
[INFO] Tests run: 4 ... RawLlmClientTest
[INFO] Tests run: 6 ... TokensTest
[INFO] Tests run: 7 ... TicketParserTest
[INFO] Tests run: 22, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：照抄 Jackson 2 的教程，三个地方同时不对

**现象**：IDEA 里 `ObjectMapper` 类找不到；`@JsonProperty` 却能找到；`try/catch (IOException)` 报"永远不会抛出"。

**定位**：`mvn dependency:tree -Dincludes=*jackson*` 看实际坐标。

**根因**：Jackson 3 的三处变更——**坐标**（`tools.jackson.core`）、**包名**（`tools.jackson.databind`）、**异常变非受检**。而**注解包没变**（还在 `com.fasterxml.jackson.annotation`），所以错误看起来"不成体系"。

**修法**：

| 你要写 | 该 import |
|---|---|
| `ObjectMapper` / `JsonMapper` / `JsonNode` / `JacksonException` | `tools.jackson.databind.*` / `tools.jackson.core.*` |
| `@JsonProperty` / `@JsonIgnoreProperties` / `@JsonCreator` | `com.fasterxml.jackson.annotation.*`（**仍是 2.x**） |

### 坑 2：Jackson 会"猜"，把不该转的转了

**现象**：模型给了 `{"ticket_id": 123}`（数字而不是字符串），你的 record 里是 `String ticketId`，结果拿到了 `"123"`，一路落库，下游按长度校验时才发现不对。

**实测证据**（用一个 10 行的探针程序跑同一份 mapper）：

```
数字给字符串 -> OK: T[a=x, b=1]
```

即 `{"b":"1"}` 被静默转成了 `int 1`。**Jackson 默认允许标量强转**（字符串 ↔ 数字 ↔ 布尔），这在"人写配置"场景是便利，在"模型输出"场景是隐患。

**修法**：在 1.4b 的严格契约里关闭标量强转（或对关键字段用 `@JsonFormat(shape = STRING)` 锁定形状）；本节先**知道它能转**，别把"能过"当成"对了"。

### 坑 3：`tags` 缺字段是 `null`，不是空列表

**现象**：`for (String tag : ticket.tags())` 抛 NPE，堆栈指向一段根本没错的代码（因为数据是 null）。

**根因**：Jackson 对缺失的集合字段给 `null`，不会给 `Collections.emptyList()`。而"没给 tags"和"给了空 tags"是两件事——前者是模型漏了，后者是模型明确说没有。

**修法**：在 `Ticket` 里给紧凑构造器补默认值，把"没给"和"空"合并成一个语义（如果业务确实不区分）：

```java
public Ticket {
    tags = tags == null ? List.of() : List.copyOf(tags);
}
```

但要先想清楚：**你愿不愿意为了少写一个判空，丢掉"模型漏了字段"这个信号？** 本节的 `ParseResult` 选择保留信号（`tags` 保持 null），让调用方决定。

---

## 9. 自检与作业

**Q1：既然 Jackson 3 默认忽略未知字段，为什么还要记录它？**

<details><summary>答案</summary>

因为"忽略"解决的是"不要炸"，没解决"为什么会有"。模型吐出 schema 之外字段，通常意味着 prompt 与代码不一致（模型按另一份约定在输出）。记录并告警，能让你在它演变成"关键字段名对不上"之前发现。

</details>

**Q2：为什么第 ② 组里 `ticket` 不是 null，`ok()` 却是 false？**

<details><summary>答案</summary>

因为"解析"（JSON → 对象）成功了，失败的只是"校验"（对象是否满足业务规则）。`Ticket` 是合法对象，只是 `title` 为空。把两者混成一个布尔值，会让你失去"该重试还是该追问"的判断依据。

</details>

**Q3：`@NotNull` 和 `@NotBlank` 该用哪个？**

<details><summary>答案</summary>

对字符串几乎总是 `@NotBlank`。`@NotNull` 放行空串 `""`，而模型非常爱输出空串、`" "`、`"N/A"`。对数值/对象/集合，`@NotNull` 才是正确选择（`@NotBlank` 只适用于 CharSequence）。

</details>

**动手任务（做到这步算通过）**

给 `Ticket` 加一个 `List<Attachment> attachments`（`record Attachment(String name, long sizeBytes)`），并在 `TicketParser` 里对 `sizeBytes` 做范围校验（`@Min(0)`、`@Max(50 * 1024 * 1024)`）。

通过标准：

- 合法输入：`attachments` 正确解析；
- `sizeBytes = -1`：`problems` 里出现 `attachments[...].sizeBytes` 路径（注意 Bean Validation 对嵌套集合会给出带下标的路径）；
- 缺 `attachments`：`null` 而不是空列表——**和你做的第一个决定一致**。

**拓展挑战**

把 `TicketParser` 改成两种模式（`LENIENT` / `STRICT`），用一个枚举参数切换，并写一个参数化测试（`@ParameterizedTest`）对同一批 5 个输入跑两种模式，把"哪些输入只在严格模式失败"列成表。**这张表就是 1.4b 要讨论的"契约松紧"的起点。**

---

## 10. 本节小结与延伸

**三行回顾**

1. Spring Boot 4.2 用 **Jackson 3**：坐标 `tools.jackson.core`、包 `tools.jackson.databind`、异常变非受检，但**注解仍在 `com.fasterxml.jackson.annotation`**。
2. Jackson 3 的两个默认值与 2.x **相反**：未知字段默认忽略、原始类型给 null 默认报错；`java.time` 原生支持。
3. 解析（形状）、校验（规则）、业务（使用）是三层，**失败必须分开报告**——否则你分不清该重试、改 prompt 还是追问。

**延伸阅读**

- Jackson 3 的迁移说明（坐标、包名、默认值变化）：<https://github.com/FasterXML/jackson/wiki/Jackson-Release-3.0>
- `JsonMapper.Builder` 与 `builderWithJackson2Defaults()`：<https://javadoc.io/doc/tools.jackson.core/jackson-databind/latest/tools/jackson/databind/json/JsonMapper.html>
- Jakarta Bean Validation 规范：<https://beanvalidation.org/3.0/>

**下一节预告**：1.4b 会用同一份 `Ticket` 生成 **JSON Schema** 塞进 prompt——让模型"必须"按这个形状输出；并处理最麻烦的一步：**模型输出不合规时，把纠错提示回喂给它**。

---

## 修订记录

- 2026-12-06 初稿（Jackson 3.1.8 / Hibernate Validator 9.1.6 实测；六种输入输出均为真实运行结果）
