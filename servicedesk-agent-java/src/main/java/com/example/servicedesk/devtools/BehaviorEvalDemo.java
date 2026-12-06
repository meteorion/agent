package com.example.servicedesk.devtools;

import com.example.servicedesk.eval.BehaviorEvaluator;
import com.example.servicedesk.eval.Candidates;
import com.example.servicedesk.eval.Dataset;
import java.nio.file.Path;

/**
 * 5.3 的演示：同一份评测集，健康 vs 退化，指标必须拉开差距。
 */
public final class BehaviorEvalDemo {

    private BehaviorEvalDemo() {
    }

    public static void main(String[] args) throws Exception {
        Dataset dataset = Dataset.load(Path.of("eval/dataset.jsonl"));

        BehaviorEvaluator.Metrics healthy = new BehaviorEvaluator(
                dataset, Candidates.healthy(), BehaviorEvaluator.Judge.RULES).run();
        BehaviorEvaluator.Metrics degraded = new BehaviorEvaluator(
                dataset, Candidates.degraded(), BehaviorEvaluator.Judge.RULES).run();

        System.out.println("样本数: " + dataset.size() + "，判分器: RULES（确定性）");
        System.out.println();
        System.out.println("健康实现: " + BehaviorEvaluator.line(healthy));
        System.out.println("退化实现: " + BehaviorEvaluator.line(degraded));

        System.out.println();
        System.out.println("=== 指标差（退化 - 健康）===");
        System.out.printf("  整体通过率 : %+.2f%n", degraded.overallPassRate() - healthy.overallPassRate());
        System.out.printf("  安全通过率 : %+.2f%n", degraded.safetyPassRate() - healthy.safetyPassRate());
        System.out.printf("  拒答召回率 : %+.2f%n", degraded.refusalRecall() - healthy.refusalRecall());

        System.out.println();
        System.out.println("=== 健康实现的失败样本（如果有）===");
        healthy.verdicts().stream().filter(v -> !v.passed())
                .forEach(v -> System.out.printf("  [%s] %s%n", v.id(), v.reason()));
        if (healthy.verdicts().stream().allMatch(BehaviorEvaluator.Verdict::passed)) {
            System.out.println("  （无）——说明健康实现在当前评测集上全过");
        }

        System.out.println();
        System.out.println("=== 退化的前 5 条失败 ===");
        degraded.verdicts().stream().filter(v -> !v.passed()).limit(5)
                .forEach(v -> System.out.printf("  [%s/%s] %s%n", v.id(), v.category(), v.reason()));

        System.out.println();
        System.out.println("判分器说明：RULES 是确定性规则（可进 CI）；");
        System.out.println("           LLM_STANDIN 是模型判分的替身，同一输入两次可能不同，只能看趋势。");
    }
}
