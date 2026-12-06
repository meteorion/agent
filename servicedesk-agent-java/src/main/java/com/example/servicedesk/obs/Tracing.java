package com.example.servicedesk.obs;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 5.5：W3C traceparent 的最小实现。
 *
 * <p>格式：`00-<32 hex trace-id>-<16 hex span-id>-<2 hex flags>`。
 * 三个必须守住的规则：
 * <ol>
 *   <li><b>traceId 全链路不变</b>——否则串不起来；</li>
 *   <li><b>spanId 每跳新建</b>——否则分不清是哪一段；</li>
 *   <li><b>非法头要丢弃而不是猜</b>——猜错会污染整条链路。</li>
 * </ol>
 */
public final class Tracing {

    /** 解析后的上下文。 */
    public record TraceContext(String traceId, String spanId, int flags) {

        public String header() {
            return "00-" + traceId + "-" + spanId + "-" + String.format(Locale.ROOT, "%02x", flags);
        }

        /** 派生下一跳：traceId 不变，spanId 新建。 */
        public TraceContext child() {
            return new TraceContext(traceId, newSpanId(), flags);
        }
    }

    /** 一个被记录的 span。 */
    public record Span(String name, String traceId, String spanId, long startNanos, long endNanos) {
        public long millis() {
            return Duration.ofNanos(endNanos - startNanos).toMillis();
        }
    }

    /** 简易 tracer：进程内收集 span，便于打印时间线。 */
    public static final class Tracer {
        private final List<Span> spans = new ArrayList<>();

        public <T> T span(String name, TraceContext ctx, java.util.function.Supplier<T> body) {
            long start = System.nanoTime();
            try {
                return body.get();
            } finally {
                spans.add(new Span(name, ctx.traceId(), ctx.spanId(), start, System.nanoTime()));
            }
        }

        public List<Span> spans() {
            return List.copyOf(spans);
        }

        public long totalMillis() {
            if (spans.isEmpty()) {
                return 0;
            }
            long start = spans.stream().mapToLong(Span::startNanos).min().orElse(0);
            long end = spans.stream().mapToLong(Span::endNanos).max().orElse(0);
            return Duration.ofNanos(end - start).toMillis();
        }

        public boolean sameTrace() {
            return spans.stream().map(Span::traceId).distinct().count() <= 1;
        }
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private Tracing() {
    }

    /** 新建一条链路（入口生成）。 */
    public static TraceContext newTrace() {
        return new TraceContext(randomHex(16), newSpanId(), 1);
    }

    /** 解析 traceparent；非法返回 empty（**不要猜**）。 */
    public static Optional<TraceContext> parse(String header) {
        if (header == null) {
            return Optional.empty();
        }
        String[] parts = header.strip().split("-");
        if (parts.length != 4) {
            return Optional.empty();
        }
        String version = parts[0];
        String traceId = parts[1];
        String spanId = parts[2];
        if (!"00".equals(version) || traceId.length() != 32 || spanId.length() != 16) {
            return Optional.empty();
        }
        if (!isHex(traceId) || !isHex(spanId) || traceId.chars().allMatch(c -> c == '0')) {
            return Optional.empty();
        }
        try {
            int flags = Integer.parseInt(parts[3], 16);
            return Optional.of(new TraceContext(traceId, spanId, flags));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static boolean isHex(String value) {
        return value.chars().allMatch(c -> Character.digit(c, 16) >= 0);
    }

    private static String randomHex(int bytes) {
        byte[] buffer = new byte[bytes];
        RANDOM.nextBytes(buffer);
        return HexFormat.of().formatHex(buffer);
    }

    private static String newSpanId() {
        return randomHex(8);
    }
}
