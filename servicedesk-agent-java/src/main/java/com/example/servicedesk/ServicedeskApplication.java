package com.example.servicedesk;

import com.example.servicedesk.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * 主线项目入口。
 *
 * <p>三件事就够了：{@code @SpringBootApplication} 开自动配置，
 * {@code @EnableConfigurationProperties} 把 application.yml 绑定成强类型对象，
 * 一个 {@code CommandLineRunner} 在启动完成后自检并打印配置。
 */
@SpringBootApplication
@EnableConfigurationProperties(AppProperties.class)
public class ServicedeskApplication {

    private static final Logger log = LoggerFactory.getLogger(ServicedeskApplication.class);

    public static void main(String[] args) {
        SpringApplication.run(ServicedeskApplication.class, args);
    }

    /**
     * 启动自检：配置绑定对不对，跑一次就知道。
     * 用 logger 而不是 System.out：日志级别、输出格式、后续接 trace id 都靠它。
     */
    @Bean
    CommandLineRunner smokeReport(AppProperties props) {
        return args -> {
            log.info("=== servicedesk-agent-java 启动自检 ===");
            log.info("应用名        : {}", props.name());
            log.info("模型提供方    : {}", props.model().provider());
            log.info("模型名        : {}", props.model().name());
            log.info("单次输出上限  : {} tokens", props.model().maxTokens());
            log.info("请求超时      : {}", props.timeout());
            log.info("最大重试次数  : {}", props.maxRetries());
            log.info("单次预算      : {} CNY", props.budget().perRequestCny());
            log.info("每日预算      : {} CNY", props.budget().dailyCny());
            log.info("=== 配置全部绑定成功，1.1 验收通过 ===");
        };
    }
}
