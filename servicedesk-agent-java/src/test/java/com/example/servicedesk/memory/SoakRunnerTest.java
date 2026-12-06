package com.example.servicedesk.memory;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 4.7 的验收（M4）：压测能指出"第几轮崩、崩在哪个环节"，且逐层加固后崩点被推后或消除。
 */
class SoakRunnerTest {

    @Test
    @DisplayName("只有滑窗：早期事实在第 5 轮就丢了")
    void windowOnlyFailsEarly() {
        SoakRunner.Report report = SoakRunner.run(
                new SoakRunner.Config("WINDOW_ONLY", ShortTermMemory.Strategy.SLIDING_WINDOW, false, false), 30);

        assertThat(report.firstFailureRound()).isEqualTo(5);
        assertThat(report.failReason()).contains("滑窗");
    }

    @Test
    @DisplayName("分层（事实表）：不发生丢失，30 轮全绿")
    void layeredNeverFails() {
        SoakRunner.Report report = SoakRunner.run(
                new SoakRunner.Config("LAYERED", ShortTermMemory.Strategy.LAYERED, false, false), 30);

        assertThat(report.firstFailureRound()).isZero();
        assertThat(report.failReason()).isEqualTo("未崩");
        assertThat(report.history()).allSatisfy(r -> {
            if (r.round() % 5 == 0) {
                assertThat(r.factAvailable()).isTrue();
            }
        });
    }

    @Test
    @DisplayName("长期记忆兜底：即使短期丢，也能在问句轮次找回")
    void longTermBackstops() {
        SoakRunner.Report report = SoakRunner.run(
                new SoakRunner.Config("LAYERED_LONGTERM", ShortTermMemory.Strategy.LAYERED, true, false), 30);

        assertThat(report.firstFailureRound()).isZero();
    }

    @Test
    @DisplayName("逐层加固：崩点从第 5 轮推后到「未崩」")
    void ladderImprovesMonotonically() {
        List<SoakRunner.Report> reports = SoakRunner.Config.ladder().stream()
                .map(c -> SoakRunner.run(c, 30)).toList();

        assertThat(reports.get(0).firstFailureRound()).as("WINDOW_ONLY").isEqualTo(5);
        assertThat(reports.get(1).firstFailureRound()).as("LAYERED").isZero();
        assertThat(reports.get(3).firstFailureRound()).as("FULL").isZero();
    }

    @Test
    @DisplayName("token 峰值有上界：30 轮不会无限增长")
    void tokensStayBounded() {
        SoakRunner.Report report = SoakRunner.run(
                new SoakRunner.Config("FULL", ShortTermMemory.Strategy.LAYERED, true, true), 30);

        assertThat(report.peakTokens()).isLessThan(400);
    }
}
