package com.example.servicedesk.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.servicedesk.ServicedeskApplication;
import java.math.BigDecimal;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * 1.1 的两条验收：配置能绑上；配错能在启动时拦住。
 *
 * <p>第二条（故意改坏它）是本节的作业基础：把 max-tokens 改成 0，看应用怎么死。
 */
@SpringBootTest
class AppPropertiesBindingTest {

    @Autowired
    private AppProperties props;

    @Test
    @DisplayName("application.yml 能被绑成强类型对象")
    void bindsApplicationYaml() {
        assertThat(props.name()).isEqualTo("企业IT工单智能体");
        assertThat(props.model().provider()).isEqualTo("mock");
        assertThat(props.model().maxTokens()).isEqualTo(1024);
        assertThat(props.timeout()).isEqualTo(Duration.ofSeconds(30));
        assertThat(props.maxRetries()).isEqualTo(3);
        assertThat(props.budget().dailyCny()).isEqualByComparingTo(new BigDecimal("5.00"));
    }

    @Test
    @DisplayName("max-tokens 配成 0 时，启动直接失败并指出是哪个键")
    void rejectsOutOfRangeMaxTokens() {
        // 注意：不能用 .properties(...)，它是最低优先级的默认值，会被 application.yml 盖掉。
        // 命令行参数优先级最高，正好用来演示"配置被谁盖住了"。
        // 断言用 hasStackTraceContaining：最外层是 UnsatisfiedDependencyException，
        // 真正的 BindValidationException 在 cause 链里。
        assertThatThrownBy(() -> new SpringApplicationBuilder(ServicedeskApplication.class)
                .run("--servicedesk.model.max-tokens=0", "--spring.main.banner-mode=off")
                .close())
                .hasStackTraceContaining("max-tokens")
                .hasStackTraceContaining("至少为 1");
    }
}
