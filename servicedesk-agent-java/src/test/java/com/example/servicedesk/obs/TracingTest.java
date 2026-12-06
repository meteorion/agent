package com.example.servicedesk.obs;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 5.5 的验收：traceparent 可解析/可派生/跨跳保持 traceId，非法头被丢弃。
 */
class TracingTest {

    @Test
    @DisplayName("生成 → 解析 → 再格式化：往返一致")
    void roundTrip() {
        Tracing.TraceContext root = Tracing.newTrace();

        Tracing.TraceContext parsed = Tracing.parse(root.header()).orElseThrow();

        assertThat(parsed.traceId()).isEqualTo(root.traceId());
        assertThat(parsed.spanId()).isEqualTo(root.spanId());
        assertThat(parsed.header()).isEqualTo(root.header());
    }

    @Test
    @DisplayName("子 span：traceId 不变、spanId 新建")
    void childKeepsTraceAndChangesSpan() {
        Tracing.TraceContext root = Tracing.newTrace();

        Tracing.TraceContext child = root.child();

        assertThat(child.traceId()).isEqualTo(root.traceId());
        assertThat(child.spanId()).isNotEqualTo(root.spanId());
        assertThat(child.spanId()).hasSize(16);
    }

    @Test
    @DisplayName("非法头一律丢弃：版本错、长度错、全零 traceId、非 hex")
    void invalidHeadersAreDropped() {
        assertThat(Tracing.parse(null)).isEmpty();
        assertThat(Tracing.parse("")).isEmpty();
        assertThat(Tracing.parse("00-abc-def-01")).isEmpty();
        assertThat(Tracing.parse("ff-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01")).isEmpty();
        assertThat(Tracing.parse("00-00000000000000000000000000000000-00f067aa0ba902b7-01")).isEmpty();
        assertThat(Tracing.parse("zz-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01")).isEmpty();
    }

    @Test
    @DisplayName("合法头能被解析（对照上面的非法用例）")
    void validHeaderParses() {
        Tracing.TraceContext ctx = Tracing.parse(
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01").orElseThrow();

        assertThat(ctx.traceId()).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
        assertThat(ctx.spanId()).isEqualTo("00f067aa0ba902b7");
        assertThat(ctx.flags()).isEqualTo(1);
    }

    @Test
    @DisplayName("Tracer：四段 span 共享同一 traceId，总耗时 ≥ 最长一段")
    void tracerKeepsOneTrace() {
        Tracing.Tracer tracer = new Tracing.Tracer();
        Tracing.TraceContext root = Tracing.newTrace();

        for (String stage : new String[] {"retrieve", "llm", "tool"}) {
            tracer.span(stage, root.child(), () -> {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return stage;
            });
        }

        assertThat(tracer.spans()).hasSize(3);
        assertThat(tracer.sameTrace()).isTrue();
        assertThat(tracer.totalMillis()).isGreaterThanOrEqualTo(25);
    }
}
