package com.example.servicedesk.llm;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.servicedesk.devtools.MockLlmServer;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 1.3b 的验收：分词器比土办法准、按 token 截断不超限、截断能被识别。
 *
 * <p>注意：这里不断言"中文一定是 N 个 token"——词表升级会变。
 * 断言的是**关系**（真分词结果与土办法不同、截断后不超过上限），这类断言不会因为词表更新而红。
 */
class TokensTest {

    private static final String CHINESE = "重置 VPN 密码分三步：登录门户、选择重置凭据、手机验证码确认。";

    private static MockLlmServer server;
    private static RawLlmClient client;

    @BeforeAll
    static void startServer() throws Exception {
        server = MockLlmServer.start(0);
        client = new RawLlmClient(server.baseUrl(), "mock-chat", "mock-key-not-needed",
                Duration.ofSeconds(5), 2.0, 8.0);
    }

    @AfterAll
    static void stopServer() {
        server.close();
    }

    @Test
    @DisplayName("真分词器与土办法结论不同：中文上土办法明显高估")
    void realTokenizerDiffersFromNaive() {
        assertThat(Tokens.encodingName()).isNotBlank();
        assertThat(Tokens.count(CHINESE)).isPositive();
        assertThat(Tokens.count(CHINESE)).isLessThan(Tokens.naiveCount(CHINESE));
        assertThat(Tokens.naiveErrorPercent(CHINESE)).isGreaterThan(10.0);
    }

    @Test
    @DisplayName("按 token 截断：结果永远不超过上限，且不超限时原样返回")
    void truncateRespectsLimit() {
        String longText = CHINESE + CHINESE + CHINESE;
        int full = Tokens.count(longText);

        for (int max : new int[] {10, 40, full - 1}) {
            String cut = Tokens.truncate(longText, max);
            assertThat(Tokens.count(cut)).isLessThanOrEqualTo(max);
        }

        assertThat(Tokens.truncate(longText, full + 100)).isEqualTo(longText);
        assertThat(Tokens.truncate(longText, 0)).isEmpty();
    }

    @Test
    @DisplayName("max_tokens 太小：finish_reason=length，内容被腰斩，接口不报错")
    void maxTokensMarksTruncation() {
        RawLlmClient.ChatResult full = client.complete("VPN 密码忘了怎么办？");
        RawLlmClient.ChatResult limited = client.complete("VPN 密码忘了怎么办？",
                RawLlmClient.Sampling.defaults().withMaxTokens(20));

        assertThat(full.truncated()).isFalse();
        assertThat(full.finishReason()).isEqualTo("stop");

        assertThat(limited.truncated()).isTrue();
        assertThat(limited.finishReason()).isEqualTo("length");
        assertThat(limited.content().length()).isLessThan(full.content().length());
    }

    @Test
    @DisplayName("stop 序列：内容停在标记之前，且不含该标记")
    void stopSequenceStopsBeforeMarker() {
        RawLlmClient.ChatResult stopped = client.complete("VPN 密码忘了怎么办？",
                RawLlmClient.Sampling.defaults().withStop(List.of("。")));

        assertThat(stopped.content()).doesNotContain("。");
        assertThat(stopped.finishReason()).isEqualTo("stop");
        assertThat(stopped.content()).isNotEmpty();
    }

    @Test
    @DisplayName("流式也能拿到 finish_reason（截断在流式下同样可识别）")
    void streamExposesFinishReason() {
        StringBuilder seen = new StringBuilder();
        RawLlmClient.ChatResult streamed = client.stream("VPN 密码忘了怎么办？",
                RawLlmClient.Sampling.defaults().withMaxTokens(20), seen::append);

        assertThat(streamed.finishReason()).isEqualTo("length");
        assertThat(streamed.truncated()).isTrue();
        assertThat(seen.toString()).isEqualTo(streamed.content());
    }

    @Test
    @DisplayName("请求体里能看到全部采样参数")
    void requestBodyCarriesSampling() {
        String body = client.requestBodyPreview("你好",
                RawLlmClient.Sampling.defaults().withMaxTokens(20).withSeed(42).withStop(List.of("。")));

        assertThat(body).contains("\"max_tokens\":20");
        assertThat(body).contains("\"seed\":42");
        assertThat(body).contains("\"stop\":[\"。\"]");
        assertThat(body).contains("\"temperature\":0.2");
    }
}
