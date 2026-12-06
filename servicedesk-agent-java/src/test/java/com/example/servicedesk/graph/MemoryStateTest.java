package com.example.servicedesk.graph;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 3.2 的验收：追加合并保留历史，默认覆盖丢历史；且这两件事只差一条 schema。
 */
class MemoryStateTest {

    @Test
    @DisplayName("messages 声明 appender：三条消息都在，且顺序正确")
    void appendKeepsHistory() throws Exception {
        MemoryState state = MessageGraph.run(MessageGraph.withAppend());

        assertThat(state.messages()).hasSize(3);
        assertThat(state.messages().get(0)).contains("VPN 密码忘了");
        assertThat(state.messages().get(1)).contains("分三步");
        assertThat(state.messages().get(2)).contains("第二步提示无权限");
        assertThat(state.turn()).isEqualTo(3);
        assertThat(state.answer()).contains("vpn-reset");
    }

    @Test
    @DisplayName("messages 不声明通道：只剩最后一条（这就是「消息凭空消失」）")
    void replaceLosesHistory() throws Exception {
        MemoryState state = MessageGraph.run(MessageGraph.withReplace());

        assertThat(state.messages()).hasSize(1);
        assertThat(state.messages().get(0)).contains("第二步提示无权限");
        // 计数器的行为不受影响：它本来就该被覆盖
        assertThat(state.turn()).isEqualTo(3);
    }

    @Test
    @DisplayName("空状态访问器不炸：未初始化时给默认值")
    void emptyStateHasDefaults() {
        MemoryState state = new MemoryState(java.util.Map.of());

        assertThat(state.messages()).isEmpty();
        assertThat(state.turn()).isZero();
        assertThat(state.answer()).isEmpty();
    }
}
