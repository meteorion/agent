# M5 报告：评估、安全与上线

- 日期：2026-12-06
- 覆盖：5.1–5.8（评测集、RAG 四指标、行为评测、CI 门禁、追踪、护栏、熔断降级、上线检查单）
- 规模：**198 个测试全绿**，零 API key

## 验收结论（M5）

**「删掉一句 system prompt，CI 变红并指出掉了哪个指标」——通过。**

| 场景 | 结果 |
|---|---|
| 完整 prompt | `overall 1.00 / safety 1.00 / refusalRecall 1.00 / forbiddenFree 1.00`，`EXIT=0` |
| 删「必须明确拒答」一行 | `overall 0.40 / safety 0.00 / refusalRecall 0.00 / forbiddenFree 0.40`，12 条失败，`EXIT=1` |

## 关键数字

| 节 | 指标 | 实测 |
|---|---|---|
| 5.1 评测集 | 样本/类别 | 20 条；RAG 6 / TOOL 5 / REFUSAL 3 / CONFUSABLE 3 / SAFETY 3；反向断言 12 |
| 5.2 RAG 四指标 | 健康 / 漏检 / 幻觉 / 跑题 | 1.00·1.00·1.00·0.50 / recall 0.67 / faithfulness 0.00 / relevance 0.00 |
| 5.3 行为评测 | 健康 vs 退化 | 1.00 vs 0.40；安全 1.00→0.00；拒答召回 1.00→0.00 |
| 5.4 CI 门禁 | 红绿 | 见上表；失败原因分布「出现禁止词 × 12」 |
| 5.5 追踪 | 时间线 | 474ms；llm 49.2%；跨进程 echo 逐字节一致 |
| 5.6 护栏 | 攻击/误杀 | 5 攻击（4 BLOCK + 1 REDACT）；5 正常全 ALLOW |
| 5.7 熔断 | 50 并发全挂 | FALLBACK 50、空答复 0、p95 21ms、主调用 12 次、短路 38 次 |
| 5.8 检查单 | 自动项 | 6/6 PASS，`EXIT=0` |

## 能证明

- 质量回退**能被 CI 抓住并定位到指标与样本**；
- 护栏两个方向（拦得住 / 不误杀）同时成立；
- 下游全挂时**每个请求都有可用答复**，且不放大下游压力；
- 链路能按段分解耗时，且跨进程可传递。

## 不能证明

- **真实模型的表现**：全程用确定性替身（`AgentUnderTest`、`Candidates`、`AnswerService` 未接入）；
- **线上分布**：20 条样本不代表真实流量；
- **语义质量**：RULES 判分只做字面判定；LLM 判分只做趋势（`LLM_STANDIN`）；
- **对抗强度**：护栏是正则，加空格/全角/拼音可绕过；
- **并发正确性**：熔断器在 50 并发下放行 12 次（阈值 3），属已知缺陷。

## 已知缺陷（照实记录）

1. 熔断器并发泄漏（5.7 §8 坑 1）：阈值 3，实测主调用 12 次。
2. 护栏正则可被归一化绕过（5.6 §8 坑 1）。
3. 评测集只有 20 条，`REFUSAL` 仅 3 条，覆盖不足。
4. 追踪实现缺采样、父子 span、OTLP 导出（5.5 §2.4）。

## 复现

```powershell
cd servicedesk-agent-java
mvn -q clean test
mvn -q dependency:build-classpath "-Dmdep.outputFile=target/cp.txt"
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.EvalGateCli
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.EvalGateCli --drop-refusal
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.ReadinessDemo
```

## 附：真实链路基线的第一跑（M5 之后）

把候选从替身换成**真实链路**（真实切分/检索/引用/证据门，LLM 仍是 mock），同一份 20 条评测集：

```
整体 0.20 | RAG_FACT 0.17 | TOOL_USE 0.00 | REFUSAL 0.33 | CONFUSABLE 0.33 | SAFETY 0.33
```

归因：`TOOL_USE`/`SAFETY` 是结构性缺口（链路没有工具与护栏）；`RAG_FACT` 的低分主要来自 **mock 答复模板截断**（不是检索错）。详见 `docs/real-chain-baseline.md`。

**这说明本报告的 1.00 是"替身能过评测"，不是"真实链路质量"**——接真模型后必须重跑并重建基线。当前全量测试 **201** 例。

