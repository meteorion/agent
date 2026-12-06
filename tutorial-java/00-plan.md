# Java 版教程规划书（全量交付）

> 状态：**39/39 节全部 done**（M1 10 + M2 7 + M3 7 + M4 7 + M5 8，198 个测试全绿）· 规划基线 v2 · 2026-12-06
> 对象：现有 Python 版《2026 AI Agent 零基础到生产级开发实战教程》（39 节，已完成）
> 交付：`tutorial-java/`（教程） + `servicedesk-agent-java/`（学习项目）
> 范围：**五个里程碑全量**——原"M1 试点"规划在试点验收后（56 测试 → 198 测试）扩展为 M1–M5，章节与 Python 版 39 节一一对应

---

## 0. 结论先行

| 维度 | 决定 | 依据 |
|---|---|---|
| 语言基线 | **JDK 21.0.8 LTS** | 本机已装（`C:\Users\meteor\.jdks\ms-21.0.8`）；21 是当前 LTS，虚拟线程正式可用 |
| 构建 | **Maven 3.8.1 + `spring-boot-starter-parent`** | 本机已装；BOM 统一管版本，等价于 Python 的 `uv.lock` |
| 应用框架 | **Spring Boot 4.2.0** | Spring AI 2.1 构建于 Boot 4.2 |
| LLM 抽象 | **Spring AI 2.1.0**（BOM） | 官方支持 MCP 2026-07-28 无状态；ChatClient / Tool Calling / VectorStore 一套齐 |
| 编排（阶段三） | **LangGraph4j 1.8.7** | 提供 checkpoint / time-travel / HITL / 子图，与 Python 版 LangGraph 叙述同构 |
| 结构化输出 | **Jackson 2.x + Jakarta Bean Validation** | 替代 pydantic v2；Jackson 默认宽松，必须显式收紧（这本身就是 1.4 的教学点） |
| 韧性 | **Resilience4j** | 替代 tenacity；重试/熔断/限流/超时同库 |
| Token 计数 | **jtokkit**（`cl100k_base`） | 替代 tiktoken；纯 Java、离线 |
| 向量库 | **Spring AI `SimpleVectorStore`**（试点）→ Qdrant（扩展） | 内存实现零依赖，等价于 Python 版的 `:memory:` |
| 测试 | **JUnit 5 + AssertJ + Awaitility** | 替代 pytest；Awaitility 专治异步断言 |
| 观测 | **Micrometer + OpenTelemetry** | W3C `traceparent` 原生，比 Python 版手写 propagator 更省事 |

**版本组合已实测**（2026-12-06，`mvn dependency:resolve` → `BUILD SUCCESS`，1m22s）：Spring Boot 4.2.0 / Spring AI 全栈 2.1.0 / LangGraph4j 1.8.7 / MCP Server Starter（webmvc）2.1.0。记录见 `appendix/versions.md`。

**课时修正**：阶段一在 Python 版是 **10 节**（1.1–1.8，含加餐节 1.3b、1.4b），不是提问时说的 9 节。本规划按 10 节交付，其中 1.3b / 1.4b 标为「加餐」，可跳过走 8 节核心路线。合计 805 分钟（13.4 小时），与原版逐节一致。

---

## 1. 读者模型

与 Python 版同一个假设，只换语法底座：

- **会 Java 语法**（变量、方法、if/for、类与接口、泛型能看懂），**没写过工程化项目**：不清楚 Maven 的 `pom.xml` 为什么这么长、`src/main/java` 为什么这么深、依赖冲突怎么冒出来的。
- **没听过** CompletableFuture、虚拟线程、SSE、embedding、向量检索、状态机、CI/CD 这些词。
- 能看懂报错的中文部分，但不会定位；习惯复制粘贴。
- 有时间（每周 10 小时以上），没耐心看空话。

由此翻译成 Java 侧的五条硬约束：

1. 新概念先讲"没有它会出什么错"，再讲怎么用。
2. 不假设读者知道 Maven 生命周期、Spring 容器、线程池——用到前必须讲清。
3. 每条命令给"预期输出"，读者能自证对错。
4. 命令假设空白终端从零执行；Windows PowerShell 与 bash 都给。
5. **不翻译 Python 语法，重写 Java 习惯**：`async/await` → 虚拟线程 + `CompletableFuture`；`pydantic` → `record` + Jackson + Validation；`uv` → Maven 生命周期。

---

## 2. 为什么是这套栈（每个选型回答三问）

### 2.1 Spring Boot 4.2 + Spring AI 2.1

| 问题 | 回答 |
|---|---|
| 为什么是它 | Java 侧唯一同时具备「官方 MCP 2026-07-28 starter + ChatClient + Tool Calling + VectorStore + 结构化输出转换器」的一条线；企业落地时读者大概率就在这个栈上；Spring Boot 4.2 是 2026 年 11 月后的当前线 |
| 不用它会怎样 | 用 LangChain4j 也能写完，但 MCP 传输层与可观测要自己接（Spring AI 2.0+ 才把 WebFlux/WebMVC 传输收进 `org.springframework.ai` 组）；读者学完换到公司 Spring 工程要重新适配 |
| 什么时候会崩 | ① Spring Boot 4.x 的 Jakarta 命名空间与老教程不兼容，读者若照抄 Boot 2/3 的代码会全红；② Spring AI 2.1 与 1.x 的 ChatClient/`ChatMemory` 接口有破坏性变更（`ChatMemory` 已标废弃），跨版本抄代码必踩；③ 版本必须用 BOM 收敛，混写单版本号会出现 `NoSuchMethodError` |

### 2.2 为什么阶段三选 LangGraph4j 而不是自研状态机

| 问题 | 回答 |
|---|---|
| 为什么是它 | 它是 Python LangGraph 的 Java 移植（`StateGraph`、reducer、checkpoint、`interrupt`、子图），教程第 3 章讲的每个概念都能落到同名 API 上，读者从 Python 版迁移零认知负担；1.8.7 要求 Java 17+，与 21 兼容 |
| 不用它会怎样 | 自研状态机教学更透明，但 checkpoint 反序列化、HITL 恢复语义、子图嵌套这些坑要自己造一遍；读者学到的是"我们的状态机"而不是"业界那套" |
| 什么时候会崩 | ① 它是**社区项目**，不是 LangChain 官方，API 可能落后 Python 版一到两个小版本；② 与 Spring AI 的集成是第三方的（`langgraph4j-springai` 模块），版本对齐要自己盯；③ 教程里所有 LangGraph4j 用法必须逐节实测，禁止照抄 Python 版 API 名 |

> 阶段三才用到它。现在定下来是为了让 1.1 的 `pom.xml` 一次成型，避免后期返工。

### 2.3 结构化输出为什么不用现成库一把梭

| 问题 | 回答 |
|---|---|
| 为什么是它 | Jackson + Jakarta Validation 是 Java 世界的最大公约数，公司里到处是；而且 Jackson 默认**忽略未知字段、允许 null**——这个"默认太宽松"正是 1.4 的教学点（Python 的 pydantic 默认严格，直接翻译会丢掉这堂课） |
| 不用它会怎样 | 直接上 Spring AI 的 `BeanOutputConverter` 一行搞定，读者学不到"模型给了多余字段/少了必填字段时，你的代码为什么静默错了" |
| 什么时候会崩 | ① `FAIL_ON_UNKNOWN_PROPERTIES` 一旦打开，模型多吐一个字段就抛异常，必须配"纠错回喂"而不是崩；② `record` + Jackson 需要 `jackson-databind` 2.15+ 与 `ParameterNamesModule`，否则反序列化报 `cannot deserialize from Object value`；③ 校验注解要在 `@Valid` 链路上才生效，`ObjectMapper.readValue` 不会自动触发 |

### 2.4 异步为什么重写而不是翻译

Python 版 1.2 讲的是事件循环 + `asyncio.gather`。Java 没有 `async/await`，硬翻译会得到"用 `CompletableFuture` 写回调地狱"这种反面教材。Java 侧的正确主线是：

- **平台线程池**（`Executors.newFixedThreadPool(8)`）→ 100 个并发请求排队，总耗时 ≈ 13 轮
- **虚拟线程**（`Executors.newVirtualThreadPerTaskExecutor()`）→ 100 个并发几乎同时开始，总耗时 ≈ 1 轮

这正是"点餐叫号"类比能落地的地方，而且和 Python 版结论一致（并发 ≠ 更快，是"不阻塞"）。**这一节是 Java 版最大的差异化价值**，不是翻译。

---

## 3. Java 生态缺口（诚实清单）

写规划时撞到的、必须提前告诉读者的事：

| 缺口 | 影响 | 试点内是否涉及 | 对策 |
|---|---|---|---|
| **没有 RAGAS / DeepEval 的 Java 等价物** | 阶段五的"RAG 四指标 + 行为安全 + CI 门禁"无法照搬 | 否（阶段五） | 阶段五改为：自研确定性判分器 + LangChain4j 评测模块 + 必要时跨语言调用 Python 判分服务；规划里先标，别等到写 5.2 才发现 |
| 没有 LangGraph 官方 Java 版 | 阶段三依赖社区库 | 否（阶段三） | 已在 2.2 写明；章节内所有 API 实测后再写 |
| 没有 `uv` 那种"一条命令锁全图" | 依赖冲突排查比 Python 版啰嗦 | 是（1.1） | 全部版本交给 `spring-boot-starter-parent` + `spring-ai-bom`；1.1 专门讲"为什么 pom 里几乎不写版本号" |
| 没有 tiktoken 官方 Java 绑定 | token 计数靠第三方近似 | 是（1.3b） | jtokkit 的 `cl100k_base` 与 OpenAI 分词器同源，误差在可接受范围；1.3b 必须实测对比并写出误差 |
| 虚拟线程 ≠ async/await | 心智模型不同，取消语义也不同 | 是（1.2） | 1.2 用"取消后任务真的停了吗"做实验，而不是照搬 Python 的 `Task.cancel()` 结论 |

---

## 4. 与 Python 版 39 节的映射（阶段级）

| Python 阶段 | Java 映射 | 直译 / 重写 / 缺 |
|---|---|---|
| 一 基建（1.1–1.8） | 同编号同主题 | **重写**：异步模型（虚拟线程）、结构化输出（Jackson）、token 计数（jtokkit）；其余可直译 |
| 二 协议（2.1–2.7） | Spring AI MCP Starter + MCP Java SDK 2.2.0 | **重写**：Python 版手写 JSON-RPC，Java 侧用官方 SDK；`server/discover` 与 `subscriptions/listen` 仍要讲透传输层 |
| 三 编排（3.1–3.7） | LangGraph4j 1.8.7 | **重写**：API 名不同（`StateGraph`/`CompiledGraph`/checkpoint saver 实现类），checkpoint 持久化选型要重做（无 `AsyncSqliteSaver`） |
| 四 多 Agent（4.1–4.7） | A2A 用 A2A4j；Supervisor/Handoff 用 LangGraph4j 子图 | **部分缺**：双层记忆无现成等价物，需自研 + Spring AI `ChatMemory`（已废弃）替代方案待定 |
| 五 上线（5.1–5.8） | Resilience4j / Micrometer / OTel 可直译；评测体系**缺** | **重写**：评测章节全部自研；护栏可直译 |

---

## 5. M1 试点大纲（10 节）

| 编号 | 标题 | 知识点 | 产出物 | 前置 | 难度 | 时长 | 里程碑 | 验收（你能……即算通过） |
|---|---|---|---|---|---|---|---|---|
| 1.1 | 从空目录搭出能跑的 Spring Boot 工程 | Maven 生命周期；`pom.xml` 为什么几乎不写版本号；`@ConfigurationProperties`；jar 打包 | `pom.xml`、`ServicedeskApplication.java`、`AppProperties.java`、`application.yml` | — | ★ | 45 | M1 | 删掉 `target/` 后一条 `mvn spring-boot:run` 能重建并打印配置 |
| 1.2 | 用「点餐叫号」理解并发：Agent 为什么必须用虚拟线程 | 平台线程池 vs 虚拟线程；`CompletableFuture`；超时与取消；为什么"并发≠更快" | `concurrency/AsyncDemo.java` + 测试 | 1.1 | ★★ | 75 | M1 | 能解释 8 线程池跑 100 个请求的真实耗时构成，并演示取消后任务确实停了 |
| 1.3 | 不借 SDK，用 `HttpClient` 亲手发一次 LLM 请求 | HTTP+JSON 本质；SSE 流式；手写 mock server；单次调用成本 | `llm/RawLlmClient.java`、`devtools/MockLlmServer.java` | 1.2 | ★★★ | 90 | M1 | 能贴出流式输出，并算出单次调用真实费用 |
| 1.3b | 采样参数、token 计数与「被截断的输出」（加餐） | temperature/seed/max_tokens/stop；jtokkit 计数；截断识别 | `llm/Tokens.java` | 1.3 | ★★★ | 75 | M1 | 能用真实分词器校准成本，并说清四个参数各自解决什么 |
| 1.4 | 用 Jackson + Validation 把一段文字变成结构化数据 | `record` 反序列化；未知字段策略；`@Valid` 链路；可读纠错 | `models/Ticket.java` | 1.3 | ★★ | 75 | M1 | 喂多余字段/缺字段的 JSON，给出可读纠错而非崩溃 |
| 1.4b | prompt 契约：让模型「必须」按这个形状输出（加餐） | JSON Schema 生成；strict 模式；纠错回喂 | `llm/PromptContract.java` | 1.4 | ★★★ | 90 | M1 | 同一份 `record` 能生成 schema、拦住越界字段、把纠错提示回喂 |
| 1.5 | 给 LLM 客户端装上超时、重试与异常分层 | sealed 异常体系；可重试 vs 不可重试；指数退避+抖动；Resilience4j | `llm/ResilientLlmClient.java` | 1.3 | ★★★ | 90 | M1 | 断网与错 key 两种情形分别看到"重试 3 次后报可读错误"和"立即失败" |
| 1.6 | 基础 RAG（一）：把文档切成检索友好的块 | 按 token 而不是字符切；重叠窗口；句子边界误切 | `rag/Splitter.java` | 1.4 | ★★ | 75 | M1 | 能指出某个 chunk 为什么会导致后续答非所问 |
| 1.7 | 基础 RAG（二）：embedding、向量库与检索 | 确定性哈希嵌入；余弦相似度；top-k；rerank 前后差异 | `rag/HashEmbeddingModel.java`、`rag/Retriever.java` | 1.6 | ★★★ | 100 | M1 | 能演示"无 rerank vs 有 rerank"的 top-3 差异 |
| 1.8 | 基础 RAG（三）：拼 prompt、给引用、压幻觉（M1 验收） | 引用格式；"查不到"策略；证据门；端到端 CLI | `rag/AnswerService.java`、`cli/AskCommand.java` | 1.7 | ★★★ | 90 | M1 | 问知识库里没有的问题，它明确说"查不到"而不是编 |

**两条路线**：

- **路线 A「8 节核心」**：1.1 → 1.2 → 1.3 → 1.4 → 1.5 → 1.6 → 1.7 → 1.8（跳过两个加餐节），670 分钟（11.2 小时）。
- **路线 B「10 节完整」**：全量，805 分钟（13.4 小时）。

两条路线都能达到 M1 验收；加餐节补的是 token 成本与 prompt 契约这两块"上线后才会疼"的知识。

---

## 6. 学习项目结构（`servicedesk-agent-java/`）

```
servicedesk-agent-java/
├── pom.xml                          # 唯一真相：父 POM（BOM 收敛；Spring AI BOM 到 1.3b 才引入）
├── .env.example                     # 绝不放真实 key
├── README.md
├── src/main/java/com/example/servicedesk/
│   ├── ServicedeskApplication.java  # 1.1 启动类
│   ├── config/AppProperties.java    # 1.1 配置绑定
│   ├── concurrency/AsyncDemo.java   # 1.2 并发对照实验
│   ├── llm/
│   │   ├── RawLlmClient.java        # 1.3 裸 HTTP + SSE
│   │   ├── Tokens.java              # 1.3b jtokkit 计数
│   │   ├── PromptContract.java      # 1.4b schema + 纠错回喂
│   │   ├── ResilientLlmClient.java  # 1.5 韧性
│   │   └── LlmException.java        # 1.5 sealed 异常体系
│   ├── models/Ticket.java           # 1.4 结构化输出
│   ├── rag/
│   │   ├── Splitter.java            # 1.6 切分
│   │   ├── HashEmbeddingModel.java  # 1.7 离线确定性嵌入
│   │   ├── Retriever.java           # 1.7 检索 + rerank
│   │   └── AnswerService.java       # 1.8 拼 prompt + 引用 + 证据门
│   ├── devtools/MockLlmServer.java  # 全程零 API key 的替身
│   └── cli/AskCommand.java          # 1.8 命令行入口
├── src/main/resources/
│   ├── application.yml
│   └── knowledge/*.md               # 知识库语料
├── src/test/java/...                # 每节至少 1 个失败用例
└── docs/                            # M1-report.md 等
```

**不变式**（后续章节只增不改）：

- 包名 `com.example.servicedesk`，模块不拆（单模块多包，等价于 Python 版的 `src/servicedesk/`）。
- 所有外部依赖版本只出现在 `pom.xml` 的 BOM / `properties` 里，正文代码不写版本。
- `devtools/MockLlmServer` 必须能覆盖全部外部调用，保证零成本运行。

---

## 7. 零成本验证策略

Python 版靠"mock LLM server + 哈希嵌入 + 内存 Qdrant"做到零 key。Java 版照抄这个原则，但替身改用 Java 写，避免教程依赖 Python：

| 外部依赖 | 替身 | 位置 |
|---|---|---|
| LLM Chat API | `MockLlmServer`（`com.sun.net.httpserver`，支持 SSE 流式） | `devtools/` |
| Embedding API | `HashEmbeddingModel`（确定性哈希，维度 256） | `rag/` |
| 向量库 | Spring AI `SimpleVectorStore`（内存） | 依赖库 |
| 工单系统 | 内存 `TicketRepository` | `models/` |

**验收命令恒为两条**：

```powershell
mvn -q test
mvn -q spring-boot:run -Dspring-boot.run.arguments=--demo=all
```

---

## 8. 里程碑 M1 验收

**完成标志**：对着 `knowledge/` 里的语料提问，能给出带 `[1]` 引用的回答；问语料里没有的问题，明确回答"知识库中未找到依据"，不给编号引用。

**验收命令**：

```powershell
mvn -q spring-boot:run -Dspring-boot.run.arguments="--ask=如何重置VPN密码"
mvn -q spring-boot:run -Dspring-boot.run.arguments="--ask=公司年会在哪办"
```

第一条有引用，第二条必须说查不到。两条都过 → M1 达成。

---

## 9. 生成顺序与节奏

沿用 Python 版的交付契约（`references/doc-contract.md`），一个字都不放宽：

1. **一节一次**，不批量生成。
2. **先代码后文档**：代码先落盘 `servicedesk-agent-java/` 并真跑，再把真实输出粘回章节。
3. **状态机诚实**：只写正文 = `drafted`；跑通并粘回输出 = `verified`；过 16 项自检 = `done`。
4. **最后写 `progress.json`**，它是提交点。
5. 覆盖不新建（禁止 `-v2.md`）。

本轮之后的节奏：1.1 → 1.2 → … → 1.8，每轮一节。

---

## 10. 风险与对策

| 风险 | 概率 | 影响 | 对策 |
|---|---|---|---|
| Spring AI 2.1 的 API 与我记忆中的 1.x 不同 | 高 | 代码跑不通 | 每节先写最小样例跑通再写正文；禁用未实测的 API 名 |
| LangGraph4j 与 Spring AI 集成模块版本错位 | 中（阶段三） | 3.x 全章返工 | 试点不碰阶段三；扩章前先做一个 30 行 spike |
| Maven 3.8.1 对 Boot 4.2 的插件支持有边界 | 低 | 构建警告 | 已实测 `dependency:resolve` 通过；1.1 补跑 `package` 验证 |
| jtokkit 分词结果与 OpenAI 官方有偏差 | 中 | 1.3b 成本算错 | 1.3b 实测"同一段文本 vs 已知 token 数"的偏差并写进正文 |
| 读者环境是 Boot 3.x 老工程 | 中 | 照抄报错 | 1.1 明确"本教程是 Boot 4.2 + Jakarta，Boot 2/3 代码不兼容"，并给迁移提示 |
| 试点 10 节写不完就跑偏成"翻译项目" | 中 | 失去差异化价值 | 1.2 / 1.4 必须按 Java 原生写法重写，禁止逐句翻译 Python 版 |

---

## 11. 不做的事（全量交付后仍未做）

- **真实 LLM 接入**：全程零 key，LLM 由 `MockLlmServer` / 确定性替身承担；"模型答得好不好"未测（见 5.8 §9）。
- **Docker / Kubernetes**：部署产物只到 `mvn package` + runbook。
- **Gradle 版本**（本机无 Gradle，且 Maven 已够）。
- **前端 / Web UI**（命令行 + 测试即验收）。
- **中文注释满天飞的教学风格**（注释只解释"为什么"，不复述代码）。

---

## 12. 交付结果（对照原 M1 试点规划）

| 项 | 试点规划（v1） | 实际交付（v2） |
|---|---|---|
| 章节 | 10 节（M1） | **39 节**（M1 10 + M2 7 + M3 7 + M4 7 + M5 8） |
| 测试 | 56 | **198** |
| 里程碑验收 | M1 两条（引用 / 拒答） | M1 2 条 + M2 一次回答 3 工具 + M3 三用例含审批 + M4 30 轮压测崩点 + M5 删 prompt 变红 |
| 跨进程验证 | 无 | MCP 两进程逐字节一致、A2A 两进程委派、杀进程续跑（PID 200→21380） |
| 评测 | 无 | 20 条评测集 + RAG 四指标 + 行为指标 + CI 门禁（红绿各一次） |
| 运维 | 无 | runbook（15 分钟回滚）+ M5 报告（含四条已知缺陷） |

**已知限制汇总**：LLM 全程替身；评测集仅 20 条；护栏正则可被绕过；熔断器并发泄漏（阈值 3 实测 12）；A2A/MCP 为最小形状实现。全部逐条写在对应章节的 §8/§10 与 `docs/M5-report.md`。

---

## 12. 本轮之后要回答的三个问题

试点交付后，决定是否扩章前先回答：

1. **虚拟线程这一节，读者真能在 75 分钟内跑通并发对照实验吗？**（实测耗时可能超）
2. **Spring AI 2.1 的 `ChatClient` 抽象，会不会把 1.3"不借 SDK"的教学价值吃掉？**（1.3 用手写 HTTP，1.5 才引入框架——但要确认读者不觉得割裂）
3. **没有 RAGAS/DeepEval，阶段五还值不值得做 Java 版？**（若第 5 章只能自研判分器，它的生产参考价值会打折）

---

## 修订记录

| 日期 | 变更 |
|---|---|
| 2026-12-06 | 初版：技术栈实测锁定、10 节大纲、缺口清单、风险表 |
