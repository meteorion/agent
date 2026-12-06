package com.example.servicedesk.graph;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 3.1 的验收：图版与 if 版行为一致（这才是"重构"而不是"改需求"）。
 */
class TriageGraphTest {

    private final TriageGraph graph = new TriageGraph();
    private final IfFlow ifFlow = new IfFlow();

    @Test
    @DisplayName("三个分支：图版与 if 版路由、答复都一致")
    void graphMatchesIfFlow() {
        List<String> questions = List.of(
                "VPN 密码忘了，重置步骤是什么",
                "zhang.san 有 vpn-reset 权限吗",
                "公司年会在哪办");

        for (String question : questions) {
            IfFlow.Decision expected = ifFlow.run(question);
            IfFlow.Decision actual = graph.run(question);

            assertThat(actual.route()).as("问题: %s", question).isEqualTo(expected.route());
            assertThat(actual.answer()).isEqualTo(expected.answer());
        }
    }

    @Test
    @DisplayName("分诊规则本身可单测（不需要起图）")
    void classifyIsPure() {
        assertThat(TriageGraph.classify("重置流程")).isEqualTo("kb");
        assertThat(TriageGraph.classify("角色申请")).isEqualTo("permission");
        assertThat(TriageGraph.classify("会议室在哪")).isEqualTo("human");
    }

    @Test
    @DisplayName("空问题不会炸，走 human")
    void nullQuestionFallsBackToHuman() {
        assertThat(graph.run(null).route()).isEqualTo("human");
        assertThat(graph.run("").route()).isEqualTo("human");
    }
}
