package com.dimension.codeassistant.eval;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Task 6：显式注册 {@link EvalGateProperties} 绑定与 {@link EvalGate} Bean。
 * 用 {@code @EnableConfigurationProperties} 而非依赖隐式扫描，保证上下文加载确定。
 */
@Configuration
@EnableConfigurationProperties(EvalGateProperties.class)
public class EvalAutoConfiguration {

    @Bean
    public EvalGate evalGate(EvalGateProperties properties) {
        return new EvalGate(properties.getBaseline());
    }
}
