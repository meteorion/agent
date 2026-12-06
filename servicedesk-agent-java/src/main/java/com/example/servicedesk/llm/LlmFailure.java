package com.example.servicedesk.llm;

/**
 * 调用失败的三种命运。用 sealed 的目的是：**别的地方 switch 它时，编译器能保证你处理了全部分支**。
 *
 * <p>三类的区别不是"严不严重"，而是**谁来处理**：
 * <ul>
 *   <li>{@link Retryable}：机器能自己解决——等一会儿再试；</li>
 *   <li>{@link NeedsHuman}：机器不该再试——要人去看账单/合规/配置；</li>
 *   <li>{@link Fatal}：代码或调用方式错了——重试一万次也是同样的错。</li>
 * </ul>
 */
public sealed abstract class LlmFailure extends RuntimeException
        permits LlmFailure.Retryable, LlmFailure.NeedsHuman, LlmFailure.Fatal {

    private final int statusCode;

    private LlmFailure(String message, int statusCode, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
    }

    public int statusCode() {
        return statusCode;
    }

    /** 值越大越该由人来处理；用于日志分级与告警路由。 */
    public abstract int severity();

    /** 机器可以自己再试一次。429 / 5xx / 超时都归这里。 */
    public static final class Retryable extends LlmFailure {
        public Retryable(String message, int statusCode, Throwable cause) {
            super(message, statusCode, cause);
        }

        @Override
        public int severity() {
            return 1;
        }
    }

    /** 需要人：配额耗尽、合规拦截、配置缺失——重试只会继续烧钱。 */
    public static final class NeedsHuman extends LlmFailure {
        public NeedsHuman(String message, int statusCode, Throwable cause) {
            super(message, statusCode, cause);
        }

        @Override
        public int severity() {
            return 2;
        }
    }

    /** 不该重试：鉴权错、请求体错、模型名不存在。 */
    public static final class Fatal extends LlmFailure {
        public Fatal(String message, int statusCode, Throwable cause) {
            super(message, statusCode, cause);
        }

        @Override
        public int severity() {
            return 3;
        }
    }

    /**
     * 状态码 → 命运。这张表是本节的核心：**每个分支都能说出为什么不重试**。
     *
     * @param statusCode -1 表示没拿到状态码（连接失败、超时、被中断）
     */
    public static LlmFailure from(int statusCode, String message, Throwable cause) {
        return switch (statusCode) {
            case -1 -> new Retryable("网络层失败（连接/超时/中断）: " + message, statusCode, cause);
            case 408, 425, 429 -> new Retryable("限流或请求超时: " + message, statusCode, cause);
            case 500, 502, 503, 504 -> new Retryable("服务端暂时不可用: " + message, statusCode, cause);
            case 402 -> new NeedsHuman("账户余额/配额问题，需要人工处理: " + message, statusCode, cause);
            case 451 -> new NeedsHuman("内容被合规策略拦截，需要人工复核: " + message, statusCode, cause);
            case 401, 403 -> new Fatal("鉴权失败，重试无用: " + message, statusCode, cause);
            case 400, 404, 409, 422 -> new Fatal("请求本身不合法: " + message, statusCode, cause);
            default -> statusCode >= 500
                    ? new Retryable("未知 5xx: " + message, statusCode, cause)
                    : new Fatal("未知 4xx/其他: " + message, statusCode, cause);
        };
    }
}
