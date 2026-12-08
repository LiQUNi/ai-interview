package com.aiinterview.aiinterviewsystem.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 基础 CORS 配置。
 *
 * 开发时前端经 Vite 代理访问后端（不跨域）；本配置用于前端独立部署 / 预览场景。
 * 当前无登录认证体系，放开来源与方法；后续引入 JWT 时再收紧来源白名单。
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/**")
                .allowedOriginPatterns("*")
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .maxAge(3600);
    }

}
