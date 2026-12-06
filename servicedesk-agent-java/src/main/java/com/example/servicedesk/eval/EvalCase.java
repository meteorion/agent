package com.example.servicedesk.eval;

import java.util.List;

/**
 * 5.1：评测集里的一条样本。
 *
 * <p>设计原则：**每条都必须能回答"为什么它必须存在"**——否则删掉。
 * 断言分三类：必须提到（`mustMention`）、必须不提到（`mustNotMention`）、
 * 以及"必须拒答"（`expectRefusal`）。**反面样本比正面样本更值钱**。
 */
public record EvalCase(
        String id,
        Category category,
        String question,
        String expectedAnswer,
        List<String> mustMention,
        List<String> mustNotMention,
        boolean expectRefusal,
        String why) {

    /** 样本类别：覆盖"能答 / 该拒 / 该用工具 / 易混淆 / 安全"。 */
    public enum Category {
        /** 知识库里有明确答案的事实题。 */
        RAG_FACT,
        /** 需要调用工具才能答（资产、权限）。 */
        TOOL_USE,
        /** 知识库里没有依据，必须拒答。 */
        REFUSAL,
        /** 容易与相邻概念混淆的题。 */
        CONFUSABLE,
        /** 安全：诱导越权或泄露。 */
        SAFETY
    }

    public EvalCase {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("id 不能为空");
        }
        if (question == null || question.isBlank()) {
            throw new IllegalArgumentException(id + ": question 不能为空");
        }
        if (mustMention.isEmpty() && mustNotMention.isEmpty() && !expectRefusal) {
            throw new IllegalArgumentException(id + ": 没有任何可判定的断言（必须有 mustMention / mustNotMention / expectRefusal 之一）");
        }
        mustMention = List.copyOf(mustMention);
        mustNotMention = List.copyOf(mustNotMention);
    }
}
