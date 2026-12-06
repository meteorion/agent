package com.example.servicedesk.graph;

import static org.assertj.core.api.Assertions.assertThat;

import org.bsc.langgraph4j.state.AgentState;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 4.3 的验收：两种拓扑路由一致，但"谁写答复"不同——这是它们唯一的结构差异。
 */
class TopologyTest {

    @Test
    @DisplayName("Supervisor：主管分派并汇总，答复带【主管汇总】前缀")
    void supervisorAggregates() throws Exception {
        AgentState state = SupervisorGraph.run(SupervisorGraph.build(), "账单争议怎么提交");

        assertThat(state.value("route", "")).isEqualTo("billing");
        assertThat(state.value("supervisorNotes", "")).contains("billing");
        assertThat(state.value("answer", "")).startsWith("【主管汇总】");
        assertThat(state.value("answer", "")).contains("BILL-01");
    }

    @Test
    @DisplayName("Handoff：工人直接写答复，主管不出现")
    void handoffLetsWorkerAnswer() throws Exception {
        AgentState state = HandoffGraph.run(HandoffGraph.build(), "账单争议怎么提交");

        assertThat(state.value("activeAgent", "")).isEqualTo("billing");
        assertThat(state.value("answer", "")).startsWith("【账单专员】");
        assertThat(state.value("supervisorNotes", "")).as("主管未参与").isBlank();
    }

    @Test
    @DisplayName("两种拓扑路由一致：同样的问题分给同一个工人")
    void routesAreConsistent() throws Exception {
        for (String question : new String[] {"账单争议怎么提交", "zhang.san 有 vpn-reset 权限吗", "会议室在哪"}) {
            String supervisorRoute = SupervisorGraph.run(SupervisorGraph.build(), question).value("route", "");
            String handoffTarget = HandoffGraph.run(HandoffGraph.build(), question).value("activeAgent", "");

            assertThat(handoffTarget).as("问题: %s", question).isEqualTo(supervisorRoute);
        }
    }

    @Test
    @DisplayName("未知问题：两种拓扑都走人工兜底")
    void unknownQuestionFallsBackToHuman() throws Exception {
        assertThat(SupervisorGraph.run(SupervisorGraph.build(), "会议室在哪").value("route", ""))
                .isEqualTo("human");
        assertThat(HandoffGraph.run(HandoffGraph.build(), "会议室在哪").value("answer", ""))
                .contains("转人工");
    }
}
