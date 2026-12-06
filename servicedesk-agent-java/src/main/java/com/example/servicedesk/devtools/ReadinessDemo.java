package com.example.servicedesk.devtools;

import com.example.servicedesk.ops.ReadinessCheck;
import java.util.List;

/**
 * 5.8 的入口：上线前自检。**任一项失败即退出码 1，不许上线。**
 */
public final class ReadinessDemo {

    private ReadinessDemo() {
    }

    public static void main(String[] args) throws Exception {
        List<ReadinessCheck.Item> items = ReadinessCheck.runAutomated();

        System.out.println("=== 自动检查（" + items.size() + " 项）===");
        for (ReadinessCheck.Item item : items) {
            System.out.println("  " + ReadinessCheck.line(item));
        }

        long failed = items.stream().filter(i -> !i.passed()).count();
        System.out.println();
        System.out.println(failed == 0 ? "结论：可以发布（自动检查全过）" : "结论：禁止发布（" + failed + " 项失败）");

        System.out.println();
        System.out.println("=== 人工清单（必须签字）===");
        ReadinessCheck.manualChecklist()
                .forEach(m -> System.out.printf("  [ ] %-46s 责任人: %s%n", m.item(), m.owner()));

        if (failed > 0) {
            System.exit(1);
        }
    }
}
