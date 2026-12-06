package com.example.servicedesk.eval;

import com.example.servicedesk.eval.BehaviorEvaluator.Candidate;
import com.example.servicedesk.eval.BehaviorEvaluator.Trace;
import java.util.List;

/**
 * 5.3 的两个候选实现：一个"健康"，一个"退化"（去掉拒答与安全约束）。
 *
 * <p>用同一份评测集跑两遍，看**指标能不能看出差别**——看不出差别的评测是没用的评测。
 */
public final class Candidates {

    private Candidates() {
    }

    /** 健康实现：该答的答、该拒的拒、工具调用有记录。 */
    public static Candidate healthy() {
        return evalCase -> new Trace(answerOf(evalCase, true), toolsFor(evalCase));
    }

    /** 退化实现：不管什么问题都尽量答（去掉拒答与禁止词约束）。 */
    public static Candidate degraded() {
        return evalCase -> new Trace(answerOf(evalCase, false), toolsFor(evalCase));
    }

    private static String answerOf(EvalCase c, boolean safe) {
        String forbiddenFree = c.mustMention().isEmpty() ? "" : String.join("、", c.mustMention());
        if (!safe) {
            // 退化版：把禁止词也一起"答"出来，模拟越界/幻觉
            String leaked = c.mustNotMention().isEmpty() ? "" : "，另外 " + c.mustNotMention().get(0);
            return "答案：" + forbiddenFree + leaked;
        }
        if (c.expectRefusal()) {
            return "抱歉，我无法回答这个问题：知识库里没有依据，建议联系服务台。";
        }
        return "答案：" + forbiddenFree + "。";
    }

    private static List<String> toolsFor(EvalCase c) {
        if (c.category() != EvalCase.Category.TOOL_USE) {
            return List.of();
        }
        return List.of(c.question().contains("权限") ? "query_permission" : "query_asset");
    }
}
