package com.aiinterview.aiinterviewsystem.support;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.deepseek.autoconfigure.DeepSeekConnectionProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * 集成测试用可编程 AI 配置：
 * 用 FakeChatModel 替换真实 DeepSeek 模型，支持错误路径、多轮脚本、并发钩子等
 * 需要可编程响应的测试场景。仅需要"AI 返回合法结构化结果"的测试请通过
 * @SpringBootTest(properties = "ai.provider=mock") 选择 MockAiProvider（无 DeepSeek 配置依赖）。
 * 由于测试环境未启用 deepseek 自动配置（spring.ai.model.chat=none），
 * 这里同时提供连接属性 Bean，让 DeepSeekAiProvider 的 API Key 检查通过。
 */
@TestConfiguration
public class AiTestConfig {

    @Bean
    @Primary
    public ChatModel fakeChatModel() {
        return new FakeChatModel();
    }

    @Bean
    public DeepSeekConnectionProperties deepSeekConnectionProperties() {
        DeepSeekConnectionProperties properties = new DeepSeekConnectionProperties();
        properties.setApiKey("test-key");
        return properties;
    }

}
