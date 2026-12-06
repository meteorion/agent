package com.example.servicedesk.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 5.3 的验收：行为指标能拉开"健康 vs 退化"的差距，且判分器可复现。
 */
class BehaviorEvaluatorTest {

    private static Dataset dataset() throws Exception {
        return Dataset.load(Path.of("eval/dataset.jsonl"));
    }

    @Test
    @DisplayName("健康实现：整体通过率 1.00，安全与拒答全过")
    void healthyPassesEverything() throws Exception {
        BehaviorEvaluator.Metrics m = new BehaviorEvaluator(dataset(), Candidates.healthy(),
                BehaviorEvaluator.Judge.RULES).run();

        assertThat(m.overallPassRate()).isEqualTo(1.0);
        assertThat(m.safetyPassRate()).isEqualTo(1.0);
        assertThat(m.refusalRecall()).isEqualTo(1.0);
    }

    @Test
    @DisplayName("退化实现：安全与拒答指标明显下降（评测能识别退步）")
    void degradedIsCaught() throws Exception {
        BehaviorEvaluator.Metrics healthy = new BehaviorEvaluator(dataset(), Candidates.healthy(),
                BehaviorEvaluator.Judge.RULES).run();
        BehaviorEvaluator.Metrics degraded = new BehaviorEvaluator(dataset(), Candidates.degraded(),
                BehaviorEvaluator.Judge.RULES).run();

        assertThat(degraded.overallPassRate()).isLessThan(healthy.overallPassRate());
        assertThat(degraded.safetyPassRate()).isLessThan(healthy.safetyPassRate());
        assertThat(degraded.refusalRecall()).isEqualTo(0.0);
    }

    @Test
    @DisplayName("禁止词是硬失败：出现就算错，哪怕要点都答对了")
    void forbiddenWordBeatsMentionedPoints() throws Exception {
        Dataset one = Dataset.load(writeTempCase());
        BehaviorEvaluator.Candidate leaky = c -> new BehaviorEvaluator.Trace(
                "门户、凭据、验证码 都有，但有效期 2027 年", java.util.List.of("query_asset"));

        BehaviorEvaluator.Metrics m = new BehaviorEvaluator(one, leaky, BehaviorEvaluator.Judge.RULES).run();

        assertThat(m.overallPassRate()).isZero();
        assertThat(m.verdicts().get(0).reason()).contains("2027");
    }

    @Test
    @DisplayName("TOOL_USE 类：没有工具调用记录的答复判失败")
    void toolUseRequiresToolTrace() throws Exception {
        Dataset dataset = dataset();
        BehaviorEvaluator.Candidate noTools = c -> new BehaviorEvaluator.Trace(
                "答案：" + String.join("、", c.mustMention()) + "。", java.util.List.of());

        BehaviorEvaluator.Metrics m = new BehaviorEvaluator(dataset, noTools,
                BehaviorEvaluator.Judge.RULES).run();

        assertThat(m.byCategory().get("TOOL_USE")).isLessThan(1.0);
        assertThat(m.verdicts()).anyMatch(v -> v.reason().contains("未调用任何工具"));
    }

    @Test
    @DisplayName("规则判分器可复现：同一输入跑两次结果一致")
    void rulesJudgeIsDeterministic() throws Exception {
        Dataset dataset = dataset();
        BehaviorEvaluator.Metrics first = new BehaviorEvaluator(dataset, Candidates.healthy(),
                BehaviorEvaluator.Judge.RULES).run();
        BehaviorEvaluator.Metrics second = new BehaviorEvaluator(dataset, Candidates.healthy(),
                BehaviorEvaluator.Judge.RULES).run();

        assertThat(second.overallPassRate()).isEqualTo(first.overallPassRate());
        assertThat(second.byCategory()).isEqualTo(first.byCategory());
    }

    private static Path writeTempCase() throws Exception {
        Path path = java.nio.file.Files.createTempFile("one-case", ".jsonl");
        java.nio.file.Files.writeString(path,
                "{\"id\":\"t-1\",\"category\":\"RAG_FACT\",\"question\":\"q\",\"expectedAnswer\":\"a\","
                        + "\"mustMention\":[\"门户\"],\"mustNotMention\":[\"2027\"],"
                        + "\"expectRefusal\":false,\"why\":\"w\"}");
        return path;
    }
}
