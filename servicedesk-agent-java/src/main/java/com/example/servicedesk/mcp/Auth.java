package com.example.servicedesk.mcp;

import java.util.Map;
import java.util.Set;

/**
 * 最小可用的 OAuth 2.0 形状：bearer token → 身份 → 作用域。
 *
 * <p>"最小"体现在：不做签名校验、不做过期、不做 token 交换。它要教的是**分层**：
 * <b>认不出你 → 401；认出了但作用域不够 → 403</b>。客户端据此决定"重新授权"还是"换个 token"。
 */
public final class Auth {

    /** 常用作用域。真实系统里按工具粒度拆，别只分"读写"。 */
    public static final String ASSET_READ = "asset:read";
    public static final String PERMISSION_READ = "permission:read";
    public static final String TICKET_WRITE = "ticket:write";

    /** 一个通过认证的调用者。 */
    public record Identity(String name, Set<String> scopes) {
        public boolean authenticated() {
            return !"unauthenticated".equals(name);
        }

        public boolean hasScope(String scope) {
            return scopes.contains(scope) || scopes.contains("*");
        }
    }

    private final Map<String, Identity> tokens;

    public Auth(Map<String, Identity> tokens) {
        this.tokens = Map.copyOf(tokens);
    }

    /** 演示用的三档：匿名只读、只读 token、开发全权 token。 */
    public static Auth demo() {
        return new Auth(Map.of(
                // 空 token = 匿名：只保留只读能力（2.5 的 query_asset 因此仍可用）
                "", new Identity("anonymous", Set.of(ASSET_READ, PERMISSION_READ)),
                "readonly-token", new Identity("audit-bot", Set.of(ASSET_READ, PERMISSION_READ)),
                "dev-token", new Identity("dev", Set.of("*"))));
    }

    /**
     * 未知 token 返回"未认证"，**不要**降级成匿名。
     *
     * <p>因为"拼错一个字母"和"没带 token"是两件事：前者应该让你去修配置，
     * 后者可能是公开页面的正常访问。混为一谈，会让鉴权 bug 变得静默。
     */
    public Identity authenticate(String token) {
        String key = token == null ? "" : token.strip();
        Identity identity = tokens.get(key);
        return identity == null ? new Identity("unauthenticated", Set.of()) : identity;
    }
}
