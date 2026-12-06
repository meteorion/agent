package com.example.servicedesk.devtools;

import com.example.servicedesk.memory.LongTermMemory;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * 4.5 的演示：两次会话 + 遗忘。
 */
public final class LongTermMemoryDemo {

    private LongTermMemoryDemo() {
    }

    public static void main(String[] args) {
        LongTermMemory memory = new LongTermMemory();

        System.out.println("=== 会话 1：首次来，说出偏好与一次操作 ===");
        memory.rememberFact("zhang.san", "偏好邮件通知，不要电话", Duration.ofDays(365));
        LongTermMemory.Entry vpnEvent = memory.rememberEvent("zhang.san",
                "2026-12-01 重置过 VPN 密码，审批人 li.si", Duration.ofDays(90));
        System.out.println("语义记忆: " + memory.countByKind(LongTermMemory.Kind.SEMANTIC));
        System.out.println("情景记忆: " + memory.countByKind(LongTermMemory.Kind.EPISODIC));

        System.out.println();
        System.out.println("=== 会话 2（新进程）：不看历史，靠长期记忆回答 ===");
        memory.fact("zhang.san").ifPresent(e -> System.out.println("想起偏好: " + e.text()));
        List<LongTermMemory.Recall> recalls = memory.recall("上次 VPN 重置", Instant.now(), 3);
        for (LongTermMemory.Recall recall : recalls) {
            System.out.printf("  [%d] %s → %s%n", recall.score(), recall.entry().kind(), recall.entry().text());
        }

        System.out.println();
        System.out.println("=== 偏好变更：同主体覆盖，不产生第二条 ===");
        memory.rememberFact("zhang.san", "改为短信通知", Duration.ofDays(365));
        System.out.println("语义记忆条数: " + memory.countByKind(LongTermMemory.Kind.SEMANTIC) + "（仍为 1）");
        System.out.println("当前偏好: " + memory.fact("zhang.san").orElseThrow().text());

        System.out.println();
        System.out.println("=== 遗忘：用户要求删掉那次重置记录 ===");
        boolean removed = memory.forget(vpnEvent.id());
        System.out.println("删除成功: " + removed + "，剩余条数: " + memory.size());
        System.out.println("再召回「上次 VPN 重置」: " + memory.recall("上次 VPN 重置", Instant.now(), 3).size() + " 条");

        System.out.println();
        System.out.println("=== 过期：情景记忆超过 TTL 自动消失 ===");
        LongTermMemory aging = new LongTermMemory();
        aging.rememberEvent("li.si", "2025-01-01 处理过工单 SD-001", Duration.ofDays(30));
        int expired = aging.expire(Instant.now().plus(Duration.ofDays(31)));
        System.out.println("清理条数: " + expired + "，剩余: " + aging.size());
    }
}
