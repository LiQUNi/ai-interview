package com.aiinterview.aiinterviewsystem.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;

/**
 * 为 AI 模型 HTTP 调用提供带超时的 RestClient.Builder。
 * Spring AI 的 DeepSeek 自动配置通过 ObjectProvider 使用该 Builder，
 * 避免模型调用在无超时保护下无限挂起。
 */
@Configuration
public class AiRestClientConfig {

    @Bean
    public RestClient.Builder restClientBuilder() {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(10));
        requestFactory.setReadTimeout(Duration.ofSeconds(120));
        return RestClient.builder().requestFactory(requestFactory);
    }

}
