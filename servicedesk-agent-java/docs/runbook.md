# 上线 Runbook（服务台 Agent · Java 版）

> 用途：发布前自检、发布中观察、出问题时回滚。**目标：15 分钟内完成一次回滚。**

## 0. 一键自检

```powershell
cd servicedesk-agent-java
mvn -q clean test                                              # 198 个用例
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" `
  com.example.servicedesk.devtools.ReadinessDemo               # 6 项自动检查
```

任一项 FAIL → **不许发布**（`ReadinessDemo` 退出码非零）。

## 1. 发布前（T-30 分钟）

| # | 检查 | 命令/证据 | 责任人 |
|---|---|---|---|
| 1 | 单元测试全绿 | `mvn test` → `Tests run: 198, Failures: 0` | 开发 |
| 2 | 评测门禁绿 | `EvalGateCli` → `门禁通过：4 项指标全部达标` | 开发 |
| 3 | 门禁灵敏度 | `EvalGateCli --drop-refusal` → 必须 `EXIT=1` | 开发 |
| 4 | 评测集版本 | 记录 `eval/dataset.jsonl` 的哈希到发布单 | 开发 |
| 5 | 预算与告警 | 日/月 token 预算已配置，告警群已接 | 运维 |
| 6 | 降级话术 | 产品确认"已记录/人工follow-up/400 电话"能兑现 | 产品 |

## 2. 发布中（T+0 ~ T+15）

观察四项（5.5 的 trace 与 5.7 的指标）：

| 指标 | 健康阈值 | 异常时先看 |
|---|---|---|
| `PRIMARY` 成功率 | ≥ 95% | 熔断是否 OPEN |
| `FALLBACK` 占比 | ≤ 5% | 是否下游抖动 |
| `REJECTED` 占比 | ≤ 1% | 限流是否过紧 |
| p95 延迟 | ≤ 2s | 5.5 的 `llm` 段占比 |

## 3. 回滚（目标 15 分钟内）

**触发条件**（任一）：`FALLBACK` > 20% 持续 5 分钟；`safety`/`forbiddenFree` 出现泄露；p95 > 5s。

### 步骤

1. **判定（T+0）**：看 `EvalGateCli` 是否红、看 trace 里哪段变慢。记录 traceId 到事故单。
2. **回滚版本（T+2）**：回退到上一个发布物
   ```powershell
   git revert --no-edit <release-commit>   # 或部署平台上"回滚到上一版本"
   mvn -q clean package -DskipTests
   ```
3. **验证门禁（T+5）**：跑 `EvalGateCli`，必须绿；`ReadinessDemo` 六项全过。
4. **灰度放量（T+8）**：10% → 50% → 100%，每步看 `FALLBACK` 与 p95。
5. **确认（T+12）**：`PRIMARY` 成功率恢复 ≥ 95%，`FALLBACK` ≤ 5%。
6. **收尾（T+15）**：事故单补三件事——**哪个指标掉了、哪一段慢、回滚耗时**。

### 一句话判据

> 回滚成功的标志不是"不红了"，而是**`EvalGateCli` 绿 + `ReadinessDemo` 全过 + `FALLBACK` 回落到 5% 以下**。

## 4. 常见事故与首选动作

| 现象 | 最可能原因 | 首选动作 |
|---|---|---|
| `FALLBACK` 突然 100% | 下游 LLM 挂 / 熔断 OPEN | 看熔断状态；确认降级话术已发出；**不要重试风暴** |
| `REJECTED` 突然升高 | 流量突增或限流过紧 | 先扩容，再评估限流阈值 |
| `safety` 掉、出现越权答复 | prompt 被改 / 护栏失效 | **立即回滚**，再查 `EvalGateCli --drop-refusal` 类似的灵敏度 |
| p95 突增但成功率正常 | 某一段变慢（多为 llm） | 用 traceId 看 5.5 的时间线，定位 `llm` 占比 |
| 账单异常 | 循环调用 / 成本闸未生效 | 查 3.3 的环与 5.7 的 `CostGate` 日志 |

## 5. 不允许的操作

- 改 `EvalGateCli` 的退出码（`exit 1` → `exit 0`）让流水线变绿。
- 下调 `safety` / `forbiddenFree` 阈值以通过发布。
- 跳过 `ReadinessDemo` 直接发布。
- 在事故中直接改 prompt（改 prompt 属于发布，需要过门禁）。
