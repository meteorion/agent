---
section: "1.1"
title: "从空目录搭出能跑的 Spring Boot 工程"
stage: 1
status: done
depth: L2
difficulty: 1
minutes: 45
milestone: M1
depends_on: []
produces:
  - "pom.xml"
  - "src/main/java/com/example/servicedesk/ServicedeskApplication.java"
  - "src/main/java/com/example/servicedesk/config/AppProperties.java"
  - "src/main/resources/application.yml"
verifies: "删掉 target/ 后一条 mvn spring-boot:run 能重建并打印配置"
part: null
updated: "2026-12-06"
---

# 1.1 从空目录搭出能跑的 Spring Boot 工程

## 0. 本节导航

**位置**：全书起点。这一节不碰大模型，只解决一件事——**让一个能启动、能打包、配置错了会当场报错的 Java 工程立起来**。后面 1.2 的并发实验、1.3 的裸 HTTP 请求、1.8 的 RAG 问答，全部长在这套骨架上。

**本节你将获得**

1. 建出一个只写 3 个 `<dependency>`、**不写任何 `<version>`** 就能编译运行的 Maven 工程。
2. 说清 `spring-boot-starter-parent` 到底替你做了什么，以及它管不了什么。
3. 用 `record` + `@ConfigurationProperties` 把 YAML 变成强类型对象，配错时**启动即失败**并给出中文原因。
4. 打出可执行 jar，用 `java -jar` 脱离 IDE 与 Maven 跑起来。

**前置检查**（3 条，1 分钟自查）

| 检查 | 命令 | 通过标准 |
|---|---|---|
| JDK 21 | `java -version` | 输出含 `21.` |
| Maven 3.6+ | `mvn -v` | 第一行有 `Apache Maven 3.8` 或更高 |
| 能拉依赖 | 任意 `mvn -q dependency:resolve` | 不报 `Could not transfer artifact` |

**难度** ★☆☆☆☆　**时长** 45 分钟　**费用** 0 元（本节不调用任何模型）

---

## 1. 为什么需要它（痛点先行）

先看两个真实会发生的场景。

**场景一：一周后你改不动这个项目了。**

你按某篇博客搭了工程，`pom.xml` 里 23 个依赖各自带 `<version>`。三周后某个库发了安全补丁，你升级其中一个，启动时报：

```
java.lang.NoSuchMethodError: 'void com.fasterxml.jackson.databind.ObjectMapper.<init>(...)'
```

你看不懂，于是把那个依赖降回旧版本；结果另一个库开始报 `NoClassDefFoundError`。这就是**版本没有被统一管理**的代价：每个 `<version>` 都是一个人工坐标，它们之间是否兼容全靠运气。

**场景二：配置写错了，线上才发现。**

超时时间写成 `timeout: 30`（少了个 `s`），本地跑起来没问题——因为代码从没真正用过这个值。上线后第一次调用模型，请求 30 **毫秒**就超时，用户看到的是"系统繁忙"。

这两件事的共同点是：**骨架阶段留下的模糊，会在后面每一节继续收利息。**

所以本节的目标不是"跑起来一个 Hello World"，而是三件事同时成立：

- 版本有唯一来源（改版本只改一个地方）；
- 配置有唯一入口（写错了立刻报错，而不是等线上）；
- 产物能脱离开发环境运行（jar 能跑，说明你没依赖 IDE 的魔法）。

---

## 2. 核心概念与架构设计

### 2.1 类比：配菜清单 + 后厨流程

把 Maven 想成一家餐厅：

- `pom.xml` 是**配菜清单**——你要哪些食材（依赖）、做几份（打包）。
- `spring-boot-starter-parent` 是**总店的价目表**（BOM）——它规定"牛肉就用这个供应商的这批货"，所以你不需要在每个菜里再写供应商和批次。
- Maven 生命周期是**后厨流程**——`compile`（切配）→ `test`（试菜）→ `package`（装盘）→ `install`（入库）。

> **这个类比在哪儿失效**：BOM 只管"版本号一致"，不管"这些库凑一起会不会打架"。两个库都被 BOM 固定在兼容区间内，仍然可能因为**同一个类被两个包各带一份**而冲突。价目表能保证供应商一致，保证不了菜谱之间不串味。

### 2.2 一张图看清四条链路

```
mvn spring-boot:run
        │
        ▼
┌─────────────────────────────────────────────────────┐
│ ① Maven 解析 pom.xml                                │
│   parent = spring-boot-starter-parent 4.2.0         │
│     └─ 导入 spring-boot-dependencies（BOM）         │
│         └─ 几百个依赖的版本在这里一次性定死         │
└─────────────────────────────────────────────────────┘
        │ 编译 + 复制资源 → target/classes
        ▼
┌─────────────────────────────────────────────────────┐
│ ② Spring Boot 建容器                                │
│   扫描 @SpringBootApplication 所在包及子包          │
│   看到 @EnableConfigurationProperties               │
└─────────────────────────────────────────────────────┘
        │
        ▼
┌─────────────────────────────────────────────────────┐
│ ③ 绑定配置                                          │
│   application.yml 的 servicedesk.model.max-tokens   │
│              ↕ 宽松绑定（kebab ↔ camel）            │
│   AppProperties.Model.maxTokens                     │
│   绑完立刻跑 Bean Validation                        │
└─────────────────────────────────────────────────────┘
        │ 校验失败 → 启动中止（见 §6 实验 A/B）
        ▼
┌─────────────────────────────────────────────────────┐
│ ④ 跑 CommandLineRunner → 打印自检 → 进程退出        │
└─────────────────────────────────────────────────────┘
```

### 2.3 三个部件，各管一段

| 部件 | 它负责 | 它不负责 |
|---|---|---|
| `spring-boot-starter-parent` | 依赖版本、编译插件版本、资源过滤、`java.version` 生效 | 你的业务依赖选型；它不知道你要不要用向量库 |
| `@SpringBootApplication` | 组件扫描、自动配置、配置属性注册 | 帮你绑定字段名——那是 `@ConfigurationProperties` 的事 |
| `@ConfigurationProperties` + `@Validated` | 把 YAML/环境变量/命令行绑成对象，并校验 | 帮你决定"配错了该降级还是该崩"——那是你的策略 |

### 2.4 边界：什么时候别这么写

- **需要热更新配置**时，构造器绑定（`record`）就不合适了——对象建好即不可变。那种场景要用 `@RefreshScope` 或配置中心推送，本节不涉及。
- **配置项超过 60 个**时，不该塞进一个 `AppProperties`。按领域拆（`LlmProperties`、`RagProperties`），每个前缀一个类，否则改一个键要滚三屏。
- **在极热的调用路径上读配置**时，不要在循环里 `@Value` 注入字符串再解析——把解析结果缓存进字段。本节是启动期一次性绑定，没有这个问题。

---

## 3. 环境与版本

### 3.1 装 JDK 21（Windows 实测）

本机已有多个 JDK，`JAVA_HOME` 默认指向 17，**必须显式切到 21**：

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
$env:JAVA_TOOL_OPTIONS='-Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
```

三行的作用分别是：选 JDK、让 JVM 用 UTF-8 写控制台、让 PowerShell 用 UTF-8 读子进程输出。**少第三行，前两行也白设**（见 §8 坑 1）。

验证：

```powershell
java -version
```

预期（实测输出）：

```
openjdk version "21.0.8" 2025-07-15 LTS
OpenJDK Runtime Environment Microsoft-11933218 (build 21.0.8+9-LTS)
OpenJDK 64-Bit Server VM Microsoft-11933218 (build 21.0.8+9-LTS, mixed mode, sharing)
```

```powershell
mvn -v
```

预期（实测输出，注意它认的是 `$env:JAVA_HOME`，不是 PATH 里的 `java`）：

```
Apache Maven 3.8.1 (05c21c65bdfed0f71a2f2ada8b84da59348c4c5d)
Maven home: E:\Utils\Maven\apache-maven-3.8.1\bin\..
```

### 3.2 本节验证过的版本组合

| 组件 | 版本 | 由谁决定 |
|---|---|---|
| JDK | 21.0.8 LTS | 你（`$env:JAVA_HOME`） |
| Maven | 3.8.1 | 你（本机安装） |
| Spring Boot | 4.2.0 | `pom.xml` 的 `parent` |
| spring-boot-starter | 4.2.0 | BOM |
| spring-boot-starter-validation | 4.2.0 | BOM + Hibernate Validator 9.x |

> **Spring Boot 4.x 用 Jakarta 命名空间**（`jakarta.validation.*`），不是 `javax.*`。网上 Boot 2/3 的代码直接抄会编译不过——这是本节第一个会绊人的地方。

### 3.3 `.env.example`

Java 侧没有 `.env` 自动加载这回事，这个文件只是**文档**，告诉后来的人有哪些环境变量能覆盖配置：

```bash
# Spring Boot 不读 .env；真正生效的是 命令行参数 > 环境变量 > application.yml
SERVICEDESK_NAME=企业IT工单智能体
SERVICEDESK_MODEL_MAXTOKENS=1024
SERVICEDESK_TIMEOUT=30s
```

注意键名变换规则：`servicedesk.model.max-tokens` → `SERVICEDESK_MODEL_MAXTOKENS`（大写、点与杠变下划线）。

---

## 4. 代码实战

四个文件，加上一个测试，全部可运行。

### 4.1 `pom.xml`

```xml
// file: pom.xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>

  <parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>4.2.0</version>
    <relativePath/>
  </parent>

  <groupId>com.example</groupId>
  <artifactId>servicedesk-agent-java</artifactId>
  <version>0.1.0</version>

  <properties>
    <java.version>21</java.version>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
  </properties>

  <dependencies>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter</artifactId>
    </dependency>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-validation</artifactId>
    </dependency>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-test</artifactId>
      <scope>test</scope>
    </dependency>
  </dependencies>

  <build>
    <plugins>
      <plugin>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-maven-plugin</artifactId>
      </plugin>
    </plugins>
  </build>
</project>
```

### 4.2 `ServicedeskApplication.java`

```java
// file: src/main/java/com/example/servicedesk/ServicedeskApplication.java
package com.example.servicedesk;

import com.example.servicedesk.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
@EnableConfigurationProperties(AppProperties.class)
public class ServicedeskApplication {

    private static final Logger log = LoggerFactory.getLogger(ServicedeskApplication.class);

    public static void main(String[] args) {
        SpringApplication.run(ServicedeskApplication.class, args);
    }

    @Bean
    CommandLineRunner smokeReport(AppProperties props) {
        return args -> {
            log.info("=== servicedesk-agent-java 启动自检 ===");
            log.info("应用名        : {}", props.name());
            log.info("模型提供方    : {}", props.model().provider());
            log.info("模型名        : {}", props.model().name());
            log.info("单次输出上限  : {} tokens", props.model().maxTokens());
            log.info("请求超时      : {}", props.timeout());
            log.info("最大重试次数  : {}", props.maxRetries());
            log.info("单次预算      : {} CNY", props.budget().perRequestCny());
            log.info("每日预算      : {} CNY", props.budget().dailyCny());
            log.info("=== 配置全部绑定成功，1.1 验收通过 ===");
        };
    }
}
```

### 4.3 `AppProperties.java`

```java
// file: src/main/java/com/example/servicedesk/config/AppProperties.java
package com.example.servicedesk.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "servicedesk")
public record AppProperties(

        @NotBlank(message = "servicedesk.name 不能为空")
        String name,

        @NotNull(message = "servicedesk.model 整段缺失")
        @Valid
        Model model,

        @NotNull(message = "servicedesk.timeout 缺失")
        Duration timeout,

        @Min(value = 0, message = "servicedesk.max-retries 不能为负")
        int maxRetries,

        @NotNull(message = "servicedesk.budget 整段缺失")
        @Valid
        Budget budget) {

    public record Model(
            @NotBlank(message = "servicedesk.model.provider 不能为空")
            String provider,

            @NotBlank(message = "servicedesk.model.name 不能为空")
            String name,

            @Min(value = 1, message = "servicedesk.model.max-tokens 至少为 1")
            int maxTokens) {
    }

    public record Budget(
            @DecimalMin(value = "0.0", message = "单次预算不能为负")
            BigDecimal perRequestCny,

            @DecimalMin(value = "0.0", message = "每日预算不能为负")
            BigDecimal dailyCny) {
    }

    @AssertTrue(message = "servicedesk.timeout 必须大于 0（例如 30s）")
    public boolean isTimeoutSane() {
        return timeout != null && !timeout.isZero() && !timeout.isNegative();
    }
}
```

### 4.4 `application.yml`

```yaml
# file: src/main/resources/application.yml
spring:
  application:
    name: servicedesk-agent-java
  main:
    banner-mode: off

servicedesk:
  name: 企业IT工单智能体
  model:
    provider: mock
    name: mock-chat
    max-tokens: 1024
  timeout: 30s
  max-retries: 3
  budget:
    per-request-cny: 0.02
    daily-cny: 5.00

logging:
  level:
    root: WARN
    com.example.servicedesk: INFO
```

### 4.5 `AppPropertiesBindingTest.java`

```java
// file: src/test/java/com/example/servicedesk/config/AppPropertiesBindingTest.java
package com.example.servicedesk.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.servicedesk.ServicedeskApplication;
import java.math.BigDecimal;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class AppPropertiesBindingTest {

    @Autowired
    private AppProperties props;

    @Test
    @DisplayName("application.yml 能被绑成强类型对象")
    void bindsApplicationYaml() {
        assertThat(props.name()).isEqualTo("企业IT工单智能体");
        assertThat(props.model().provider()).isEqualTo("mock");
        assertThat(props.model().maxTokens()).isEqualTo(1024);
        assertThat(props.timeout()).isEqualTo(Duration.ofSeconds(30));
        assertThat(props.maxRetries()).isEqualTo(3);
        assertThat(props.budget().dailyCny()).isEqualByComparingTo(new BigDecimal("5.00"));
    }

    @Test
    @DisplayName("max-tokens 配成 0 时，启动直接失败并指出是哪个键")
    void rejectsOutOfRangeMaxTokens() {
        assertThatThrownBy(() -> new SpringApplicationBuilder(ServicedeskApplication.class)
                .run("--servicedesk.model.max-tokens=0", "--spring.main.banner-mode=off")
                .close())
                .hasStackTraceContaining("max-tokens")
                .hasStackTraceContaining("至少为 1");
    }
}
```

---

## 5. 逐块拆解

**① 为什么整份 `pom.xml` 没有一个 `<version>`（除了 parent 自己）**

`spring-boot-starter-parent` 的父 POM 里 `import` 了 `spring-boot-dependencies`，那是一张包含几百个依赖版本的清单。你写 `spring-boot-starter` 不带版本，Maven 就去清单里查。**这解决"版本漂移"，但解决不了"选型"**——清单里有 4 个 JSON 库、3 个日志门面，选哪个仍然是你的事（下一节 1.4 会撞上：Boot 4.2 默认给的是 Jackson 3，不是 Jackson 2）。

**② 为什么配置类用 `record` 而不是 class + getter/setter**

三个理由，按重要性排：

1. 配置在启动后不该再变。`record` 天然不可变，别人想改也没法改。
2. 构造器绑定要求字段全在构造器里。`record` 的组件就是构造器参数，天然满足。
3. 少写 40 行样板代码，读者能在一屏里看完整个配置契约。

代价也有：**不能有"先建空对象再逐字段填"的用法**，也不支持热更新。所以 `ApplicationRunner` 里别想着"改一下 props"——改不动。

**③ 绑定规则：`max-tokens` 怎么对上 `maxTokens`**

Spring Boot 的"宽松绑定"（relaxed binding）会忽略大小写、把 `-` 和 `_` 当成同一件事。所以下面四种写法等价：

```
servicedesk.model.max-tokens: 1024      # yaml 惯例
servicedesk.model.maxTokens: 1024       # 驼峰
SERVICEDESK_MODEL_MAXTOKENS=1024        # 环境变量
--servicedesk.model.max-tokens=1024     # 命令行
```

**但前缀不能随便写**：`@ConfigurationProperties(prefix = "servicedesk")` 里的 `servicedesk` 是硬边界，写成 `service-desk` 就一个字段都绑不上——而且**不会报错**，你只会看到一堆 null。

**④ `@Validated` 什么时候跑**

不是"每次读配置都校验"，而是**绑定的那一刻**（容器启动期）跑一次。绑完发现不合法，直接把启动流程掐断。这就是为什么"配置写错"能在启动的第一秒暴露，而不是等到线上第一次调用。

**⑤ 为什么用 `CommandLineRunner` 而不是在 `main` 里直接打印**

`main` 里的代码跑在容器**建好之前**，拿不到 Bean。`CommandLineRunner` 在容器刷新完成后执行，参数是真实注入的 Bean。这也是你会看到 `Started ServicedeskApplication in 1.015 seconds` 之后才出现自检日志的原因。

**⑥ 为什么日志用 `log.info` 而不是 `System.out.println`**

`System.out` 没有级别、没有时间戳、没有线程名，接不了 trace id，也无法在不同环境分别关掉。后面 5.5 做全链路追踪时，你会庆幸现在用的是 logger。

---

## 6. 「故意改坏它」对照实验

三个实验，每个都能让你亲眼看到"配错会怎样"。

### 实验 A：把 `max-tokens` 改成 0

在 `application.yml` 里把 `max-tokens: 1024` 改成 `0` 再启动：

```powershell
mvn -q spring-boot:run
```

实测输出（原文）：

```
***************************
APPLICATION FAILED TO START
***************************

Description:

Binding to target com.example.servicedesk.config.AppProperties failed:

    Property: servicedesk.model.maxTokens
    Value: "0"
    Reason: servicedesk.model.max-tokens 至少为 1


Action:

Update your application's configuration
```

**注意 `Property:` 显示的是 `maxTokens`（驼峰），不是你 yaml 里写的 `max-tokens`**——因为这句是 Java 字段路径，不是你填的键路径。第一次看会懵，记住这个区别能省半小时。

### 实验 B：把 `timeout` 设成 0s

```powershell
mvn -q spring-boot:run "-Dspring-boot.run.arguments=--servicedesk.timeout=0s"
```

实测输出（原文，节选）：

```
***************************
APPLICATION FAILED TO START
***************************

Description:

Binding to target com.example.servicedesk.config.AppProperties failed:

    Property: servicedesk.timeoutSane
    Value: "false"
    Reason: servicedesk.timeout 必须大于 0（例如 30s）
```

**为什么是 `timeoutSane` 而不是 `timeout`？** 因为 `@AssertTrue` 标在方法 `isTimeoutSane()` 上，属性名由方法名派生（去掉 `is`、首字母小写）。这是自定义约束的一个小陷阱：报错里的键名跟你配的键名对不上。

### 实验 C：以为 `.properties()` 能覆盖 `application.yml`

在测试里这么写，看起来天经地义：

```java
new SpringApplicationBuilder(ServicedeskApplication.class)
    .properties("servicedesk.model.max-tokens=0")   // 想覆盖成 0
    .run();
```

结果**启动成功，校验没触发**。原因：`SpringApplicationBuilder.properties()` 设置的是"默认属性"，优先级**低于** `application.yml`，所以 1024 仍然生效。这就是本节的真实翻车经历——我第一次写这个测试时它"通过了"，因为我当时断言的是"抛异常"，而它根本没抛。

正确写法是走命令行参数（优先级最高）：

```java
.run("--servicedesk.model.max-tokens=0")   // 这才盖得住 application.yml
```

实测确认命令行优先级更高：`SERVICEDESK_NAME=来自环境变量` 与 `--servicedesk.name=来自命令行` 同时存在时，打印的是"来自命令行"。

---

## 7. 验证与预期输出

### 7.1 跑测试

```powershell
mvn test
```

实测输出（节选，日志列按原文保留；`mvn -q test` 会把下面的 `[INFO]` 行一起静音，所以**看测试结果不要加 `-q`**）：

```
2026-12-06T11:52:03.982+08:00  INFO 19228 --- [servicedesk-agent-java] [           main] c.e.s.config.AppPropertiesBindingTest    : Starting AppPropertiesBindingTest using Java 21.0.8 with PID 19228 (started by meteor in E:\WorkSpace\personal\agent\servicedesk-agent-java)
2026-12-06T11:52:04.948+08:00  INFO 19228 --- [servicedesk-agent-java] [           main] c.e.s.config.AppPropertiesBindingTest    : Started AppPropertiesBindingTest in 1.421 seconds (process running for 5.015)
2026-12-06T11:52:04.952+08:00  INFO 19228 --- [servicedesk-agent-java] [           main] c.e.servicedesk.ServicedeskApplication   : === servicedesk-agent-java 启动自检 ===
2026-12-06T11:52:04.953+08:00  INFO 19228 --- [servicedesk-agent-java] [           main] c.e.servicedesk.ServicedeskApplication   : 应用名        : 企业IT工单智能体
2026-12-06T11:52:04.956+08:00  INFO 19228 --- [servicedesk-agent-java] [           main] c.e.servicedesk.ServicedeskApplication   : 请求超时      : PT30S
2026-12-06T11:52:04.958+08:00  INFO 19228 --- [servicedesk-agent-java] [           main] c.e.servicedesk.ServicedeskApplication   : === 配置全部绑定成功，1.1 验收通过 ===
[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

末尾还应有 `TEST_EXIT=0`（PowerShell 里用 `$LASTEXITCODE` 取）。

**`PT30S` 是什么？** 是 `java.time.Duration` 的标准文本格式（ISO-8601），`30s` 被解析成 `PT30S`。想让它显示成 `30s`，得在打印时格式化一下——这里故意保留原样，因为它能提醒你"配置值是对象，不是字符串"。

### 7.2 跑应用

```powershell
mvn -q spring-boot:run
```

实测输出（原文，已去掉 `Picked up JAVA_TOOL_OPTIONS` 提示行；`-q` 不影响应用日志）：

```
2026-12-06T11:52:11.813+08:00  INFO 4036 --- [servicedesk-agent-java] [           main] c.e.servicedesk.ServicedeskApplication   : Starting ServicedeskApplication using Java 21.0.8 with PID 4036 (E:\WorkSpace\personal\agent\servicedesk-agent-java\target\classes started by meteor in E:\WorkSpace\personal\agent\servicedesk-agent-java)
2026-12-06T11:52:11.816+08:00  INFO 4036 --- [servicedesk-agent-java] [           main] c.e.servicedesk.ServicedeskApplication   : No active profile set, falling back to 1 default profile: "default"
2026-12-06T11:52:12.388+08:00  INFO 4036 --- [servicedesk-agent-java] [           main] c.e.servicedesk.ServicedeskApplication   : Started ServicedeskApplication in 1.001 seconds (process running for 1.325)
2026-12-06T11:52:12.392+08:00  INFO 4036 --- [servicedesk-agent-java] [           main] c.e.servicedesk.ServicedeskApplication   : === servicedesk-agent-java 启动自检 ===
2026-12-06T11:52:12.392+08:00  INFO 4036 --- [servicedesk-agent-java] [           main] c.e.servicedesk.ServicedeskApplication   : 应用名        : 企业IT工单智能体
2026-12-06T11:52:12.392+08:00  INFO 4036 --- [servicedesk-agent-java] [           main] c.e.servicedesk.ServicedeskApplication   : 模型提供方    : mock
2026-12-06T11:52:12.392+08:00  INFO 4036 --- [servicedesk-agent-java] [           main] c.e.servicedesk.ServicedeskApplication   : 模型名        : mock-chat
2026-12-06T11:52:12.392+08:00  INFO 4036 --- [servicedesk-agent-java] [           main] c.e.servicedesk.ServicedeskApplication   : 单次输出上限  : 1024 tokens
2026-12-06T11:52:12.392+08:00  INFO 4036 --- [servicedesk-agent-java] [           main] c.e.servicedesk.ServicedeskApplication   : 请求超时      : PT30S
2026-12-06T11:52:12.392+08:00  INFO 4036 --- [servicedesk-agent-java] [           main] c.e.servicedesk.ServicedeskApplication   : 最大重试次数  : 3
2026-12-06T11:52:12.392+08:00  INFO 4036 --- [servicedesk-agent-java] [           main] c.e.servicedesk.ServicedeskApplication   : 单次预算      : 0.02 CNY
2026-12-06T11:52:12.393+08:00  INFO 4036 --- [servicedesk-agent-java] [           main] c.e.servicedesk.ServicedeskApplication   : 每日预算      : 5.0 CNY
2026-12-06T11:52:12.393+08:00  INFO 4036 --- [servicedesk-agent-java] [           main] c.e.servicedesk.ServicedeskApplication   : === 配置全部绑定成功，1.1 验收通过 ===
```

看到最后一行且**进程自己退出**（非 Web 应用，跑完 Runner 就结束），即通过。实测 `EXIT=0`。

### 7.3 打成 jar 脱离 Maven 运行

```powershell
mvn -q -DskipTests package
java -jar target/servicedesk-agent-java-0.1.0.jar
```

实测：`PACKAGE_EXIT=0`，产物 `servicedesk-agent-java-0.1.0.jar` 大小 11,172,165 字节（约 10.7 MB——只剩容器、日志、校验器与测试框架，没有 Web 服务器；1.3 起会继续长），`JAR_EXIT=0`，输出与 7.2 一致。

**这一步是本节真正的验收**：jar 能跑，说明你的工程没有偷偷依赖 IDE 的类路径，也没有依赖 `mvn` 的环境变量。

---

## 8. 生产环境踩坑实录

### 坑 1：中文日志全是 `����Լ�`——乱码不一定出在 Java 这一端

**现象**：`mvn test` 输出里，中文变成

```
c.e.s.s.ServicedeskApplication   : === servicedesk-agent-java ����Լ� ===
```

**定位**：先确认编码链的三个环节——JVM 写出编码、控制台代码页、PowerShell 读入编码。命令：

```powershell
[Console]::OutputEncoding            # PowerShell 用什么解码子进程输出
$OutputEncoding                      # PowerShell 给子进程输入用的编码
chcp                                 # 当前控制台代码页
```

**根因**（用 `java -XshowSettings:properties -version` 实测，本机三个编码各不相同）：

```
file.encoding   = UTF-8     # 文件读写，JDK 18 起默认 UTF-8（JEP 400）
native.encoding = GBK       # 操作系统的本地编码
stdout.encoding = GBK       # 控制台输出 —— 中文字节就是按这个编出去的
```

JDK 19 起 `stdout.encoding` 默认**跟随控制台代码页**（中文 Windows 是 GBK/936），而不是跟着已经改成 UTF-8 的 `file.encoding`。所以 JVM 按 GBK 写出中文字节，PowerShell 却按 UTF-8 解码——每个汉字裂成两个乱码符。**只设 `$env:JAVA_TOOL_OPTIONS` 不够，还得设 `[Console]::OutputEncoding`；反过来也一样。**

**修法**（两条都要，缺一不可）：

```powershell
$env:JAVA_TOOL_OPTIONS='-Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
```

治本方案是把这三行写进 PowerShell 的 `$PROFILE`，而不是每开一个窗口设一次。

### 坑 2：`java -jar` 报「无法加载主类 .encoding=UTF-8」

**现象**：设了 `JAVA_TOOL_OPTIONS` 之后跑 jar：

```
错误: 找不到或无法加载主类 .encoding=UTF-8
原因: java.lang.ClassNotFoundException: /encoding=UTF-8
```

**定位**：问题不在 jar，在**环境变量被拆开**。`JAVA_TOOL_OPTIONS` 是给 JVM 的"预置参数"，JVM 会按空格切分它；某些 shell/启动方式下引号被提前吃掉，于是 `-Dstdout` 和 `.encoding=UTF-8` 变成两个参数，JVM 把后半截当成了主类名。

**根因**：`JAVA_TOOL_OPTIONS` 的解析发生在 shell 之外，它拿到的是一整串字符串，**空格就是分隔符**，引号保护不了它。

**修法**：二选一——

- 只给 `mvn`（fork 出来的 JVM 会继承）用环境变量，跑 `java -jar` 时**显式传参**：`java -Dstdout.encoding=UTF-8 -jar xxx.jar`
- 或者干脆不用 `JAVA_TOOL_OPTIONS`，在 `pom.xml` 的 `spring-boot-maven-plugin` 里配 `<jvmArguments>`，把编码固定在构建里。

### 坑 3：`JAVA_HOME` 还是 8，编译器报「需要 class, interface 或 enum」

**现象**：`mvn clean compile` 在 `record` 那一行报一堆错：

```
[ERROR] .../AppProperties.java:[24,8] 需要 class, interface 或 enum
```

（原文按 GBK 输出，在 UTF-8 终端里显示为乱码——就是坑 1 的另一个方向。）

**定位**：`mvn -v` 看它用的是哪个 JDK。Maven 认 `JAVA_HOME`，**不认 PATH 里的 `java`**。两者不一致时，`java -version` 显示 21，Maven 却用 8 编译。

**根因**：`record` 是 Java 16 才有的语法。用 8 的 javac 编译，`record` 就是个没见过的标识符，于是编译器把整段当成"期望 class/interface/enum"的错误。

**修法**：确保 `mvn -v` 里 `Java version` 与 `java -version` 一致。若想固定下来，在项目根放 `.mvn/jvm.config`，或在 IDEA 里把 Maven 的 Runner JDK 单独设成 21（IDEA 默认可能用内置 JDK）。

> 顺带一个发现：`mvn compile` 在 JDK 8 下**没报错**，因为 `target/classes` 已是最新，Maven 跳过了编译。所以"改了 JDK 但没报错"不等于"没问题"——`mvn **clean** compile` 才是可信的验证。

---

## 9. 自检与作业

**Q1：`pom.xml` 里一个版本号都不写，Maven 怎么知道该拉哪个版本？**

<details><summary>答案</summary>

`parent` 的父 POM 导入了 `spring-boot-dependencies` 这张 BOM 清单，Maven 在解析依赖时会去清单里查版本。清单里没有的依赖（比如 `jtokkit`、`langgraph4j`）仍然必须自己写版本——这正是 1.3b 要引入第二个 BOM 的原因。

</details>

**Q2：为什么 `Property:` 显示 `maxTokens`，而我在 yaml 里写的是 `max-tokens`？**

<details><summary>答案</summary>

报错里的 `Property` 是 **Java 字段路径**（`servicedesk.model.maxTokens`），由校验框架生成；yaml 键名是外部输入。两者靠"宽松绑定"对应，报错时不会互相翻译。排查时要能双向映射。

</details>

**Q3：`@Validated` 校验失败时，进程为什么直接退出，而不是继续跑？**

<details><summary>答案</summary>

配置属性 Bean 创建发生在容器启动期，校验失败会抛 `ConfigurationPropertiesBindException`，Spring Boot 的失败分析器把它转成 `APPLICATION FAILED TO START` 并终止启动。这是**故意**的行为：带着错配置跑起来，比启动失败危险得多。

</details>

**动手任务（做到这步算通过）**

给 `AppProperties` 加一个 `List<String> features`（默认空列表），并在 `application.yml` 里配上：

```yaml
servicedesk:
  features:
    - rag
    - approval
```

通过标准：`mvn -q test` 里新增一条断言 `assertThat(props.features()).containsExactly("rag", "approval")`，且全绿；同时 yaml 里把 `features` 整段删掉时，应用仍能启动（列表默认空，不是 null）。

**拓展挑战**

用 `application-dev.yml` + `spring.profiles.active=dev` 把 `provider` 从 `mock` 换成 `openai`，验证：不激活 profile 时仍是 `mock`，激活后变成 `openai`。想清楚一个问题——**profile 专属文件与主文件的键冲突时，谁赢？**（提示：后加载的 profile 文件覆盖主文件，但命令行永远最高。）

---

## 10. 本节小结与延伸

**三行回顾**

1. `spring-boot-starter-parent` 是版本清单的入口，不是"某个库"——它让 `<version>` 从 23 处收敛到 1 处，但不管依赖之间是否真兼容。
2. `record` + `@ConfigurationProperties` + `@Validated` = 启动期强类型绑定 + 立即校验，配错在启动第一秒就炸，而不是上线后。
3. 配置优先级：**命令行 > 环境变量 > application.yml > `.properties()` 默认值**。实验 C 就是被这条坑的。

**延伸阅读**

- Spring Boot 配置属性绑定（宽松绑定规则、构造器绑定）：<https://docs.spring.io/spring-boot/reference/features/external-config.html>
- Spring Boot 依赖版本管理（BOM 与 parent 的关系）：<https://docs.spring.io/spring-boot/maven-plugin/> 与 <https://docs.spring.io/spring-boot/reference/using/build-systems.html>
- Maven 生命周期官方说明：<https://maven.apache.org/guides/introduction/introduction-to-the-lifecycle.html>

**下一节预告**：1.2 会用这台骨架做第一个对照实验——**8 个平台线程跑 100 个"模型调用"，和 100 个虚拟线程跑同样的事，耗时差多少？** 答案不是"快 12 倍"，而是一个能解释 Agent 架构为什么必须并发的数字。

---

## 修订记录

- 2026-12-06 初稿（基于 JDK 21.0.8 / Maven 3.8.1 / Spring Boot 4.2.0 实测）
