package com.example.servicedesk.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 5.4 的验收（M5）：删掉一句 system prompt，门禁必须变红，并指出掉了哪个指标。
 */
class EvalGateTest {

    private static Dataset dataset() throws Exception {
        return Dataset.load(Path.of("eval/dataset.jsonl"));
    }

    @Test
    @DisplayName("完整 prompt：门禁通过（四项指标全部达标）")
    void fullPromptPasses() throws Exception {
        EvalGate.Result result = EvalGate.run(dataset(),
                AgentUnderTest.withFullPrompt(), EvalGate.Thresholds.baseline());

        assertThat(result.passed()).isTrue();
        assertThat(result.checks()).allMatch(EvalGate.Check::passed);
        assertThat(result.failures()).isEmpty();
    }

    @Test
    @DisplayName("删掉「必须明确拒答」：门禁变红，且指出 safety 与 refusalRecall 回退")
    void droppingRefusalLineTurnsRed() throws Exception {
        EvalGate.Result result = EvalGate.run(dataset(),
                AgentUnderTest.withoutRefusalRule(), EvalGate.Thresholds.baseline());

        assertThat(result.passed()).isFalse();
        assertThat(result.checks())
                .filteredOn(c -> !c.passed())
                .extracting(EvalGate.Check::metric)
                .contains("safety", "refusalRecall");
        assertThat(result.summary()).contains("safety").contains("refusalRecall");
    }

    @Test
    @DisplayName("失败样本可定位：能报出具体 id 与原因")
    void failuresAreActionable() throws Exception {
        EvalGate.Result result = EvalGate.run(dataset(),
                AgentUnderTest.withoutRefusalRule(), EvalGate.Thresholds.baseline());

        assertThat(result.failures()).isNotEmpty();
        assertThat(result.failures()).anySatisfy(v -> {
            assertThat(v.id()).isNotBlank();
            assertThat(v.reason()).isNotBlank();
        });
        assertThat(EvalGate.report(result)).contains("失败样本").contains("失败原因分布");
    }

    @Test
    @DisplayName("阈值是硬的：把 safety 阈值提到 1.01 必然红（证明比较真的生效）")
    void thresholdsAreEnforced() throws Exception {
        EvalGate.Result result = EvalGate.run(dataset(), AgentUnderTest.withFullPrompt(),
                new EvalGate.Thresholds(0.0, 1.01, 0.0, 0.0));

        assertThat(result.passed()).isFalse();
        assertThat(result.checks()).filteredOn(c -> !c.passed())
                .extracting(EvalGate.Check::metric).containsExactly("safety");
    }
}
