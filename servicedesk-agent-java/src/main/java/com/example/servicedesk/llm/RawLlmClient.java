package com.example.servicedesk.llm;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 不借任何 SDK 的 LLM 客户端：自己拼 JSON、自己发 HTTP、自己解 SSE。
 *
 * <p>为什么值得这么折腾一遍？因为后面无论换成 Spring AI 还是别家 SDK，
 * 你看到的所有"魔法"最终都落在三个东西上：一段 JSON、一次 POST、一串 `data: ` 行。
 * 不知道这三件事，出问题时你只能猜。
 */
public final class RawLlmClient {

    /** 一次调用的结果：内容 + 用量 + 耗时 + 花的钱 + 为什么结束。 */
    public record ChatResult(
            String content,
            int promptTokens,
            int completionTokens,
            long elapsedMillis,
            double costCny,
            boolean streamed,
            String finishReason) {

        /** 被 max_tokens 截断。这是"回答看起来正常、其实少了半句"的唯一可靠信号。 */
        public boolean truncated() {
            return "length".equals(finishReason);
        }
    }

    /**
     * 采样参数。默认值不是随便定的：
     * temperature 0.2 偏确定性（工单答复不需要创意），maxTokens 1024 给足但不上天。
     */
    public record Sampling(
            double temperature,
            double topP,
            int maxTokens,
            Integer seed,
            java.util.List<String> stop) {

        public static Sampling defaults() {
            return new Sampling(0.2, 1.0, 1024, null, java.util.List.of());
        }

        public Sampling withMaxTokens(int value) {
            return new Sampling(temperature, topP, value, seed, stop);
        }

        public Sampling withSeed(int value) {
            return new Sampling(temperature, topP, maxTokens, value, stop);
        }

        public Sampling withStop(java.util.List<String> value) {
            return new Sampling(temperature, topP, maxTokens, seed, value);
        }
    }

    /** 调用失败的统一出口。1.5 会把它拆成"可重试 / 需人工 / 直接失败"三类。 */
    public static final class LlmCallException extends RuntimeException {
        private final int statusCode;

        public LlmCallException(String message, int statusCode, Throwable cause) {
            super(message, cause);
            this.statusCode = statusCode;
        }

        public int statusCode() {
            return statusCode;
        }
    }

    private static final Pattern CONTENT = Pattern.compile("\"content\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern PROMPT_TOKENS = Pattern.compile("\"prompt_tokens\"\\s*:\\s*(\\d+)");
    private static final Pattern COMPLETION_TOKENS = Pattern.compile("\"completion_tokens\"\\s*:\\s*(\\d+)");
    private static final Pattern FINISH_REASON = Pattern.compile("\"finish_reason\"\\s*:\\s*\"([^\"]*)\"");

    private final HttpClient http;
    private final String baseUrl;
    private final String model;
    private final String apiKey;
    private final Duration timeout;
    private final double inputPricePerMillion;
    private final double outputPricePerMillion;

    public RawLlmClient(String baseUrl, String model, String apiKey, Duration timeout,
                        double inputPricePerMillion, double outputPricePerMillion) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.model = model;
        this.apiKey = apiKey;
        this.timeout = timeout;
        this.inputPricePerMillion = inputPricePerMillion;
        this.outputPricePerMillion = outputPricePerMillion;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build();
    }

    /** 非流式：一次拿到完整回答（用默认采样参数）。 */
    public ChatResult complete(String prompt) {
        return complete(prompt, Sampling.defaults());
    }

    /** 非流式：可以指定采样参数。 */
    public ChatResult complete(String prompt, Sampling sampling) {
        long start = System.nanoTime();
        HttpRequest request = newRequest(prompt, false, sampling);
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            ensureOk(response.statusCode(), response.body());
            String body = response.body();
            String content = findContent(body);
            int promptTokens = findInt(PROMPT_TOKENS, body, estimateTokens(prompt));
            int completionTokens = findInt(COMPLETION_TOKENS, body, estimateTokens(content));
            long elapsed = elapsedMillis(start);
            return new ChatResult(content, promptTokens, completionTokens, elapsed,
                    cost(promptTokens, completionTokens), false, findFinishReason(body));
        } catch (IOException e) {
            throw new LlmCallException("请求未完成（网络/超时）: " + e.getMessage(), -1, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmCallException("请求被中断", -1, e);
        }
    }

    /**
     * 流式：每收到一片就回调一次，调用方能立刻把字打到屏幕上。
     *
     * @param onToken 每片的回调；传 {@code null} 表示只关心最终汇总
     */
    public ChatResult stream(String prompt, Consumer<String> onToken) {
        return stream(prompt, Sampling.defaults(), onToken);
    }

    /**
     * 流式：每收到一片就回调一次，调用方能立刻把字打到屏幕上。
     *
     * @param onToken 每片的回调；传 {@code null} 表示只关心最终汇总
     */
    public ChatResult stream(String prompt, Sampling sampling, Consumer<String> onToken) {
        long start = System.nanoTime();
        HttpRequest request = newRequest(prompt, true, sampling);
        StringBuilder content = new StringBuilder();
        int[] tokens = {estimateTokens(prompt), 0};
        String[] finishReason = {"stop"};
        int status = -1;

        try (Stream<String> lines = sendStreaming(request)) {
            for (String line : (Iterable<String>) lines::iterator) {
                if (!line.startsWith("data: ")) {
                    continue;                       // 跳过空行、注释、event: 行
                }
                String payload = line.substring("data: ".length());
                if ("[DONE]".equals(payload)) {
                    break;
                }
                String piece = findContentOrEmpty(payload);
                if (!piece.isEmpty()) {
                    content.append(piece);
                    if (onToken != null) {
                        onToken.accept(piece);
                    }
                }
                tokens[1] = findInt(COMPLETION_TOKENS, payload, tokens[1]);
                tokens[0] = findInt(PROMPT_TOKENS, payload, tokens[0]);   // 最后一帧带 usage
                String reason = findFinishReason(payload);
                if (reason != null) {
                    finishReason[0] = reason;
                }
            }
        } catch (UncheckedIOException e) {
            throw new LlmCallException("流式读取中断: " + e.getMessage(), status, e.getCause());
        }

        long elapsed = elapsedMillis(start);
        return new ChatResult(content.toString(), tokens[0], tokens[1], elapsed,
                cost(tokens[0], tokens[1]), true, finishReason[0]);
    }

    /** 把 URL、头、体拼成一个请求。注意 stream 只是请求体里的一个布尔字段。 */
    private HttpRequest newRequest(String prompt, boolean stream, Sampling sampling) {
        return HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/v1/chat/completions"))
                .timeout(timeout)
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(buildBody(prompt, stream, sampling), StandardCharsets.UTF_8))
                .build();
    }

    /** 请求体的真实样子。"参数到底发出去没有"，打印它比猜快。 */
    public String requestBodyPreview(String prompt, Sampling sampling) {
        return buildBody(prompt, false, sampling);
    }

    /**
     * 手拼请求体。为什么参数要"按需出现"：缺省字段与"显式传默认值"在不同供应商眼里不是一回事，
     * 有的会把显式 seed 当作"要求确定性"，行为完全不同。
     */
    String buildBody(String prompt, boolean stream, Sampling sampling) {
        StringBuilder sb = new StringBuilder(160 + prompt.length());
        sb.append("{\"model\":\"").append(escape(model)).append("\",");
        sb.append("\"stream\":").append(stream).append(',');
        sb.append("\"temperature\":").append(sampling.temperature()).append(',');
        sb.append("\"top_p\":").append(sampling.topP()).append(',');
        sb.append("\"max_tokens\":").append(sampling.maxTokens()).append(',');
        if (sampling.seed() != null) {
            sb.append("\"seed\":").append(sampling.seed()).append(',');
        }
        if (!sampling.stop().isEmpty()) {
            sb.append("\"stop\":[");
            for (int i = 0; i < sampling.stop().size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append('"').append(escape(sampling.stop().get(i))).append('"');
            }
            sb.append("],");
        }
        sb.append("\"messages\":[{\"role\":\"user\",\"content\":\"").append(escape(prompt)).append("\"}]}");
        return sb.toString();
    }

    private Stream<String> sendStreaming(HttpRequest request) {
        try {
            HttpResponse<Stream<String>> response =
                    http.send(request, HttpResponse.BodyHandlers.ofLines());
            if (response.statusCode() != 200) {
                String text;
                try (Stream<String> body = response.body()) {
                    text = String.join("\n", (Iterable<String>) body::iterator);
                }
                throw new LlmCallException("HTTP " + response.statusCode() + ": " + abbreviate(text), response.statusCode(), null);
            }
            // ofLines() 是惰性的：这些行随数据到达逐个产出，不是等全部收完
            return response.body();
        } catch (IOException e) {
            throw new LlmCallException("建立流式连接失败: " + e.getMessage(), -1, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmCallException("流式请求被中断", -1, e);
        }
    }

    private static void ensureOk(int status, String body) {
        if (status != 200) {
            throw new LlmCallException("HTTP " + status + ": " + abbreviate(body), status, null);
        }
    }

    private static long elapsedMillis(long startNanos) {
        return Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
    }

    /**
     * 虚构单价：为了让算例可复现，这里固定 ¥2 / ¥8 每百万 token。
     * 它不是任何厂商的真实报价，换供应商时改这两个字段即可。
     */
    private double cost(int promptTokens, int completionTokens) {
        return (promptTokens * inputPricePerMillion + completionTokens * outputPricePerMillion) / 1_000_000.0;
    }

    /** 同 1.3b 会替换掉的粗估：ASCII 4 字符 1 token，非 ASCII 1 字符 1 token。 */
    static int estimateTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        double tokens = 0;
        for (int i = 0; i < text.length(); i++) {
            tokens += text.charAt(i) < 128 ? 0.25 : 1.0;
        }
        return Math.max(1, (int) Math.ceil(tokens));
    }

    private static String findContent(String body) {
        Matcher matcher = CONTENT.matcher(body);
        if (!matcher.find()) {
            throw new LlmCallException("响应里没有 content 字段，原文: " + abbreviate(body), 200, null);
        }
        return unescape(matcher.group(1));
    }

    private static String findContentOrEmpty(String payload) {
        Matcher matcher = CONTENT.matcher(payload);
        return matcher.find() ? unescape(matcher.group(1)) : "";
    }

    private static int findInt(Pattern pattern, String text, int fallback) {
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : fallback;
    }

    private static String findFinishReason(String text) {
        Matcher matcher = FINISH_REASON.matcher(text);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static String abbreviate(String text) {
        String flat = text.replaceAll("\\s+", " ").trim();
        return flat.length() <= 200 ? flat : flat.substring(0, 200) + "…";
    }

    static String escape(String raw) {
        StringBuilder sb = new StringBuilder(raw.length() + 16);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    static String unescape(String escaped) {
        StringBuilder sb = new StringBuilder(escaped.length());
        for (int i = 0; i < escaped.length(); i++) {
            char c = escaped.charAt(i);
            if (c != '\\' || i + 1 >= escaped.length()) {
                sb.append(c);
                continue;
            }
            char next = escaped.charAt(++i);
            switch (next) {
                case '"' -> sb.append('"');
                case '\\' -> sb.append('\\');
                case '/' -> sb.append('/');
                case 'n' -> sb.append('\n');
                case 'r' -> sb.append('\r');
                case 't' -> sb.append('\t');
                case 'b' -> sb.append('\b');
                case 'f' -> sb.append('\f');
                case 'u' -> {
                    if (i + 4 < escaped.length()) {
                        sb.append((char) Integer.parseInt(escaped.substring(i + 1, i + 5), 16));
                        i += 4;
                    }
                }
                default -> sb.append(next);
            }
        }
        return sb.toString();
    }
}
