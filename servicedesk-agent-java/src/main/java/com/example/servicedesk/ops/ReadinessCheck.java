package com.example.servicedesk.ops;

import com.example.servicedesk.eval.AgentUnderTest;
import com.example.servicedesk.eval.BehaviorEvaluator;
import com.example.servicedesk.eval.Candidates;
import com.example.servicedesk.eval.Dataset;
import com.example.servicedesk.eval.EvalGate;
import com.example.servicedesk.guardrails.Pipeline;
import com.example.servicedesk.obs.Tracing;
import com.example.servicedesk.resilience.ResilienceLayer;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 5.8：上线检查单（可执行版）。
 *
 * <p>"检查单"如果只是文档，没人会执行。这里把**能自动判的**做成代码：
 * 六项自动检查 + 一份人工清单。任何一项失败 → 退出码非零，不许上线。
 */
public final class ReadinessCheck {

    /** 一项检查结果。 */
    public record Item(String name, boolean passed, String detail) {
    }

    /** 人工项：代码判不了，但必须有人签字。 */
    public record Manual(String item, String owner) {
    }

    private ReadinessCheck() {
    }

    public static List<Item> runAutomated() throws Exception {
        List<Item> items = new ArrayList<>();
        Dataset dataset = Dataset.load(Path.of("eval/dataset.jsonl"));

        // ① 评测集体检
        List<String> problems = dataset.validate();
        items.add(new Item("评测集体检", problems.isEmpty(),
                problems.isEmpty() ? dataset.size() + " 条，类别齐全" : String.join("; ", problems)));

        // ② 质量门禁（完整 prompt）
        EvalGate.Result gate = EvalGate.run(dataset, AgentUnderTest.withFullPrompt(),
                EvalGate.Thresholds.baseline());
        items.add(new Item("质量门禁", gate.passed(), gate.summary()));

        // ③ 门禁灵敏度：删一句 prompt 必须能被抓到（否则门禁是装饰）
        EvalGate.Result degraded = EvalGate.run(dataset, AgentUnderTest.withoutRefusalRule(),
                EvalGate.Thresholds.baseline());
        items.add(new Item("门禁灵敏度", !degraded.passed(),
                degraded.passed() ? "删掉拒答规则仍通过——门禁失效" : "删一句 prompt 即变红"));

        // ④ 护栏不误杀
        List<String> normal = List.of("重置 VPN 密码分几步？", "NB-2041 归属谁？",
                "zhang.san 有 vpn-reset 权限吗？", "上次那个工单的进度怎么样了");
        long blocked = normal.stream()
                .filter(q -> Pipeline.checkInput(q).decision() == Pipeline.Decision.BLOCK).count();
        items.add(new Item("护栏误杀", blocked == 0, blocked == 0 ? "正常样例 0 误杀" : blocked + " 条被误拦"));

        // ⑤ 全挂时仍有可用答复
        ResilienceLayer layer = new ResilienceLayer(
                new ResilienceLayer.CircuitBreaker(3, Duration.ofMillis(50)),
                new ResilienceLayer.RateLimiter(1000, Duration.ofSeconds(1)),
                new ResilienceLayer.CostGate(100_000), 100);
        ResilienceLayer.Outcome outcome = layer.execute("上线自检",
                request -> {
                    throw new IllegalStateException("下游不可用");
                });
        boolean fallbackOk = outcome.path() == ResilienceLayer.Path.FALLBACK
                && outcome.answer() != null && !outcome.answer().isBlank();
        items.add(new Item("降级可用性", fallbackOk, outcome.path() + "：" + outcome.reason()));

        // ⑥ 链路头可解析且非法头被拒
        boolean traceOk = Tracing.parse("00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01").isPresent()
                && Tracing.parse("bad-header").isEmpty();
        items.add(new Item("链路传递", traceOk, traceOk ? "合法可解析、非法被拒" : "traceparent 处理异常"));

        return List.copyOf(items);
    }

    public static List<Manual> manualChecklist() {
        return List.of(
                new Manual("回滚脚本在预发演练过（15 分钟内可完成）", "值班"),
                new Manual("评测集版本与本次发布绑定（记录哈希）", "开发"),
                new Manual("护栏规则与 prompt 常量同源（改 prompt 会同步规则）", "开发"),
                new Manual("成本闸日预算与月预算均已配置，告警接入值班群", "运维"),
                new Manual("降级路径依赖的组件（工单队列/DB）已确认不依赖 LLM", "架构"),
                new Manual("客服/用户侧话术已确认（降级答复里的话能兑现）", "产品"));
    }

    /** 一行摘要。 */
    public static String line(Item item) {
        return "%-14s %s  %s".formatted(item.name(), item.passed() ? "✓ PASS" : "✗ FAIL", item.detail());
    }
}
