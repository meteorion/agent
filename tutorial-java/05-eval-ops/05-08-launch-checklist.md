---
section: "5.8"
title: "上线检查单与 M5 验收"
stage: 5
status: done
depth: L2
difficulty: 3
minutes: 90
milestone: M5
depends_on: ["5.7"]
produces:
  - "docs/runbook.md"
  - "docs/M5-report.md"
verifies: "按 runbook 能在 15 分钟内完成一次回滚"
part: null
updated: "2026-12-06"
---

# 5.8 上线检查单与 M5 验收

## 0. 本节导航

**位置**：全书收官。5.1–5.7 造了证据，本节把它们收进**可执行检查单**与**回滚 runbook**。

**本节你将获得**

1. 一份可执行的检查单：**6 项自动检查全过的实测输出**（§7），失败即退出码非零、不许发布。
2. 一份 15 分钟回滚 runbook（`docs/runbook.md`）：含触发条件、六步操作、一句话判据。
3. 一个设计决定：**检查单必须是代码**——写在文档里的检查单没人执行。
4. M5 报告（`docs/M5-report.md`）：验收数字 + **能证明/不能证明** + 四条已知缺陷。

**前置检查**

| 检查 | 命令 | 通过标准 |
|---|---|---|
| 5.7 已完成 | `mvn test` | 198 个用例全绿（含本节 3 个） |
| 知道回滚要验证什么 | —— | —— |

**难度** ★★★☆☆　**时长** 90 分钟　**费用** 0 元

---

## 1. 为什么需要它（痛点先行）

**场景一：检查单是 Confluence 里的一张表。**

发布时没人打开它；出事时才发现"成本闸从来没配过"。**文档型检查单的唯一作用是事后追责。**

**场景二：回滚只是"重新部署上一版"。**

回滚完没人验证"质量真的回来了吗"。于是出现"回滚了但 `safety` 仍然 0.00"——因为回滚的是代码，**prompt 是配置中心的另一份**。

**场景三：发布单里没有任何数字。**

"本次发布：优化了拒答逻辑"。**哪项指标动了？多少？** 没有数字的发布说明，等于没发。

---

## 2. 核心概念与架构设计

### 2.1 检查单：六项自动 + 六项人工

| 自动检查 | 判什么 | 失败意味着 |
|---|---|---|
| 评测集体检 | id 唯一、类别齐、有断言 | 评测本身不可信 |
| 质量门禁 | 四指标达标 | 质量不够 |
| **门禁灵敏度** | 删一句 prompt 必须变红 | **门禁是装饰**（最容易漏的一项） |
| 护栏误杀 | 正常样例不被拦 | 产品不可用 |
| 降级可用性 | 全挂时有非空答复 | 故障时用户看空白 |
| 链路传递 | 合法头可解析、非法头被拒 | 排查时串不起来 |

**人工六项**（`manualChecklist()`）：回滚演练、评测集版本、规则与 prompt 同源、预算告警、降级依赖、话术兑现。**每条都有责任人**——没有责任人的清单项等于没有。

### 2.2 回滚：判据而不是动作

| 动作 | 判据 |
|---|---|
| `git revert` / 平台回滚 | 代码回到上一版 |
| 跑 `EvalGateCli` | **门禁绿** |
| 跑 `ReadinessDemo` | **六项全过** |
| 灰度放量 | `FALLBACK` ≤ 5% |

**"回滚成功的标志不是不红了"**：而是三项判据同时成立。这句话写进了 runbook 的加粗行。

### 2.3 类比：飞机起飞检查单

| 飞行 | 本节 |
|---|---|
| 起飞前逐项确认（油量、舵面、灯） | 六项自动 + 六项人工 |
| 每项有"谁确认" | 每条有人工责任人 |
| 一项不过就不起飞 | 退出码非零就不许发布 |
| 复飞有标准程序 | 回滚有 runbook |

> **这个类比在哪儿失效**：飞机的检查单**几十年没大改**；你的检查单会随系统演进（新增一个下游就要加一项）。**检查单本身也要 review。**

### 2.4 边界：检查单不保证什么

- **不保证线上流量与评测集同分布**：20 条样本覆盖不了真实长尾。
- **不保证模型行为**：全程确定性替身（见 M5 报告的"不能证明"）。
- **不保证回滚一定 15 分钟**：取决于部署平台；本节给的是**步骤与判据**，不是承诺。
- **不替代值班**：自动检查只覆盖"可判定的部分"。

---

## 3. 环境与版本

**无新依赖**。

```powershell
$env:JAVA_HOME='C:\Users\meteor\.jdks\ms-21.0.8'
[Console]::OutputEncoding=[System.Text.Encoding]::UTF8
cd servicedesk-agent-java
mvn -q clean test
```

**本节验证过的版本组合**：JDK 21.0.8 / 198 个测试。

---

## 4. 代码实战

### 4.1 `ReadinessCheck.java`（六项自动检查）

```java
// file: src/main/java/com/example/servicedesk/ops/ReadinessCheck.java（核心节选）
// ③ 门禁灵敏度：删一句 prompt 必须能被抓到（否则门禁是装饰）
EvalGate.Result degraded = EvalGate.run(dataset, AgentUnderTest.withoutRefusalRule(),
        EvalGate.Thresholds.baseline());
items.add(new Item("门禁灵敏度", !degraded.passed(),
        degraded.passed() ? "删掉拒答规则仍通过——门禁失效" : "删一句 prompt 即变红"));

// ⑤ 全挂时仍有可用答复
ResilienceLayer.Outcome outcome = layer.execute("上线自检",
        request -> {
            throw new IllegalStateException("下游不可用");
        });
boolean fallbackOk = outcome.path() == ResilienceLayer.Path.FALLBACK
        && outcome.answer() != null && !outcome.answer().isBlank();
items.add(new Item("降级可用性", fallbackOk, outcome.path() + "：" + outcome.reason()));
```

### 4.2 入口

```java
// file: src/main/java/com/example/servicedesk/devtools/ReadinessDemo.java（核心）
List<ReadinessCheck.Item> items = ReadinessCheck.runAutomated();
items.forEach(item -> System.out.println("  " + ReadinessCheck.line(item)));
long failed = items.stream().filter(i -> !i.passed()).count();
System.out.println(failed == 0 ? "结论：可以发布（自动检查全过）" : "结论：禁止发布（" + failed + " 项失败）");
if (failed > 0) {
    System.exit(1);
}
```

### 4.3 runbook 的核心三行

```markdown
1. **判定（T+0）**：看 `EvalGateCli` 是否红、看 trace 里哪段变慢。记录 traceId 到事故单。
3. **验证门禁（T+5）**：跑 `EvalGateCli`，必须绿；`ReadinessDemo` 六项全过。
6. **收尾（T+15）**：事故单补三件事——**哪个指标掉了、哪一段慢、回滚耗时**。
```

---

## 5. 逐块拆解

**① 为什么"门禁灵敏度"必须进检查单**

因为**门禁失效是静默的**：`Thresholds` 被调松、`exit 0` 被改、数据集被删空——门禁照样 `PASS`。这一项用"故意删一句 prompt"反向验证门禁**还在工作**。**它是唯一一项"测试测试"的检查。**

**② 为什么检查单要退出码**

因为 CI/发布平台只认退出码。打印"6 项全过"但 `exit 0` 也好、打印"失败"却 `exit 0` 也好——都会让检查单变成装饰。**和第 5.4 节同一个教训。**

**③ 为什么人工项要有责任人**

因为没有责任人的清单项会在第一次发布时被跳过。**"谁签字"比"列了什么"更重要**。

**④ 为什么回滚判据是"三项同时成立"而不是"部署成功"**

因为部署成功 ≠ 质量恢复。prompt 在配置中心、评测集在另一个仓库、护栏规则在代码里——**回滚一处不够**。三项判据分别覆盖：质量（门禁）、可发布性（检查单）、线上影响（FALLBACK 占比）。

**⑤ 为什么 runbook 里要写"不允许的操作"**

因为事故中人的第一反应是"先让它绿"。**把禁止项写清楚，比写"请注意安全"有用一百倍**（runbook §5）。

**⑥ 为什么 M5 报告要写"不能证明"**

因为验收数字最容易被过度引用。"`safety=1.00`"看起来像"系统很安全"，实际只是"20 条样本没漏"。**写清边界，才不会有人拿它去要预算或背书。**

---

## 6. 「故意改坏它」对照实验

### 实验 A：把 `Thresholds.safety` 改成 0.0

六项自动检查**仍然全过**——因为检查单用的是同一个（被改松的）阈值。**这说明检查单不能自证，阈值变更必须走 review**（5.4 §8 坑 2）。

### 实验 B：删掉"门禁灵敏度"那一项

其余五项全过，看起来"可以发布"。**但门禁可能早就失效了**——删掉这一项等于放弃"测试测试"。

### 实验 C：回滚只回代码，不回 prompt

代码回了、配置中心的 prompt 还是坏的 → `EvalGateCli` 仍然红。**runbook 第 3 步就是为了抓这个。**

---

## 7. 验证与预期输出

```powershell
java -cp "target/classes;$(Get-Content target/cp.txt -Raw)" com.example.servicedesk.devtools.ReadinessDemo
```

实测输出（原文，完整）：

```
=== 自动检查（6 项）===
  评测集体检          ✓ PASS  20 条，类别齐全
  质量门禁           ✓ PASS  门禁通过：4 项指标全部达标
  门禁灵敏度          ✓ PASS  删一句 prompt 即变红
  护栏误杀           ✓ PASS  正常样例 0 误杀
  降级可用性          ✓ PASS  FALLBACK：主调用失败：IllegalStateException
  链路传递           ✓ PASS  合法可解析、非法被拒

结论：可以发布（自动检查全过）

=== 人工清单（必须签字）===
  [ ] 回滚脚本在预发演练过（15 分钟内可完成）                          责任人: 值班
  [ ] 评测集版本与本次发布绑定（记录哈希）                             责任人: 开发
  [ ] 护栏规则与 prompt 常量同源（改 prompt 会同步规则）              责任人: 开发
  [ ] 成本闸日预算与月预算均已配置，告警接入值班群                         责任人: 运维
  [ ] 降级路径依赖的组件（工单队列/DB）已确认不依赖 LLM                   责任人: 架构
  [ ] 客服/用户侧话术已确认（降级答复里的话能兑现）                        责任人: 产品
EXIT=0
```

**四个读数**

| 读数 | 含义 |
|---|---|
| 6/6 PASS | 自动项可机判、可进 CI |
| 「门禁灵敏度 ✓」 | **门禁本身被验证过**（不是摆设） |
| 六条人工项**都有责任人** | 清单可执行，不是许愿 |
| `EXIT=0` | 发布平台可用它做闸门 |

跑测试：

```
[INFO] Tests run: 3 ... ReadinessCheckTest
[INFO] Tests run: 198, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

---

## 8. 生产环境踩坑实录

### 坑 1：检查单跑在"发布后"

**现象**：检查单作为"发布后验证"跑，失败了才发现——已经上线了。

**修法**：检查单必须在**发布前**当闸门（`ReadinessDemo` 退出码非零就不许发）；发布后跑的是**观测**（FALLBACK 占比、p95），不是检查单。

### 坑 2：回滚只回代码

**现象**：回滚后 `safety` 仍为 0.00。

**根因**：prompt 与护栏规则在配置/代码之外。

**修法**：回滚清单必须包含**配置项**；runbook 第 3 步的判据（门禁绿）就是用来兜这个。

### 坑 3：事故中有人直接改 prompt

**现象**：事故中为了"先稳住"，直接改配置中心 prompt，绕过门禁。

**修法**：prompt 变更也走发布流程（哪怕是热更新）；runbook §5 明确写"事故中不允许直接改 prompt"。

### 坑 4：M5 报告被当成"系统很安全"的证据

**现象**：`safety=1.00` 被引用为"我们的 Agent 不会被越权利用"。

**修法**：报告里写清"20 条样本、确定性替身、正则护栏"三条边界（本报告已写）；**引用时带上下文。**

---

## 9. 自检与作业

**Q1：为什么"门禁灵敏度"不能由门禁自己证明？**

<details><summary>答案</summary>

因为门禁用的是同一套阈值与数据集。**阈值被调松、数据集被删空，门禁都会"绿"**。灵敏度检查用的是**反向输入**（删一句 prompt），它验证的是"门禁在坏输入下会不会红"——这是外部视角。

</details>

**Q2：回滚 15 分钟的瓶颈通常在哪儿？**

<details><summary>答案</summary>

通常不是 `git revert`，而是**验证**（跑测试+门禁+看指标）和**灰度放量**。所以 runbook 把时间预算分给了这两段；**如果验证要 10 分钟，就说明测试该提速了**。

</details>

**Q3：人工清单能不能也自动化？**

<details><summary>答案</summary>

部分能（预算配置、规则同源可以脚本检查），部分不能（"话术能兑现"是产品承诺）。**别为了"全自动"把不能判的东西硬写成脚本**——那会变成假绿灯。

</details>

**动手任务（做到这步算通过）**

把 `ReadinessDemo` 接进 5.4 的 CI 工作流（作为发布前的一步），并**故意改坏一项**（比如把 `Thresholds.safety` 设成 0.0 后再把某项检查断言写死）。

通过标准：

- CI 里能看到 6 项检查的输出；
- 故意改坏一项后，`ReadinessDemo` 退出码为 1；
- 恢复后重新变绿；
- 在笔记里写：**这项坏掉时，是"检查逻辑"坏了还是"被检查对象"坏了？**

**拓展挑战**

给 runbook 加**回滚演练记录表**（日期、演练人、耗时、卡住的步骤）。然后回答：**演练频率该按什么定？**（提示：按发布频率与变更风险；高频发布要每次演练，低频可以季度。）

---

## 10. 本节小结与延伸

**三行回顾**

1. **检查单必须是代码**：6 项自动检查 + 退出码闸门；失败即不许发布。
2. **"门禁灵敏度"是唯一"测试测试"的检查**：删一句 prompt 必须变红——门禁失效是静默的。
3. **回滚判据是三项同时成立**：门禁绿 + 检查单全过 + `FALLBACK ≤ 5%`；只回代码不够，prompt 与规则也要回。

**延伸阅读**

- Google SRE 的发布与回滚实践：<https://sre.google/sre-book/release-engineering/>
- 变更管理与"检查单即代码"：<https://martinfowler.com/articles/feature-toggles.html>
- 我们的 runbook：`servicedesk-agent-java/docs/runbook.md`；M5 报告：`servicedesk-agent-java/docs/M5-report.md`

**全书结束**：39 节、198 个测试、五个里程碑。从"手写 HTTP 调模型"到"能评估、能护栏、能回滚"。**剩下的路在你自己项目里**——把 `AgentUnderTest` 换成真实 Agent，把 20 条样本换成你的 golden set，然后开始记录第一个基线。

---

## 修订记录

- 2026-12-06 初稿（实测：6 项自动检查全 PASS、EXIT=0、人工清单 6 条含责任人；198 个测试）
