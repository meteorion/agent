package com.example.servicedesk.a2a;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 4.2 的验收：名片可发现、任务可委派并达到终态、失败与不存在都给出明确信号。
 */
class A2aProtocolTest {

    private A2aServer assetAgent;
    private final A2aClient client = new A2aClient();

    @BeforeEach
    void setUp() throws Exception {
        assetAgent = A2aServer.start(0, "资产台账 Agent", text ->
                text.contains("NB-2041") ? "资产 NB-2041：归属 zhang.san" : "台账未找到该资产");
    }

    @AfterEach
    void tearDown() {
        assetAgent.close();
    }

    @Test
    @DisplayName("名片可发现：name / endpoint / skills / 示例都在")
    void cardIsDiscoverable() {
        AgentCard card = client.fetchCard(assetAgent.baseUrl());

        assertThat(card.name()).isEqualTo("资产台账 Agent");
        assertThat(card.endpoint()).isEqualTo(assetAgent.baseUrl());
        assertThat(card.skills()).hasSize(1);
        assertThat(card.skills().get(0).examples()).isNotEmpty();
    }

    @Test
    @DisplayName("委派成功：达到 completed，产物含归属人")
    void delegationReachesCompleted() {
        A2aClient.Delegation result = client.delegate(
                assetAgent.baseUrl(), "查一下 NB-2041 是谁的", Duration.ofSeconds(3));

        assertThat(result.state()).isEqualTo("completed");
        assertThat(result.completed()).isTrue();
        assertThat(result.artifact()).contains("zhang.san");
        assertThat(result.taskId()).startsWith("task-");
    }

    @Test
    @DisplayName("委派一个查不到的对象：仍完成，但产物是「未找到」")
    void delegationWithoutMatch() {
        A2aClient.Delegation result = client.delegate(
                assetAgent.baseUrl(), "查一下 NB-9999", Duration.ofSeconds(3));

        assertThat(result.state()).isEqualTo("completed");
        assertThat(result.artifact()).contains("未找到");
    }

    @Test
    @DisplayName("服务不可达：抛异常而不是返回空结果")
    void unreachablePeerFailsLoudly() {
        assertThatThrownBy(() -> client.fetchCard("http://127.0.0.1:1"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("A2A");
    }
}
