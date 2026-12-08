package com.aiinterview.aiinterviewsystem;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.deepseek.DeepSeekChatModel;
import org.springframework.ai.model.deepseek.autoconfigure.DeepSeekConnectionProperties;
import org.springframework.ai.model.ollama.autoconfigure.OllamaConnectionProperties;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * spring.ai.model.chat=ollama 时 Spring AI 自动配置的实际启动验证（不假设框架行为）：
 * ChatModel Bean 由 spring.ai.model.chat 属性选择，deepseek 与 ollama 互斥——
 * 启用 ollama 后容器中只有一个 ChatModel Bean（OllamaChatModel），
 * DeepSeek 自动配置不会激活，因此不存在"多个 ChatModel Bean 共存"的注入冲突。
 *
 * 注意：本测试只验证 Bean 装配（spring.ai.ollama.init.pull-model-strategy 默认 never，
 * 启动时不连接/不拉取模型），不发起真实模型调用，无需本机 Ollama 服务。
 */
@SpringBootTest(properties = {
        "spring.ai.model.chat=ollama",
        "spring.ai.ollama.chat.model=qwen2.5"})
class OllamaEnabledAutoconfigTests {

    @Autowired
    private ApplicationContext applicationContext;

    @Test
    void exactlyOneChatModelBean_ofTypeOllama() {
        Map<String, ChatModel> chatModels = applicationContext.getBeansOfType(ChatModel.class);
        assertEquals(1, chatModels.size(), "启用 ollama 后容器中应只有一个 ChatModel Bean");
        assertInstanceOf(OllamaChatModel.class, chatModels.values().iterator().next());
    }

    @Test
    void deepSeekAutoconfigNotActivated() {
        assertTrue(applicationContext.getBeansOfType(DeepSeekChatModel.class).isEmpty(),
                "启用 ollama 时 DeepSeek ChatModel 不应被创建");
        assertTrue(applicationContext.getBeansOfType(DeepSeekConnectionProperties.class).isEmpty(),
                "启用 ollama 时 DeepSeek 连接属性不应被创建");
    }

    @Test
    void ollamaConnectionPropertiesWithDefaultBaseUrl() {
        OllamaConnectionProperties properties = applicationContext.getBean(OllamaConnectionProperties.class);
        assertEquals("http://localhost:11434", properties.getBaseUrl());
    }

}
