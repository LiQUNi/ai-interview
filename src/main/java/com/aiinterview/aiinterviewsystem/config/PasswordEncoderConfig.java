package com.aiinterview.aiinterviewsystem.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * 密码加密配置：
 * 注册时密码经 BCrypt 加密后入库，数据库中不出现明文密码。
 * 仅引入 spring-security-crypto 提供 BCrypt 能力，不引入 Spring Security 过滤链。
 */
@Configuration
public class PasswordEncoderConfig {

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

}
