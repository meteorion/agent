package com.example.servicedesk.devtools;

import com.example.servicedesk.obs.Tracing;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

/**
 * 5.5 的演示：一次请求跨四段（检索 → 模型 → 工具 → 回写），
 * 并通过一次**真实 HTTP 跳转**证明 traceparent 能跨进程传递。
 */
public final class TracingDemo {

    private TracingDemo() {
    }

    public static void main(String[] args) throws Exception {
        Tracing.Tracer tracer = new Tracing.Tracer();
        Tracing.TraceContext root = Tracing.newTrace();
        System.out.println("入口 traceparent: " + root.header());

        // 四段：每段用不同 spanId，traceId 不变
        tracer.span("retrieve", root.child(), () -> {
            sleep(80);
            return "2 chunks";
        });
        tracer.span("llm", root.child(), () -> {
            sleep(220);
            return "answer";
        });
        tracer.span("tool", root.child(), () -> {
            sleep(120);
            return "permission ok";
        });
        tracer.span("writeback", root.child(), () -> {
            sleep(30);
            return "ok";
        });

        System.out.println();
        System.out.println("=== 时间线 ===");
        long total = tracer.totalMillis();
        for (Tracing.Span span : tracer.spans()) {
            double pct = total == 0 ? 0 : (double) span.millis() / total * 100;
            System.out.printf("  %-10s %4dms %5.1f%%  span=%s%n",
                    span.name(), span.millis(), pct, span.spanId());
        }
        System.out.printf("  总计 %dms，同一条链路: %s%n", total, tracer.sameTrace());

        System.out.println();
        System.out.println("=== 跨进程传递（真实 HTTP 一跳）===");
        try (EchoServer echo = EchoServer.start()) {
            Tracing.TraceContext child = root.child();
            String received = echo.call(child.header());
            System.out.println("  发出: " + child.header());
            System.out.println("  收到: " + received);
            System.out.println("  traceId 一致: " + received.contains(root.traceId()));
        }

        System.out.println();
        System.out.println("=== 非法头：丢弃而不猜 ===");
        List<String> bad = List.of("", "00-abc-def-01", "ff-" + root.traceId() + "-" + root.spanId() + "-01",
                "00-00000000000000000000000000000000-" + root.spanId() + "-01");
        for (String header : bad) {
            System.out.printf("  %-46s 解析结果=%s%n", "\"" + header + "\"", Tracing.parse(header).isPresent());
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 只做一件事：把收到的 traceparent 原样回显。 */
    static final class EchoServer implements AutoCloseable {
        private final HttpServer server;

        private EchoServer(HttpServer server) {
            this.server = server;
        }

        static EchoServer start() throws Exception {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/echo", exchange -> {
                String header = exchange.getRequestHeaders().getFirst("traceparent");
                byte[] body = (header == null ? "" : header).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                try (var out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.start();
            return new EchoServer(server);
        }

        String call(String traceparent) throws Exception {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/echo";
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(3))
                    .header("traceparent", traceparent)
                    .GET().build();
            return HttpClient.newHttpClient()
                    .send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)).body();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
