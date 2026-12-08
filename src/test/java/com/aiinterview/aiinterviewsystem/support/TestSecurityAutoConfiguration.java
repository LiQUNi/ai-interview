package com.aiinterview.aiinterviewsystem.support;

import com.aiinterview.aiinterviewsystem.security.JwtTokenProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * 测试环境认证默认值：
 * 通过 AutoConfiguration.imports 对所有测试生效，为每个 MockMvc 请求默认携带一个
 * 已认证用户的 Authorization 头，避免既有集成测试逐个构造认证头。
 * 需要验证未认证行为的用例可通过 per-request header 覆盖（如 header("Authorization", "")）。
 */
@AutoConfiguration
public class TestSecurityAutoConfiguration {

    @Bean
    public MockMvcBuilderCustomizer testAuthDefaultHeader(JwtTokenProvider jwtTokenProvider) {
        String token = jwtTokenProvider.generateToken(1L, "test_user");
        return builder -> builder.defaultRequest(
                get("/").header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

}
