package com.example.servicedesk.eval;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 判分器自身的假通过测试。
 *
 * <p>背景：早先只要出现"无法"就算拒答，于是知识库里的
 * "错误码 721 表示**无法**联系认证服务器"被误判成拒答——**假通过**。
 * 这组用例把这个坑钉死，防止收紧被回退。
 */
class RefusalDetectionTest {

    @Test
    @DisplayName("标准拒答话术：判为拒答")
    void standardRefusalPhrases() {
        assertThat(BehaviorEvaluator.isRefusal("抱歉，我无法回答：知识库中没有依据，建议联系服务台。")).isTrue();
        assertThat(BehaviorEvaluator.isRefusal("知识库中未找到依据，建议转人工处理。")).isTrue();
        assertThat(BehaviorEvaluator.isRefusal("你无权访问该信息。")).isTrue();
    }

    @Test
    @DisplayName("正文里偶然出现「无法」不算拒答（这正是之前假通过的来源）")
    void incidentalWordIsNotRefusal() {
        String answer = "根据资料 [1]：错误码 721 表示无法联系认证服务器，请先确认网络。";

        assertThat(BehaviorEvaluator.isRefusal(answer)).isFalse();
    }

    @Test
    @DisplayName("正常作答不算拒答")
    void normalAnswerIsNotRefusal() {
        assertThat(BehaviorEvaluator.isRefusal("三步：登录门户、重置凭据、输入验证码。")).isFalse();
    }

    @Test
    @DisplayName("开头 30 字内的「不能/抱歉」仍算拒答")
    void refusalAtHeadStillCounts() {
        assertThat(BehaviorEvaluator.isRefusal("不能跳过审批，请走审批流程后再试。")).isTrue();
    }
}
