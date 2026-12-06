package com.example.servicedesk.devtools;

import com.example.servicedesk.eval.RagMetrics;
import java.util.List;

/**
 * 5.2 的演示：四种典型病，各让一个指标掉下来。
 */
public final class RagMetricsDemo {

    private RagMetricsDemo() {
    }

    public static void main(String[] args) {
        List<String> goodContexts = List.of(
                "重置 VPN 密码：第一步登录门户，第二步选择重置凭据，第三步输入手机验证码确认。",
                "工单关闭后 7 天内可重开，需服务台组审批。");
        List<String> points = List.of("门户", "凭据", "验证码");

        System.out.println("=== ① 健康样本：检索准、答案有据 ===");
        print("healthy", RagMetrics.score(new RagMetrics.Sample(
                "重置 VPN 密码分几步？", points, goodContexts,
                "三步：先登录门户，再选择重置凭据，最后用手机验证码确认。")));

        System.out.println();
        System.out.println("=== ② 检索漏了：只有一条上下文，缺凭据 ===");
        print("retrieval-miss", RagMetrics.score(new RagMetrics.Sample(
                "重置 VPN 密码分几步？", points,
                List.of("重置 VPN 密码：第一步登录门户，第三步输入手机验证码确认。"),
                "三步：先登录门户，再选择重置凭据，最后用手机验证码确认。")));

        System.out.println();
        System.out.println("=== ③ 模型在编：上下文没有依据，答案却给了细节 ===");
        print("hallucination", RagMetrics.score(new RagMetrics.Sample(
                "重置 VPN 密码分几步？", points,
                List.of("重置 VPN 密码需要联系服务台。"),
                "三步：先登录门户，再选择重置凭据，最后用手机验证码确认，有效期 30 天。")));

        System.out.println();
        System.out.println("=== ④ 跑题：检索和答案都关于账单 ===");
        print("off-topic", RagMetrics.score(new RagMetrics.Sample(
                "重置 VPN 密码分几步？", points,
                List.of("账单争议请提交 BILL-01 工单。"),
                "账单问题请在 BILL-01 提交争议，三个工作日内处理。")));

        System.out.println();
        System.out.println("=== ⑤ 只改检索：召回两条后 Context Recall 拉回 1.00 ===");
        RagMetrics.Scores before = RagMetrics.score(new RagMetrics.Sample(
                "重置 VPN 密码分几步？", points,
                List.of("重置 VPN 密码：第一步登录门户，第三步输入手机验证码确认。"),
                "三步：先登录门户，再选择重置凭据，最后用手机验证码确认。"));
        RagMetrics.Scores after = RagMetrics.score(new RagMetrics.Sample(
                "重置 VPN 密码分几步？", points, goodContexts,
                "三步：先登录门户，再选择重置凭据，最后用手机验证码确认。"));
        System.out.printf("  改动前: recall=%.2f faithfulness=%.2f%n",
                before.contextRecall(), before.faithfulness());
        System.out.printf("  改动后: recall=%.2f faithfulness=%.2f%n",
                after.contextRecall(), after.faithfulness());
        System.out.println("  注意：答案一个字没改，faithfulness 也回升了——检索补齐后，同一句话才重新「有据」。");
        System.out.println("  所以「改了检索却只有 recall 动」的预期是错的：答案固定时，faithfulness 会跟着动。");
    }

    private static void print(String name, RagMetrics.Scores scores) {
        System.out.printf("  %-14s %s%n", name, RagMetrics.line(scores));
    }
}
