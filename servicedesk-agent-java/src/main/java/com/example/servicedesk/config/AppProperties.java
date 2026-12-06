package com.example.servicedesk.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 全项目唯一的配置入口。
 *
 * <p>用 {@code record} 而不是一堆 getter/setter：配置是只读的，构造后不该再变。
 * 字段名决定 yaml 键名（kebab-case）：{@code maxRetries} ↔ {@code max-retries}。
 *
 * <p>{@code @Validated} + 约束注解 = 配错就在启动时炸，而不是等到线上第一次调用。
 */
@Validated
@ConfigurationProperties(prefix = "servicedesk")
public record AppProperties(

        @NotBlank(message = "servicedesk.name 不能为空")
        String name,

        @NotNull(message = "servicedesk.model 整段缺失")
        @Valid
        Model model,

        @NotNull(message = "servicedesk.timeout 缺失")
        Duration timeout,

        @Min(value = 0, message = "servicedesk.max-retries 不能为负")
        int maxRetries,

        @NotNull(message = "servicedesk.budget 整段缺失")
        @Valid
        Budget budget) {

    /** 模型相关配置。provider 决定后面接哪家，maxTokens 是单次输出的硬上限。 */
    public record Model(
            @NotBlank(message = "servicedesk.model.provider 不能为空")
            String provider,

            @NotBlank(message = "servicedesk.model.name 不能为空")
            String name,

            @Min(value = 1, message = "servicedesk.model.max-tokens 至少为 1")
            int maxTokens) {
    }

    /** 成本相关配置。BigDecimal 而不是 double：钱不能用二进制浮点。 */
    public record Budget(
            @DecimalMin(value = "0.0", message = "单次预算不能为负")
            BigDecimal perRequestCny,

            @DecimalMin(value = "0.0", message = "每日预算不能为负")
            BigDecimal dailyCny) {
    }

    /** 自定义约束：超时为 0 或负数时，一调用就必然抛错，不如启动就拦。 */
    @AssertTrue(message = "servicedesk.timeout 必须大于 0（例如 30s）")
    public boolean isTimeoutSane() {
        return timeout != null && !timeout.isZero() && !timeout.isNegative();
    }
}
