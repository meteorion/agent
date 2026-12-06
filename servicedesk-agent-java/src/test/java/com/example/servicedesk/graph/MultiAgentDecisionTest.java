package com.example.servicedesk.graph;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 4.1 的验收：同样的输入永远得到同样的结论，且三种形态都能被区分。
 */
class MultiAgentDecisionTest {

    @Test
    @DisplayName("工具少、耦合轻、单团队：单图就够")
    void simpleCaseStaysSingleGraph() {
        MultiAgentDecision.Verdict v = MultiAgentDecision.evaluate(
                new MultiAgentDecision.Criteria(4, 6, false, false, 8, false));

        assertThat(v.shape()).isEqualTo("单图就够");
        assertThat(v.score()).isLessThan(3);
    }

    @Test
    @DisplayName("三团队独立发布：应该上多 Agent")
    void independentTeamsNeedMultiAgent() {
        MultiAgentDecision.Verdict v = MultiAgentDecision.evaluate(
                new MultiAgentDecision.Criteria(9, 5, true, true, 10, false));

        assertThat(v.shape()).isEqualTo("多 Agent（A2A）");
        assertThat(v.reasons()).anyMatch(r -> r.contains("独立部署")).anyMatch(r -> r.contains("独立迭代"));
    }

    @Test
    @DisplayName("能力复用但单一部署：子图/MCP，不必多 Agent")
    void reuseWithoutIndependentDeployIsSubgraph() {
        MultiAgentDecision.Verdict v = MultiAgentDecision.evaluate(
                new MultiAgentDecision.Criteria(14, 4, false, false, 5, false));

        assertThat(v.shape()).isEqualTo("子图 / 单一进程内拆分");
        assertThat(v.reasons()).anyMatch(r -> r.contains(">12"));
    }

    @Test
    @DisplayName("敏感域隔离：即使单团队也应该拆")
    void hardIsolationJustifiesSplit() {
        MultiAgentDecision.Verdict v = MultiAgentDecision.evaluate(
                new MultiAgentDecision.Criteria(7, 3, false, true, 6, true));

        assertThat(v.shape()).isEqualTo("多 Agent（A2A）");
        assertThat(v.reasons()).anyMatch(r -> r.contains("强隔离"));
    }
}
