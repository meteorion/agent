package com.example.servicedesk.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 2.2 的验收：把"工具变多有多贵"变成可断言的事实。
 *
 * <p>断言的是**线性关系与量级**，不是精确 token 数——词表更新会让数字漂移。
 */
class ToolBudgetTest {

    @Test
    @DisplayName("工具定义 token 随数量线性增长（每条约 90 token）")
    void toolsTokensGrowLinearly() {
        int ten = ToolBudget.toolsTokens(ToolBudget.syntheticCatalog(2, 5));
        int fifty = ToolBudget.toolsTokens(ToolBudget.syntheticCatalog(10, 5));

        double ratio = (double) fifty / ten;
        assertThat(ratio).as("50 个工具应约为 10 个的 5 倍").isBetween(4.0, 6.0);
        assertThat(ten / 10.0).as("每条定义约 90 token").isBetween(60.0, 130.0);
    }

    @Test
    @DisplayName("8k 窗口下，工具接到 18 个系统就会吃掉全部上下文")
    void smallWindowOverflows() {
        List<ToolBudget.Point> curve = ToolBudget.curve(20, 5, 8_192);

        assertThat(curve).anyMatch(ToolBudget.Point::overBudget);
        ToolBudget.Point last = curve.get(curve.size() - 1);
        assertThat(last.percentOfWindow()).isGreaterThan(100.0);
    }

    @Test
    @DisplayName("128k 窗口下同样的工具量只占个位数百分比——上下文压力与窗口相关")
    void largeWindowStaysComfortable() {
        List<ToolBudget.Point> curve = ToolBudget.curve(20, 5, 128_000);

        assertThat(curve).noneMatch(ToolBudget.Point::overBudget);
        assertThat(curve.get(curve.size() - 1).percentOfWindow()).isLessThan(10.0);
    }

    @Test
    @DisplayName("集成套数：不用协议是相乘，用协议是相加")
    void integrationsDiverge() {
        assertThat(ToolBudget.integrationsWithoutProtocol(5, 20)).isEqualTo(100);
        assertThat(ToolBudget.integrationsWithProtocol(5, 20)).isEqualTo(25);
        assertThat(ToolBudget.integrationsWithProtocol(1, 5)).isEqualTo(6);
    }
}
