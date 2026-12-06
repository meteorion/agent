package com.example.servicedesk.devtools;

import com.example.servicedesk.memory.SoakRunner;
import java.util.List;

/**
 * 4.7 的演示：四组配置跑 30 轮，看首次崩点与原因。
 */
public final class SoakDemo {

    private SoakDemo() {
    }

    public static void main(String[] args) {
        System.out.println("压测：30 轮，每 5 轮问一次「工单号是多少」");
        System.out.println("事实在第 1 轮：工单号 " + SoakRunner.TICKET);
        System.out.println();

        List<SoakRunner.Report> reports = SoakRunner.Config.ladder().stream()
                .map(config -> SoakRunner.run(config, 30))
                .toList();

        System.out.println("=== 四组配置 ===");
        for (SoakRunner.Report report : reports) {
            System.out.println(report.line());
        }

        System.out.println();
        System.out.println("=== 逐轮事实可用性（问句轮次）===");
        for (SoakRunner.Report report : reports) {
            StringBuilder sb = new StringBuilder();
            for (SoakRunner.RoundResult result : report.history()) {
                if (result.round() % 5 == 0) {
                    sb.append(result.factAvailable() ? "✓" : "✗")
                            .append("(r").append(result.round()).append(") ");
                }
            }
            System.out.printf("%-16s %s%n", report.config(), sb.toString().trim());
        }

        System.out.println();
        System.out.println("=== token 走势（每 5 轮）===");
        for (SoakRunner.Report report : reports) {
            StringBuilder sb = new StringBuilder();
            for (SoakRunner.RoundResult result : report.history()) {
                if (result.round() % 5 == 0) {
                    sb.append(result.tokens()).append(" ");
                }
            }
            System.out.printf("%-16s %s（峰值 %d）%n", report.config(), sb.toString().trim(), report.peakTokens());
        }
    }
}
