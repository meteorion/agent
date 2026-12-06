package com.example.servicedesk.mcp;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** HTTP 端的小客户端封装，供演示与测试复用。 */
public final class McpHttpClient {

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    public record Reply(int status, String body, boolean hasSessionHeader) {
        public boolean ok() {
            return status == 200 && !body.contains("\"error\"");
        }
    }

    public Reply post(String baseUrl, String jsonBody) {
        return postWithToken(baseUrl, jsonBody, null);
    }

    /** 带 bearer token 的调用；token 为空则不带 Authorization 头（= 匿名）。 */
    public Reply postWithToken(String baseUrl, String jsonBody, String token) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
        if (token != null && !token.isBlank()) {
            builder.header("Authorization", "Bearer " + token);
        }
        HttpRequest request = builder.build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new Reply(response.statusCode(), response.body(),
                    response.headers().firstValue("Mcp-Session-Id").isPresent());
        } catch (IOException e) {
            throw new IllegalStateException("HTTP 调用失败: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("HTTP 调用被中断", e);
        }
    }
}
