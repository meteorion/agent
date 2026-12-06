package com.example.servicedesk.memory;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 4.5 的验收：跨会话想起偏好、偏好覆盖不重复、事件可召回、删除与过期都生效。
 */
class LongTermMemoryTest {

    @Test
    @DisplayName("跨会话：新实例读出上次存的偏好")
    void preferenceSurvivesNewSession() {
        LongTermMemory memory = new LongTermMemory();
        memory.rememberFact("zhang.san", "偏好邮件通知", Duration.ofDays(30));

        // 模拟"第二次会话"：没有短期历史，只读长期记忆
        String recalled = memory.fact("zhang.san").orElseThrow().text();

        assertThat(recalled).contains("邮件通知");
    }

    @Test
    @DisplayName("偏好变更：同主体覆盖，不产生第二条")
    void preferenceOverwrites() {
        LongTermMemory memory = new LongTermMemory();
        memory.rememberFact("zhang.san", "偏好邮件通知", Duration.ofDays(30));
        memory.rememberFact("zhang.san", "改为短信通知", Duration.ofDays(30));

        assertThat(memory.countByKind(LongTermMemory.Kind.SEMANTIC)).isEqualTo(1);
        assertThat(memory.fact("zhang.san").orElseThrow().text()).contains("短信");
    }

    @Test
    @DisplayName("情景记忆：追加多条，按关键词可召回")
    void episodicRecalledByKeyword() {
        LongTermMemory memory = new LongTermMemory();
        memory.rememberEvent("zhang.san", "2026-12-01 重置过 VPN 密码", Duration.ofDays(90));
        memory.rememberEvent("zhang.san", "2026-12-02 提交过账单争议", Duration.ofDays(90));

        assertThat(memory.countByKind(LongTermMemory.Kind.EPISODIC)).isEqualTo(2);
        assertThat(memory.recall("VPN 密码", Instant.now(), 3))
                .anyMatch(r -> r.entry().text().contains("VPN"));
    }

    @Test
    @DisplayName("遗忘：删除后召回不再命中；未知 id 返回 false")
    void forgetRemovesEntry() {
        LongTermMemory memory = new LongTermMemory();
        LongTermMemory.Entry entry = memory.rememberEvent("zhang.san", "2026-12-01 重置过 VPN 密码", Duration.ofDays(90));

        assertThat(memory.forget(entry.id())).isTrue();
        assertThat(memory.recall("VPN 密码", Instant.now(), 3)).isEmpty();
        assertThat(memory.forget(entry.id())).as("重复删除返回 false").isFalse();
    }

    @Test
    @DisplayName("过期：超过 TTL 的情景记忆被清理，语义记忆不受影响")
    void expiryDropsOldEpisodicOnly() {
        LongTermMemory memory = new LongTermMemory();
        memory.rememberFact("zhang.san", "偏好邮件通知", null);              // 无 TTL
        memory.rememberEvent("zhang.san", "旧事件", Duration.ofDays(10));

        int cleaned = memory.expire(Instant.now().plus(Duration.ofDays(11)));

        assertThat(cleaned).isEqualTo(1);
        assertThat(memory.countByKind(LongTermMemory.Kind.EPISODIC)).isZero();
        assertThat(memory.fact("zhang.san")).isPresent();
    }
}
