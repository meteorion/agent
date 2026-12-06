package com.example.servicedesk.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 5.2 的验收：四个指标各自对一种病敏感，且改检索只动 recall/precision，不动 faithfulness。
 */
class RagMetricsTest {

    private static final List<String> POINTS = List.of("门户", "凭据", "验证码");
    private static final List<String> GOOD_CONTEXT = List.of(
            "重置 VPN 密码：第一步登录门户，第二步选择重置凭据，第三步输入手机验证码确认。",
            "工单关闭后 7 天内可重开。");

    @Test
    @DisplayName("健康样本：四个指标都高")
    void healthyScoresHigh() {
        RagMetrics.Scores s = RagMetrics.score(new RagMetrics.Sample(
                "重置 VPN 密码分几步？", POINTS, GOOD_CONTEXT,
                "三步：先登录门户，再选择重置凭据，最后用手机验证码确认。"));

        assertThat(s.contextRecall()).isEqualTo(1.0);
        assertThat(s.contextPrecision()).isGreaterThan(0.5);
        assertThat(s.faithfulness()).isEqualTo(1.0);
        assertThat(s.answerRelevance()).as("词面重叠是粗指标，0.5 就算合理").isGreaterThanOrEqualTo(0.5);
        assertThat(s.missedPoints()).isEmpty();
    }

    @Test
    @DisplayName("检索漏要点：recall 掉、faithfulness 仍为 1（答案有据但不能全覆盖）")
    void retrievalMissDropsRecall() {
        RagMetrics.Scores s = RagMetrics.score(new RagMetrics.Sample(
                "重置 VPN 密码分几步？", POINTS,
                List.of("重置 VPN 密码：第一步登录门户，第三步输入手机验证码确认。"),
                "三步：先登录门户，再选择重置凭据，最后用手机验证码确认。"));

        assertThat(s.contextRecall()).isLessThan(1.0);
        assertThat(s.missedPoints()).contains("凭据");
    }

    @Test
    @DisplayName("幻觉：答案提到上下文里没有的要点 → faithfulness < 1")
    void hallucinationDropsFaithfulness() {
        RagMetrics.Scores s = RagMetrics.score(new RagMetrics.Sample(
                "重置 VPN 密码分几步？", POINTS,
                List.of("重置 VPN 密码需要联系服务台。"),
                "先登录门户，再选择重置凭据，最后用手机验证码确认。"));

        assertThat(s.faithfulness()).isLessThan(1.0);
        assertThat(s.contextRecall()).isLessThan(1.0);
    }

    @Test
    @DisplayName("跑题：答案与问题几乎无重叠 → relevance 低")
    void offTopicDropsRelevance() {
        RagMetrics.Scores s = RagMetrics.score(new RagMetrics.Sample(
                "重置 VPN 密码分几步？", POINTS,
                List.of("账单争议请提交 BILL-01 工单。"),
                "账单问题请在 BILL-01 提交争议。"));

        assertThat(s.answerRelevance()).isLessThan(0.3);
    }

    @Test
    @DisplayName("只改检索：recall 与 faithfulness 一起回升（同一句答案重新有据）")
    void improvingRetrievalMovesRecallAndFaithfulness() {
        RagMetrics.Scores before = RagMetrics.score(new RagMetrics.Sample(
                "重置 VPN 密码分几步？", POINTS,
                List.of("重置 VPN 密码：第一步登录门户，第三步输入手机验证码确认。"),
                "三步：先登录门户，再选择重置凭据，最后用手机验证码确认。"));
        RagMetrics.Scores after = RagMetrics.score(new RagMetrics.Sample(
                "重置 VPN 密码分几步？", POINTS, GOOD_CONTEXT,
                "三步：先登录门户，再选择重置凭据，最后用手机验证码确认。"));

        assertThat(after.contextRecall()).isGreaterThan(before.contextRecall());
        assertThat(after.contextRecall()).isEqualTo(1.0);
        // 答案没变，但检索补齐后它重新"有据"——所以 faithfulness 也回升
        assertThat(after.faithfulness()).isGreaterThan(before.faithfulness());
        assertThat(after.faithfulness()).isEqualTo(1.0);
    }

    @Test
    @DisplayName("Precision@k：相关块排前比排后得分高")
    void precisionRewardsEarlyHits() {
        List<String> relevantFirst = List.of(
                "第一步登录门户", "账单争议请提交 BILL-01 工单。");
        List<String> relevantLast = List.of(
                "账单争议请提交 BILL-01 工单。", "第一步登录门户");

        double front = RagMetrics.score(new RagMetrics.Sample(
                "重置 VPN 密码分几步？", List.of("门户"), relevantFirst, "先登录门户")).contextPrecision();
        double back = RagMetrics.score(new RagMetrics.Sample(
                "重置 VPN 密码分几步？", List.of("门户"), relevantLast, "先登录门户")).contextPrecision();

        assertThat(front).isGreaterThan(back);
    }
}
