# 2026 AI Agent 实战教程 · Java 版（M1 试点）

> 人读入口就是本文件；机器读入口是 `.state/progress.json`。
> 标记区内的进度表由脚本同步，**不要手改**，手改会在下次 `set` 时被覆盖。
> 技术选型与范围说明见 [00-plan.md](00-plan.md)；Python 版见 [../tutorial/00-index.md](../tutorial/00-index.md)。

## 怎么续跑

```bash
python .dsh/skills/agent-tutorial-java/scripts/tutorial.py status      # 看进度与下一节
python .dsh/skills/agent-tutorial-java/scripts/tutorial.py start 1.3   # 摘出某节任务卡
python .dsh/skills/agent-tutorial-java/scripts/tutorial.py set 1.3 done
```

## 进度

<!-- PROGRESS:START -->
| 编号 | 小节 | 状态 | 难度 | 时长 | 里程碑 | 文件 |
|---|---|---|---|---|---|---|
| 1.1 | 从空目录搭出能跑的 Spring Boot 工程 | ● done | ★☆☆☆☆ | 45min | M1 | [01-01-project-skeleton.md](01-foundation/01-01-project-skeleton.md) |
| 1.2 | 用「点餐叫号」理解并发：Agent 为什么必须用虚拟线程 | ● done | ★★☆☆☆ | 75min | M1 | [01-02-virtual-threads-async.md](01-foundation/01-02-virtual-threads-async.md) |
| 1.3 | 不借 SDK，用 HttpClient 亲手发一次 LLM 请求 | ● done | ★★★☆☆ | 90min | M1 | [01-03-raw-http-llm-request.md](01-foundation/01-03-raw-http-llm-request.md) |
| 1.3b | 采样参数、token 计数与「被截断的输出」 | ● done | ★★★☆☆ | 75min | M1 | [01-03b-sampling-tokens.md](01-foundation/01-03b-sampling-tokens.md) |
| 1.4 | 用 Jackson + Validation 把一段文字变成结构化数据 | ● done | ★★☆☆☆ | 75min | M1 | [01-04-jackson-structured-output.md](01-foundation/01-04-jackson-structured-output.md) |
| 1.4b | prompt 契约：让模型「必须」按这个形状输出 | ● done | ★★★☆☆ | 90min | M1 | [01-04b-prompt-contract-json-schema.md](01-foundation/01-04b-prompt-contract-json-schema.md) |
| 1.5 | 给 LLM 客户端装上超时、重试与异常分层 | ● done | ★★★☆☆ | 90min | M1 | [01-05-resilient-client.md](01-foundation/01-05-resilient-client.md) |
| 1.6 | 基础 RAG（一）：把文档切成检索友好的块 | ● done | ★★☆☆☆ | 75min | M1 | [01-06-rag-splitting.md](01-foundation/01-06-rag-splitting.md) |
| 1.7 | 基础 RAG（二）：embedding、向量库与检索 | ● done | ★★★☆☆ | 100min | M1 | [01-07-rag-embedding-retrieval.md](01-foundation/01-07-rag-embedding-retrieval.md) |
| 1.8 | 基础 RAG（三）：拼 prompt、给引用、压幻觉（M1 验收） | ● done | ★★★☆☆ | 90min | M1 | [01-08-rag-prompt-citations.md](01-foundation/01-08-rag-prompt-citations.md) |
| 2.1 | 用 Function Calling 让模型自己选工具 | ● done | ★★★☆☆ | 90min | M2 | [02-01-function-calling.md](02-protocol/02-01-function-calling.md) |
| 2.2 | 为什么需要 MCP：从 N×M 集成地狱到统一协议 | ● done | ★☆☆☆☆ | 45min | M2 | [02-02-why-mcp.md](02-protocol/02-02-why-mcp.md) |
| 2.3 | 2026-07-28 无状态改造：握手与 Session 去了哪 | ● done | ★★★★☆ | 90min | M2 | [02-03-mcp-stateless-migration.md](02-protocol/02-03-mcp-stateless-migration.md) |
| 2.4 | 用 server/discover + 三原语写第一个无状态 MCP Server | ● done | ★★★★☆ | 120min | M2 | [02-04-mcp-server-discover.md](02-protocol/02-04-mcp-server-discover.md) |
| 2.5 | Streamable HTTP 与 subscriptions/listen：把 Server 搬上 HTTP | ● done | ★★★★★ | 120min | M2 | [02-05-mcp-streamable-http.md](02-protocol/02-05-mcp-streamable-http.md) |
| 2.6 | 用 MRTR + OAuth 2.0 处理「缺信息」与「缺权限」 | ● done | ★★★★☆ | 100min | M2 | [02-06-mcp-mrtr-oauth.md](02-protocol/02-06-mcp-mrtr-oauth.md) |
| 2.7 | 用适配器把 MCP 工具接回 Agent（M2 验收） | ● done | ★★★★☆ | 100min | M2 | [02-07-mcp-adapters-bridge.md](02-protocol/02-07-mcp-adapters-bridge.md) |
| 3.1 | 从「一长串 if」到状态图：为什么需要状态机编排 | ● done | ★★☆☆☆ | 75min | M3 | [03-01-from-if-to-graph.md](03-graph/03-01-from-if-to-graph.md) |
| 3.2 | 设计 State：什么才是「真状态」 | ● done | ★★★☆☆ | 90min | M3 | [03-02-graph-state-design.md](03-graph/03-02-graph-state-design.md) |
| 3.3 | 条件边与循环：让图会「回头看」 | ● done | ★★★☆☆ | 90min | M3 | [03-03-conditional-edges-loops.md](03-graph/03-03-conditional-edges-loops.md) |
| 3.4 | 用 Checkpointer 实现「杀进程后断点续跑」 | ● done | ★★★★☆ | 100min | M3 | [03-04-checkpointer-resume.md](03-graph/03-04-checkpointer-resume.md) |
| 3.5 | 用 interrupt 做人工审批门禁 | ● done | ★★★★☆ | 100min | M3 | [03-05-human-approval-interrupt.md](03-graph/03-05-human-approval-interrupt.md) |
| 3.6 | 流式输出与可观测：把「图在干嘛」讲给用户 | ● done | ★★★☆☆ | 80min | M3 | [03-06-streaming-tracing.md](03-graph/03-06-streaming-tracing.md) |
| 3.7 | 子图拆分与 M3 端到端验收 | ● done | ★★★★☆ | 110min | M3 | [03-07-subgraph-main-graph.md](03-graph/03-07-subgraph-main-graph.md) |
| 4.1 | 先别急着多 Agent：什么时候单图就够 | ● done | ★★☆☆☆ | 60min | M4 | [04-01-multi-agent-decision.md](04-multi-agent/04-01-multi-agent-decision.md) |
| 4.2 | 用 A2A 协议做跨 Agent 协作 | ● done | ★★★★☆ | 110min | M4 | [04-02-a2a-protocol.md](04-multi-agent/04-02-a2a-protocol.md) |
| 4.3 | Supervisor 与 Handoff：两种多 Agent 拓扑 | ● done | ★★★★☆ | 100min | M4 | [04-03-supervisor-handoff.md](04-multi-agent/04-03-supervisor-handoff.md) |
| 4.4 | 双层记忆（一）：短期会话与压缩 | ● done | ★★★☆☆ | 90min | M4 | [04-04-short-term-memory.md](04-multi-agent/04-04-short-term-memory.md) |
| 4.5 | 双层记忆（二）：长期语义 + 情景记忆与遗忘 | ● done | ★★★★☆ | 110min | M4 | [04-05-long-term-memory.md](04-multi-agent/04-05-long-term-memory.md) |
| 4.6 | 上下文污染的根因与四种解法 | ● done | ★★★★☆ | 100min | M4 | [04-06-context-pollution.md](04-multi-agent/04-06-context-pollution.md) |
| 4.7 | 长对话压测与 M4 验收 | ● done | ★★★★☆ | 80min | M4 | [04-07-soak-test.md](04-multi-agent/04-07-soak-test.md) |
| 5.1 | 先建评测集：没有 golden set 就没有工程 | ● done | ★★★☆☆ | 90min | M5 | [05-01-eval-dataset.md](05-eval-ops/05-01-eval-dataset.md) |
| 5.2 | 自己实现 RAG 四指标（Java 没有 RAGAS） | ● done | ★★★★☆ | 100min | M5 | [05-02-rag-metrics.md](05-eval-ops/05-02-rag-metrics.md) |
| 5.3 | 行为指标与安全评测（自研 + 判分器替身） | ● done | ★★★★☆ | 110min | M5 | [05-03-behavior-eval.md](05-eval-ops/05-03-behavior-eval.md) |
| 5.4 | 把评估接进 CI：指标回退就让流水线变红 | ● done | ★★★★☆ | 100min | M5 | [05-04-eval-ci-gate.md](05-eval-ops/05-04-eval-ci-gate.md) |
| 5.5 | 用 W3C traceparent 串起全链路 | ● done | ★★★★☆ | 100min | M5 | [05-05-w3c-tracing.md](05-eval-ops/05-05-w3c-tracing.md) |
| 5.6 | 护栏：输入输出双向拦截 | ● done | ★★★★☆ | 100min | M5 | [05-06-guardrails.md](05-eval-ops/05-06-guardrails.md) |
| 5.7 | 熔断、降级、限流与成本闸 | ● done | ★★★★☆ | 110min | M5 | [05-07-circuit-breaker.md](05-eval-ops/05-07-circuit-breaker.md) |
| 5.8 | 上线检查单与 M5 验收 | ● done | ★★★☆☆ | 90min | M5 | [05-08-launch-checklist.md](05-eval-ops/05-08-launch-checklist.md) |
<!-- PROGRESS:END -->

## 状态含义

| 状态 | 含义 |
|---|---|
| ○ planned | 只有标题，没有正文 |
| ◐ drafted | 正文写完，但代码没跑通 / 验收没验过 |
| ◑ verified | 本机跑通，真实输出已粘回正文 |
| ● done | 通过 16 项自检门禁 |

## 阶段范围与能力矩阵

### M5 状态：**已完成（8/8）**

| 目标 | 证据 |
|---|---|
| 评测集 | 20 条五类（6/5/3/3/3），12 条反向断言、5 条必拒；体检拦住作者自己写的无效样本（5.1） |
| RAG 四指标 | 健康 1.00·1.00·1.00·0.50；漏检 recall 0.67；幻觉 faithfulness 0.00（5.2） |
| 行为评测 | 健康 1.00 vs 退化 0.40；安全 1.00→0.00；拒答召回 1.00→0.00（5.3） |
| CI 门禁 | 完整 prompt `EXIT=0`；删一句 prompt → 四项回退、12 条失败、`EXIT=1`（5.4） |
| 追踪 | 474ms 四段分解（llm 49.2%）；跨进程 echo 逐字节一致（5.5） |
| 护栏 | 5 攻击（4 BLOCK + 1 REDACT）；5 正常全 ALLOW（5.6） |
| 熔断降级 | 50 并发全挂：FALLBACK 50、空答复 0、主调用 12 次、短路 38 次（5.7） |
| 检查单 | 6/6 自动检查 PASS + 6 条人工项带责任人（5.8） |
| 测试 | **198 个用例全绿**，零 API key |

**已知限制**：全程确定性替身（未接真模型）；评测集仅 20 条；护栏是正则、可被归一化绕过；熔断器在 50 并发下放行 12 次（阈值 3）。详见 `servicedesk-agent-java/docs/M5-report.md`。

### M4 状态：**已完成（7/7）**

| 目标 | 证据 |
|---|---|
| 多 Agent 决策 | 四场景打分 0/6/3/5（单图/多 Agent/子图/多 Agent）（4.1） |
| A2A 跨进程 | 服务端 pid 18108、客户端 pid 16924，`state=completed`（4.2） |
| 两种拓扑 | 三问题路由一致，答复前缀 `【主管汇总】` vs `【账单专员】`（4.3） |
| 短期记忆 | 30 轮：滑窗 23 tokens 丢事实 / 摘要 198 丢 / 分层 206 保（4.4） |
| 长期记忆 | 会话 2 想起偏好；删除后召回 0；过期清 1（4.5） |
| 上下文污染 | NONE 47 答错 / PROVENANCE 34 答对 / CONFLICT 检测冲突（4.6） |
| 压测报告 | **第 5 轮崩（滑窗）**；分层后未崩；token 132→252→181（4.7） |
| 测试 | **156 个用例全绿**（M4 结束时） |

**已知限制**：压测用确定性阅读器；未叠加 4.3 拓扑；未做并发多用户；A2A 仅最小形状（无流式/推送/鉴权）。

### M3 状态：**已完成（7/7）**

| 目标 | 证据 |
|---|---|
| 状态图替代 if | 三输入与 if 版逐字一致；加分支"三处新增零处修改"（3.1） |
| 状态与合并规则 | 追加 3 条 vs 覆盖 1 条；`turn` 两种写法都是 3（3.2） |
| 循环可控 | 2 次命中退出；3 次收手；撞上限抛 `Maximum number of iterations (8)`（3.3） |
| 断点续跑 | 进程 200 `exit 3` → 进程 21380 `resume` 到 `finish`（3.4） |
| 人工审批 | 批准 `actCount=1`；拒绝 `0`；重复恢复仍 `1`（3.5） |
| 流式可观测 | 事件停于审批点；恢复 `approve → answer → __END__`（3.6） |
| 端到端 M3 | 三用例全过 + 中断恢复成立 + 副作用总数 1（3.7） |
| 测试 | **124 个用例全绿**（M3 结束时） |

**已知限制**：子图内 interrupt 未验证（审批放主图）；三用例非全量覆盖；流式时间戳不可作耗时。

### M2 状态：**已完成（7/7）**

| 目标 | 证据 |
|---|---|
| 无状态 Server | 两个独立进程各一条 `tools/call`，结果逐字节相同（2.4） |
| 三原语 | tools 4 / resources 2 / prompts 1（2.7 后） |
| HTTP + 并发 | 8 并发交替两实例 8/8 无串扰；SSE 3 帧（2.5） |
| 鉴权 + MRTR | 匿名 403、`input_required` 跨实例补齐成功（2.6） |
| 接回 Agent | **一次回答 3 工具 / 2 轮**，全链路经 MCP（2.7） |
| 测试 | **100 个用例全绿**，零 API key |

**已知限制**：Server 为手写协议实现（非 MCP Java SDK，缺分页与完整订阅）；鉴权是形状而非真实 OAuth；工具清单未按权限过滤；LLM 仍为替身。

### M1 试点状态：**已完成（10/10）**

| 项 | 证据 |
|---|---|
| 章节 | 1.1–1.8（含 1.3b / 1.4b）全部 `done`，正文含真实输出 |
| 代码 | `servicedesk-agent-java/` 单模块、56 个 JUnit 用例全绿 |
| 验收 1 | `AskCommand "691 错误码锁定多久"` → 带 `[1] vpn.md > VPN 接入规范 > 常见错误码` 的可采信回答 |
| 验收 2 | `AskCommand "食堂几点开饭"` → 明确回「知识库中未找到依据」，`调用了模型: false` |
| 零成本 | 无 API key、无外网；LLM 由同 JVM 的 `MockLlmServer` 承担，嵌入为确定性特征哈希 |

**已知限制（写进正文，不藏）**：语料仅 2 篇 6 块；"沾边但没答案"的问题（如"公司年会在哪里办"，0.494）过得了证据门；引用校验只验证编号存在，不验证"引用支撑结论"。

### M1 范围（试点阶段，已完成并沿用为基石）

| 维度 | 内容 |
|---|---|
| **In-Scope** | Maven/BOM 工程骨架；虚拟线程与 `CompletableFuture` 并发模型；手写 `HttpClient` + SSE 调 LLM（不借 SDK）；`record` + Jackson 3 + Bean Validation 结构化输出；prompt 契约与纠错回喂；超时/重试/异常分层；基础 RAG（切分、确定性哈希嵌入、检索、rerank、引用与证据门） |
| **Out-Scope** | 多轮记忆 → 阶段四；Agent 循环决策 → 阶段三；MCP/A2A → 阶段二/四；评测与上线 → 阶段五 |
| **关键难点** | 并发 ≠ 更快（虚拟线程不是"提速 12 倍"）；Jackson 3 与 Jackson 2 的 API/包名分裂；Java 没有 pydantic 那种默认严格，未知字段默认被忽略；无 tiktoken 官方 Java 绑定，token 计数只能近似 |
| **M1 验收** | 对 `knowledge/` 语料提问能给出带 `[1]` 引用；问语料外问题明确说"知识库中未找到依据"（命令见 `00-plan.md` §8） |

### 能力覆盖（沿用 Python 版 C1–C7 编号）

| 能力 | M1 覆盖节 | 验收方式 |
|---|---|---|
| C1 工程骨架 | 1.1 | auto（`mvn test` + `spring-boot:run`） |
| C1b 采样与 token 预算 | 1.3、1.3b | auto |
| C1c 结构化输出契约 | 1.4、1.4b | auto |
| C2 RAG 链路与失效点 | 1.6、1.7、1.8 | auto |
| C3 协议与工具链 | 2.1–2.7 | auto（MCP 两进程 + A2A 两进程） |
| C4 状态机编排 | 3.1–3.7 | auto（含"杀进程续跑"两进程验证） |
| C5 多 Agent 与记忆 | 4.1–4.7 | auto（含 30 轮压测报告） |
| C6 评估与上线 | 5.1–5.8 | auto（CI 门禁 + 检查单） |
| C7 生产故障定位 | 1.1、1.5、3.4、5.5、5.7 | auto |

### 与 Python 版的对照

| Python 节 | Java 对应 | 关系 |
|---|---|---|
| 1.1 uv 工程骨架 | 1.1 Maven + Spring Boot | **重写**（uv → Maven 生命周期；venv → 本地仓库） |
| 1.2 async/await | 1.2 虚拟线程 | **重写**（心智模型不同，不是语法翻译） |
| 1.3 httpx 裸请求 | 1.3 `java.net.http` | 直译 |
| 1.3b tiktoken | 1.3b jtokkit | 换库，误差要实测 |
| 1.4 pydantic v2 | 1.4 Jackson 3 + Validation | **重写**（默认宽松度相反，教学点反转） |
| 1.4b strict schema | 1.4b JSON Schema 生成 | 换实现 |
| 1.5 tenacity | 1.5 Resilience4j | 换库 |
| 1.6–1.8 RAG | 1.6–1.8 Spring AI `SimpleVectorStore` + 哈希嵌入 | 直译 |

## 学习路线

- 路线 A「8 节核心」：1.1 → 1.2 → 1.3 → 1.4 → 1.5 → 1.6 → 1.7 → 1.8（跳过加餐节 1.3b / 1.4b），670 分钟
- 路线 B「10 节完整」：全部 10 节，805 分钟（13.4 小时）

两条路线都能达到 M1 验收。加餐节补的是 token 成本与 prompt 契约——这两块是"上线后才会疼"的知识。

## 状态含义（正文可选档位）

| 档位 | 含义 |
|---|---|
| L1 速览 | 只讲主线，最小可跑代码 |
| L2 标准 | 完整 10 段式（默认） |
| L3 深入 | 追加源码级原理、压测、多方案选型推演 |

