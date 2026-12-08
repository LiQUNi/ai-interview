package com.aiinterview.aiinterviewsystem.support;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

import javax.sql.DataSource;

/**
 * 测试库隔离守卫的自动配置：通过 {@code META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports}
 * 对所有 {@code @SpringBootTest} 生效（与 {@link TestSecurityAutoConfiguration} 同一机制）。
 *
 * 守卫在上下文启动期执行，命中非白名单数据库时抛出异常使上下文启动失败，
 * 因此不存在"测试跑完才发现连错库"的可能。
 */
@AutoConfiguration
public class DatabaseIsolationAutoConfiguration {

    @Bean
    public DatabaseIsolationGuard databaseIsolationGuard(DataSource dataSource, Environment environment) {
        return new DatabaseIsolationGuard(dataSource, environment);
    }

}
