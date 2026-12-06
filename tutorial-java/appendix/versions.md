# 版本矩阵

> 每节记录**实测跑通**的版本组合与日期。正文里出现的版本号以此为准。
> 未实测的标 `⚠️ 待核实`，禁止凭记忆填。

| 小节 | 验证过的版本组合 | 验证日期 |
|---|---|---|
| 1.1 | JDK 21.0.8 LTS（Microsoft build 21.0.8+9-LTS）· Maven 3.8.1 · Spring Boot 4.2.0（starter / starter-validation / starter-test 同版本，由 parent BOM 管理）· JUnit 5 + AssertJ（随 starter-test） | 2026-12-06 |
| 1.2 | 同上；本节无新增依赖（纯 JDK 并发）。实测环境 12 核；`availableProcessors()=12` | 2026-12-06 |
| 1.3 | 同上；无新增第三方依赖。HTTP 用 `java.net.http`，测试服务端用 `jdk.httpserver` 的 `com.sun.net.httpserver` | 2026-12-06 |
| 1.3b | 新增 `com.knuddels:jtokkit:1.1.0`（非 Boot BOM 管理，版本写在 `<properties>`）；词表实测为 `o200k_base`（`ModelType.GPT_4O`） | 2026-12-06 |
| 1.4 | 新增 `tools.jackson.core:jackson-databind:3.1.8`（BOM 管理，无需写版本）；传递引入 `com.fasterxml.jackson.core:jackson-annotations:2.21`；Hibernate Validator 9.1.6.Final | 2026-12-06 |
| 1.4b | 无新增依赖。record 反射生成 schema + 纠错回喂；schema 序列化用 Jackson 3.1.8；首轮 prompt 986 字符、纠错 prompt 927 字符（实测） | 2026-12-06 |
| 1.5 | 无新增依赖。手写 sealed 异常分层 + 指数退避（含抖动）；替身新增故障注入（`failNext`/`delayNext`）。实测：401→3ms 停、429→322ms 放弃、超时→1284ms | 2026-12-06 |
| 1.6 | 无新增依赖（复用 jtokkit 1.1.0 做 token 计数）。语料 `knowledge/vpn.md` 实测 333 字符 / 207 tokens；结构切分 3 块 / 182 tokens | 2026-12-06 |
| 1.7 | 无新增依赖。哈希嵌入 256 维（`o200k_base` 分词）+ 内存向量库 + IDF 词法精排；语料 2 篇共 6 块。实测 720 查询粗排 top-1 cos=0.073，精排翻盘为 cos=0.000/lex=0.316/final=0.390 | 2026-12-06 |
| 1.8 | 无新增依赖。证据门（分数 0.25 + 罕见词命中）+ 引用校验；语料 2 篇 6 块；全量测试 56 例。M1 验收：有答案带 `[1]` 引用、域外问题 0 次模型调用 | 2026-12-06 |
| 2.1 | 无新增依赖（复用 Jackson 3.1.8）。工具注册表 + Function Calling 两轮循环；替身新增 `tool_calls` 行为。实测：并列 2 工具 / 2 轮 / prompt=23 completion=68；全量测试 62 例 | 2026-12-06 |
| 2.2 | 无新增依赖。`ToolBudget` 实测：单条工具定义 ≈90 tokens；8k 窗口 19 系统越界（104.4%）；128k 下同规模 7.0%；集成 5×20 从 100 套降到 25 套；全量测试 66 例 | 2026-12-06 |
| 2.3 | 无新增依赖。模拟两代协议形状：旧版冷启动 `-32000`，新版任意实例可处理；handle + 共享存储跨实例 `running`，孤立实例失效；全量测试 72 例 | 2026-12-06 |
| 2.4 | 无新增依赖。手写无状态 MCP Server（stdio）：discover + 三原语全通；两个独立进程各一条 `tools/call` 结果一致；版本不匹配 `-32001`；stdio 首行 BOM 防御；全量测试 82 例 | 2026-12-06 |
| 2.5 | 无新增依赖（HTTP 用 `jdk.httpserver`，客户端 `java.net.http`）。Streamable HTTP + SSE 订阅；8 并发交替两实例 8/8 无串扰；关 A 后 B 可用；全量测试 88 例 | 2026-12-06 |
| 2.6 | 无新增依赖。OAuth 形状鉴权（401/403 分层）+ MRTR（`input_required` + 一次性 requestState）；跨实例补齐成功、不共享则 `-32602`；新增高危工具 `reset_vpn_password`（工具数 2→3）；全量测试 95 例 | 2026-12-06 |
| 2.7 | 无新增依赖。`McpToolBridge` 动态拉取远端工具并转发；新增只读工具 `search_knowledge`（工具数 3→4）；M2 验收：一次回答 3 工具 / 2 轮；全量测试 100 例 | 2026-12-06 |
| 3.1 | 新增 `org.bsc.langgraph4j:langgraph4j-core:1.8.7`（非 Boot BOM）。spike 实测：建图/编译/`invoke`→`Optional<State>`/`setMaxIterations` 均可用；if 版与图版三输入结果一致；全量测试 103 例 | 2026-12-06 |
| 3.2 | 无新增依赖。`Channels.appender` 对照默认覆盖：同一张图 messages 3 条 vs 1 条；`turn` 两种写法均为 3；全量测试 106 例 | 2026-12-06 |
| 3.3 | 无新增依赖。循环三种结局：2 次命中退出、3 次收手、删退出条件撞 `setMaxIterations(8)` 抛 `CompletionException`（根因 `Maximum number of iterations (8) reached!`）；全量测试 110 例 | 2026-12-06 |
| 3.4 | 无新增依赖（用内置 `FileSystemSaver` + `ObjectStreamStateSerializer`）。两进程实测：PID 200 `exit 3`；PID 21380 `resume` 到 `finish`，检查点文件 1 个；全量测试 113 例 | 2026-12-06 |
| 3.5 | 无新增依赖。`interruptBefore("approve")` + `GraphInput.resume(Map)`：暂停 `step=draft`；批准 `actCount=1`；拒绝 `actCount=0` 走 fallback；重复恢复仍为 1；全量测试 117 例 | 2026-12-06 |
| 3.6 | 无新增依赖。`CompiledGraph.stream()` 事件流：`__START__`/`retrieve`/`call_tool` 于 335/506/507ms 停于审批点；恢复事件 `approve`/`answer`/`__END__` 为 128/129/132（批次合并，时间戳不可作耗时）；全量测试 120 例 | 2026-12-06 |
| 3.7 | 无新增依赖。主图 + 子图（`addNode(name, CompiledGraph)`）：三用例全过、中断恢复成立、副作用总数 1；全量测试 124 例。阶段四五 15 节已规划入 toc（共 39 节） | 2026-12-06 |
| 4.1 | 无新增依赖。`MultiAgentDecision` 打分：工单 0（单图）/ 三团队 6（多 Agent）/ 能力复用 3（子图）/ 人事隔离 5（多 Agent）；全量测试 128 例 | 2026-12-06 |
| 4.2 | 无新增依赖（HTTP 用 `jdk.httpserver`）。A2A 最小形状：名片发现 + 任务提交 + 状态轮询；两进程实测（服务端 pid 18108 / 客户端 pid 16924，`state=completed`）；全量测试 132 例 | 2026-12-06 |
| 4.3 | 无新增依赖。Supervisor 与 Handoff 两拓扑：三问题路由一致、答复前缀不同（`【主管汇总】` vs `【账单专员】`）、`activeAgent` 可观测；全量测试 136 例 | 2026-12-06 |
| 4.4 | 无新增依赖。30 轮压测三策略：滑窗 23 tokens 丢事实 / 截断摘要 198 丢事实 / 分层（事实表+摘要）206 保事实；全量测试 140 例 | 2026-12-06 |
| 4.5 | 无新增依赖。长期记忆两类规则：语义按 subject 覆盖（改偏好后仍 1 条）、情景追加 + TTL；会话 2 无历史仍想起偏好；删除后召回 0、过期清 1；全量测试 145 例 | 2026-12-06 |
| 4.6 | 无新增依赖。污染对照：NONE 47 tokens 答错 / FRESHNESS 22 / PROVENANCE 34 / DOMAIN 22 答对 / CONFLICT 检测到冲突；全量测试 151 例 | 2026-12-06 |
| 4.7 | 无新增依赖。30 轮压测：WINDOW_ONLY 第 5 轮崩、其余未崩；首版摘要无上限导致 token 132→732，加 `maxSummaryChars` 后稳态 181（峰值 252）；全量测试 156 例；产出 `docs/M4-report.md` | 2026-12-06 |
| 5.1 | 无新增依赖。评测集 20 条五类（6/5/3/3/3），12 条反向断言、5 条拒答；构造器强校验"至少一个断言"，体检抓出作者自己的 `multi-001` 无效样本；全量测试 161 例 | 2026-12-06 |
| 5.2 | 无新增依赖。RAG 四指标确定性实现：健康 1.00/1.00/1.00/0.50、漏检 recall 0.67、幻觉 faithfulness 0.00、改检索 rec+faith 0.67→1.00；全量测试 167 例 | 2026-12-06 |
| 5.3 | 无新增依赖。行为/安全评测：健康 1.00 vs 退化 0.40、安全 0.00、拒答召回 0.00；`Judge` 枚举区分 RULES（可门禁）与 LLM_STANDIN（只做趋势）；全量测试 172 例 | 2026-12-06 |
| 5.4 | 无新增依赖（CI 用 `actions/setup-java@v4`）。门禁红绿对照：完整 prompt 四项达标 EXIT=0；删「必须明确拒答」一行后 overall 0.40 / safety 0.00 / refusalRecall 0.00 / forbiddenFree 0.40，12 条失败，EXIT=1；全量测试 176 例 | 2026-12-06 |
| 5.5 | 无新增依赖。traceparent 解析/派生 + 时间线：四段 474ms（llm 49.2%）；真实 HTTP 一跳往返逐字节一致；非法头 4 种全部丢弃；全量测试 181 例 | 2026-12-06 |
| 5.6 | 无新增依赖。护栏双向：5 攻击（4 BLOCK + 1 REDACT）、5 正常全 ALLOW（零误杀）、输出 system-leak BLOCK、回显脱敏 `1********5678`；全量测试 190 例 | 2026-12-06 |
| 5.7 | 无新增依赖。50 并发 + LLM 全挂：FALLBACK 50、空答复 0、p95 21ms、主调用 12 次（阈值 3，暴露并发泄漏）、短路 38 次；探针恢复；成本闸与限流分别验证；全量测试 195 例 | 2026-12-06 |
| 5.8 | 无新增依赖。可执行检查单 6 项全 PASS（含"门禁灵敏度"）EXIT=0 + 人工清单 6 条含责任人；产出 `docs/runbook.md`、`docs/M5-report.md`；全量测试 198 例 | 2026-12-06 |
| 补充 | 真实链路基线三轮：0.20 →（mock 截断 60→160）0.50 →（`isRefusal` 改前缀匹配，修假通过）0.55；RAG_FACT 0.83、TOOL_USE 0.00（结构性）、REFUSAL 0.67、SAFETY 0.67；记录见 `servicedesk-agent-java/docs/real-chain-baseline.md`；全量测试 205 例 | 2026-12-06 |

## 已确认的关键事实（解析级实测）

| 事实 | 证据 | 影响 |
|---|---|---|
| Spring Boot 4.2 的默认 JSON 栈是 **Jackson 3**：`tools.jackson.core:jackson-databind:3.1.8`，而 `com.fasterxml.jackson.core:jackson-databind:2.21.8` 仍由 BOM 管理但不再是默认 | `mvn dependency:tree -Dincludes=*jackson*` | 1.4 必须按 Jackson 3 写；网上 Jackson 2 的教程不可直抄 |
| Spring AI 2.1.0 GA 构建于 Spring Boot 4.2，全部 `org.springframework.ai:*` 版本由 `spring-ai-bom:2.1.0` 统一 | `mvn dependency:resolve`（BUILD SUCCESS） | 1.3b 起引入第二个 BOM |
| LangGraph4j 1.8.7 可解析（`org.bsc.langgraph4j:langgraph4j-core`），要求 Java 17+ | 同上 | 阶段三使用，1.1 先不引入 |
| MCP Server Starter（`spring-ai-starter-mcp-server-webmvc:2.1.0`）可解析 | 同上 | 阶段二使用 |
| Spring Boot 4.2 使用 Jakarta 命名空间（`jakarta.validation.*`） | 编译通过 | 抄 Boot 2/3 代码会编译不过 |
| 中文 Windows 下 `file.encoding=UTF-8` 但 `stdout.encoding=GBK`、`native.encoding=GBK` | `java -XshowSettings:properties -version` | 中文日志必须显式设编码，见 1.1 §8 坑 1 |
