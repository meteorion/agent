package com.example.servicedesk.devtools;

import com.example.servicedesk.llm.RawLlmClient;
import com.example.servicedesk.llm.Tokens;
import java.time.Duration;
import java.util.List;

/**
 * 1.3b 的命令行演示：真实分词器、token 校准、按 token 截断、采样参数的效果。
 */
public final class TokensDemo {

    private static final String ENGLISH = "The VPN password reset flow has three steps.";
    private static final String CHINESE = "重置 VPN 密码分三步：登录门户、选择重置凭据、手机验证码确认。";
    private static final String MIXED = "调用 /v1/chat/completions 时传 stream=true，返回 text/event-stream。";

    private TokensDemo() {
    }

    public static void main(String[] args) throws Exception {
        System.out.println("=== ① 分词器 ===");
        System.out.println("词表: " + Tokens.encodingName() + "（不同模型的词表不同，token 数也不同）");

        System.out.println();
        System.out.println("=== ② 土办法 vs 真分词器 ===");
        System.out.printf("%-6s %-6s %-8s %-8s %-8s%n", "类型", "字符数", "土办法", "真分词器", "土办法误差");
        report("英文", ENGLISH);
        report("中文", CHINESE);
        report("混合", MIXED);

        System.out.println();
        System.out.println("=== ③ 按 40 token 截断 ===");
        String longText = CHINESE + "如果第二步提示无权限，请让主管在 IAM 里给你开通 vpn-reset 角色。"
                + "重置完成后建议立即测试一次连接，确认不再提示凭据过期。";
        System.out.printf("原文     : %d 字符 / %d tokens%n", longText.length(), Tokens.count(longText));
        String cut = Tokens.truncate(longText, 40);
        System.out.printf("截断后   : %d 字符 / %d tokens%n", cut.length(), Tokens.count(cut));
        System.out.println("截断后末尾: " + cut.substring(Math.max(0, cut.length() - 12)));
        System.out.println("⚠️ 注意末尾是否停在词/句中间——这就是「按 token 截断」的真实样子。");

        try (MockLlmServer server = MockLlmServer.start(0)) {
            RawLlmClient client = new RawLlmClient(server.baseUrl(), "mock-chat", "mock-key-not-needed",
                    Duration.ofSeconds(5), 2.0, 8.0);

            RawLlmClient.Sampling tightMax = RawLlmClient.Sampling.defaults()
                    .withMaxTokens(20)
                    .withSeed(42);

            RawLlmClient.Sampling withStop = RawLlmClient.Sampling.defaults()
                    .withStop(List.of("。"));

            System.out.println();
            System.out.println("=== ④ 采样参数确实发出去 ===");
            System.out.println(client.requestBodyPreview("VPN 密码忘了怎么办？", tightMax));

            System.out.println();
            System.out.println("=== ⑤ max_tokens=20：回答被腰斩，但接口不报错 ===");
            RawLlmClient.ChatResult full = client.complete("VPN 密码忘了怎么办？");
            RawLlmClient.ChatResult limited = client.complete("VPN 密码忘了怎么办？", tightMax);

            System.out.printf("完整回答 : %d tokens（土办法口径）, finish_reason=%s, truncated=%s%n",
                    full.completionTokens(), full.finishReason(), full.truncated());
            System.out.println("完整内容 : " + full.content());

            System.out.printf("受限回答 : %d tokens（土办法口径）, finish_reason=%s, truncated=%s%n",
                    limited.completionTokens(), limited.finishReason(), limited.truncated());
            System.out.println("受限内容 : " + limited.content());
            System.out.printf("内容缩短 : %d%%（用户看到的东西少了这么多）%n",
                    (100 - limited.content().length() * 100 / Math.max(1, full.content().length())));

            System.out.println();
            System.out.println("=== ⑥ stop=[\"。\"]：模型在句号前自己停住 ===");
            RawLlmClient.ChatResult stopped = client.complete("VPN 密码忘了怎么办？", withStop);
            System.out.printf("finish_reason=%s, 内容长度=%d, 含句号=%s%n",
                    stopped.finishReason(), stopped.content().length(), stopped.content().contains("。"));
            System.out.println("停在 : " + stopped.content());

            System.out.println();
            System.out.println("=== ⑦ 流式下同样能拿到 finish_reason ===");
            RawLlmClient.ChatResult streamed = client.stream("VPN 密码忘了怎么办？", tightMax, piece -> { });
            System.out.printf("流式受限 : %d tokens, finish_reason=%s, truncated=%s%n",
                    streamed.completionTokens(), streamed.finishReason(), streamed.truncated());

            System.out.println();
            System.out.println("=== ⑧ 回到 1.3 的账：89 token 到底是多少 ===");
            System.out.printf("1.3 报的 89 是土办法；真分词器算完整回答 = %d tokens%n",
                    Tokens.count(MockLlmServer.CANNED_ANSWER));
            System.out.printf("所以 1.3 那次调用真实费用应为 ¥%.6f（而非 ¥0.000730）%n",
                    (9 * 2.0 + Tokens.count(MockLlmServer.CANNED_ANSWER) * 8.0) / 1_000_000.0);
        }
    }

    private static void report(String label, String text) {
        int real = Tokens.count(text);
        System.out.printf("%-6s %-8d %-10d %-10d %+.1f%%%n",
                label, text.length(), Tokens.naiveCount(text), real,
                Tokens.naiveErrorPercent(text));
    }
}
