package com.example.servicedesk.devtools;

import com.example.servicedesk.graph.MultiAgentDecision;

/**
 * 4.1 的演示：三个真实形态打分，结论分别是"单图 / 子图 / 多 Agent"。
 */
public final class DecisionDemo {

    private DecisionDemo() {
    }

    public static void main(String[] args) {
        System.out.println("=== 场景 A：工单处理（工具少、状态耦合、单团队）===");
        show("工单处理",
                new MultiAgentDecision.Criteria(4, 6, false, false, 8, false));

        System.out.println();
        System.out.println("=== 场景 B：客服 / 工单 / 知识库，三个团队独立发布 ===");
        show("三团队协作",
                new MultiAgentDecision.Criteria(9, 5, true, true, 10, false));

        System.out.println();
        System.out.println("=== 场景 C：资产查询能力，被三个团队复用 ===");
        show("资产能力复用",
                new MultiAgentDecision.Criteria(14, 4, false, false, 5, false));

        System.out.println();
        System.out.println("=== 场景 D：敏感域隔离（人事数据不得进工单 Agent 上下文）===");
        show("敏感域隔离",
                new MultiAgentDecision.Criteria(7, 3, false, true, 6, true));
    }

    private static void show(String name, MultiAgentDecision.Criteria criteria) {
        MultiAgentDecision.Verdict verdict = MultiAgentDecision.evaluate(criteria);
        System.out.println("结论: " + verdict.shape() + "（score=" + verdict.score() + "）");
        for (String reason : verdict.reasons()) {
            System.out.println("  · " + reason);
        }
    }
}
