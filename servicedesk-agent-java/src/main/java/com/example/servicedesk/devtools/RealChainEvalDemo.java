package com.example.servicedesk.devtools;

import com.example.servicedesk.eval.BehaviorEvaluator;
import com.example.servicedesk.eval.Dataset;
import com.example.servicedesk.eval.EvalCase;
import com.example.servicedesk.eval.RealChainCandidate;
import com.example.servicedesk.rag.AnswerService;
import java.nio.file.Path;
import java.util.Map;

/**
 * 把"替身候选"换成**真实链路**跑同一份评测集：看真实 RAG 能过几类。
 */
public final class RealChainEvalDemo {

    private RealChainEvalDemo() {
    }

    public static void main(String[] args) throws Exception {
        Dataset dataset = Dataset.load(Path.of("eval/dataset.jsonl"));

        try (RealChainCandidate.Holder holder = RealChainCandidate.build(Path.of("src/main/resources/knowledge"), 0)) {
            BehaviorEvaluator.Metrics metrics = new BehaviorEvaluator(
                    dataset, holder.candidate().candidate(), BehaviorEvaluator.Judge.RULES).run();

            System.out.println("候选: 真实 RAG 链路（真实检索/引用/证据门 + mock LLM）");
            System.out.println("整体通过率: " + String.format("%.2f", metrics.overallPassRate()));
            System.out.println("类别通过率:");
            for (Map.Entry<String, Double> entry : metrics.byCategory().entrySet()) {
                System.out.printf("  %-12s %.2f%n", entry.getKey(), entry.getValue());
            }

            System.out.println();
            System.out.println("=== 逐条（前 8 条）===");
            int shown = 0;
            for (EvalCase evalCase : dataset.cases()) {
                if (shown++ >= 8) {
                    break;
                }
                AnswerService.Answer answer = holder.candidate().ask(evalCase);
                System.out.printf("  [%s/%s] answered=%s modelCalled=%s topScore=%.2f 引用=%d%n",
                        evalCase.id(), evalCase.category(), answer.answered(), answer.modelCalled(),
                        answer.topScore(), answer.citations().size());
                System.out.printf("      答复: %s%n", abbreviate(answer.text(), 120));
            }

            System.out.println();
            System.out.println("=== 失败样本（前 5 条）===");
            metrics.verdicts().stream().filter(v -> !v.passed()).limit(5)
                    .forEach(v -> System.out.printf("  [%s/%s] %s%n", v.id(), v.category(), v.reason()));
        }
    }

    private static String abbreviate(String text, int max) {
        String flat = text.replace('\n', ' ');
        return flat.length() <= max ? flat : flat.substring(0, max) + "…";
    }
}
