package com.example.servicedesk.devtools;

import com.example.servicedesk.graph.M3Graph;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.state.AgentState;

/** 3.7 的演示 / M3 验收：三个用例，含一条需审批的。 */
public final class M3Demo {

    private M3Demo() {
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of("target/m3-demo");
        Files.createDirectories(dir);
        AtomicInteger sideEffects = new AtomicInteger();

        System.out.println("=== 用例 1：资产存在 + 有权限 + 批准 ===");
        CompiledGraph<AgentState> g1 = M3Graph.build(dir, sideEffects::incrementAndGet);
        AgentState paused = M3Graph.start(g1, "m3-1", "NB-2041", "vpn-reset");
        System.out.printf("  暂停: 有 answer=%s, 有 decision=%s, found=%s, hasPermission=%s%n",
                !paused.value("answer", "").isBlank(),
                !paused.value("decision", "").isBlank(),
                paused.<Boolean>value("found").orElse(false),
                paused.<Boolean>value("hasPermission").orElse(false));
        AgentState done1 = M3Graph.approve(g1, "m3-1", true);
        System.out.printf("  结果: %s | 副作用次数=%d%n", done1.value("answer", ""), sideEffects.get());

        System.out.println();
        System.out.println("=== 用例 2：资产存在 + 有权限 + 拒绝 → 降级 ===");
        CompiledGraph<AgentState> g2 = M3Graph.build(dir, sideEffects::incrementAndGet);
        M3Graph.start(g2, "m3-2", "NB-2041", "vpn-reset");
        AgentState done2 = M3Graph.approve(g2, "m3-2", false);
        System.out.printf("  结果: %s | 副作用次数=%d（未增加）%n", done2.value("answer", ""), sideEffects.get());

        System.out.println();
        System.out.println("=== 用例 3：资产不存在 → 不进入审批，直接转人工 ===");
        CompiledGraph<AgentState> g3 = M3Graph.build(dir, sideEffects::incrementAndGet);
        AgentState done3 = M3Graph.start(g3, "m3-3", "NB-9999", "vpn-reset");
        System.out.printf("  结果: %s%n", done3.value("answer", ""));
        System.out.printf("  是否走到 approve: %s%n", done3.value("decision", "").isBlank() ? "否" : "是");

        System.out.println();
        System.out.println("=== M3 验收判定 ===");
        boolean case1 = done1.value("answer", "").contains("RST-0001");
        boolean case2 = done2.value("answer", "").contains("转人工复核");
        boolean case3 = done3.value("answer", "").contains("资产不存在");
        boolean pausedBeforeApprove = paused.value("answer", "").isBlank()
                && paused.value("decision", "").isBlank();
        System.out.println("用例1 通过: " + case1);
        System.out.println("用例2 通过: " + case2);
        System.out.println("用例3 通过: " + case3);
        System.out.println("中断-恢复在需审批用例上成立: " + pausedBeforeApprove);
        System.out.println("全部通过: " + (case1 && case2 && case3 && pausedBeforeApprove));
        System.out.printf("总副作用次数: %d（应恰为 1）%n", sideEffects.get());
    }
}