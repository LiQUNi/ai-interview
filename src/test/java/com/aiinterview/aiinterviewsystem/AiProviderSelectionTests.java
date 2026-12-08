package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.ai.provider.AiProvider;
import com.aiinterview.aiinterviewsystem.ai.provider.DeepSeekAiProvider;
import com.aiinterview.aiinterviewsystem.ai.provider.MockAiProvider;
import com.aiinterview.aiinterviewsystem.ai.provider.OllamaAiProvider;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import tools.jackson.databind.JsonNode;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AiProvider 配置切换装配验证（不假设框架行为，逐值验证真实容器）：
 * AiProviderConfig 按 ai.provider 条件装配，三个条件互斥，
 * 任一取值下容器中有且仅有一个 AiProvider Bean（业务层按接口注入无歧义）；
 * 缺省（未声明 ai.provider）确定性回退 DeepSeekAiProvider，不产生随机 Provider。
 *
 * 注意：本类只验证 Bean 装配与缺省行为，不发起真实模型调用：
 * ollama 场景下 spring.ai.ollama.init.pull-model-strategy 默认 never，
 * 启动时不连接/不拉取模型，无需本机 Ollama 服务。
 */
class AiProviderSelectionTests {

    /**
     * ai.provider=deepseek：装配 DeepSeekAiProvider；
     * 测试环境 chat=none 未启用模型，调用报明确配置错误（Bean 存在、应用可启动）。
     */
    @Nested
    @SpringBootTest(properties = "ai.provider=deepseek")
    class DeepseekSelected {

        @Autowired
        private ApplicationContext applicationContext;

        @Test
        void exactlyOneAiProviderBean_ofTypeDeepseek() {
            Map<String, AiProvider> providers = applicationContext.getBeansOfType(AiProvider.class);
            assertEquals(1, providers.size(), "ai.provider=deepseek 时容器中应只有一个 AiProvider Bean");
            assertInstanceOf(DeepSeekAiProvider.class, providers.values().iterator().next());
            assertTrue(applicationContext.getBeansOfType(ChatModel.class).isEmpty(),
                    "测试环境 chat=none 时不应存在 ChatModel（DeepSeekAiProvider 以 @Nullable 注入，应用仍可启动）");
        }

        @Test
        void aiCallWithChatNone_throwsClearConfigurationError() {
            AiProvider provider = applicationContext.getBean(AiProvider.class);
            AiServiceException e = assertThrows(AiServiceException.class,
                    () -> provider.callForJson("系统提示词", "用户内容"));
            assertTrue(e.getMessage().contains("未启用DeepSeek模型"));
        }
    }

    /**
     * ai.provider=ollama + chat=ollama：装配 OllamaAiProvider，
     * 配套的 ChatModel 即 OllamaChatModel（不发起真实调用）。
     */
    @Nested
    @SpringBootTest(properties = {
            "ai.provider=ollama",
            "spring.ai.model.chat=ollama",
            "spring.ai.ollama.chat.model=qwen2.5"})
    class OllamaSelected {

        @Autowired
        private ApplicationContext applicationContext;

        @Test
        void exactlyOneAiProviderBean_ofTypeOllama_wiredWithOllamaChatModel() {
            Map<String, AiProvider> providers = applicationContext.getBeansOfType(AiProvider.class);
            assertEquals(1, providers.size(), "ai.provider=ollama 时容器中应只有一个 AiProvider Bean");
            assertInstanceOf(OllamaAiProvider.class, providers.values().iterator().next());

            Map<String, ChatModel> chatModels = applicationContext.getBeansOfType(ChatModel.class);
            assertEquals(1, chatModels.size(), "chat=ollama 时容器中应只有一个 ChatModel Bean");
            assertInstanceOf(OllamaChatModel.class, chatModels.values().iterator().next());
        }
    }

    /**
     * ai.provider=mock：装配 MockAiProvider，不依赖任何 ChatModel；
     * 直接调用返回可解析的固定结构化响应（无需外部服务）。
     */
    @Nested
    @SpringBootTest(properties = "ai.provider=mock")
    class MockSelected {

        @Autowired
        private ApplicationContext applicationContext;

        @Test
        void exactlyOneAiProviderBean_ofTypeMock_withoutChatModelDependency() {
            Map<String, AiProvider> providers = applicationContext.getBeansOfType(AiProvider.class);
            assertEquals(1, providers.size(), "ai.provider=mock 时容器中应只有一个 AiProvider Bean");
            assertInstanceOf(MockAiProvider.class, providers.values().iterator().next());
            assertTrue(applicationContext.getBeansOfType(ChatModel.class).isEmpty(),
                    "mock 不需要任何 ChatModel（chat=none）");
        }

        @Test
        void mockProviderCallable_returnsFixedParsedJson() {
            AiProvider provider = applicationContext.getBean(AiProvider.class);
            // MockAiProvider 按 Prompt 关键词识别 JD 解析场景，返回固定结构化响应
            JsonNode json = provider.callForJson("你是AI面试官助手：解析岗位 JD", "任意JD内容").getContent();
            assertEquals("Java后端开发工程师", json.path("position").asText());
            assertTrue(json.path("skills").isArray());
        }
    }

    /**
     * 未显式声明 ai.provider 的上下文：确定性装配 DeepSeekAiProvider，不产生随机 Provider。
     * 注意：测试环境由 application-test.yaml 显式固定 ai.provider=deepseek
     * （本地开发配置可切换 ollama，测试必须免疫该漂移）；
     * matchIfMissing 的缺省回退语义由 {@link AiProviderConfig} 注解声明保证。
     */
    @Nested
    @SpringBootTest
    class DefaultFallback {

        @Autowired
        private ApplicationContext applicationContext;

        @Test
        void withoutAiProviderProperty_fallsBackToDeepseekDeterministically() {
            Map<String, AiProvider> providers = applicationContext.getBeansOfType(AiProvider.class);
            assertEquals(1, providers.size(), "未声明 ai.provider 时应确定性回退 deepseek，而非随机选择");
            assertInstanceOf(DeepSeekAiProvider.class, providers.values().iterator().next());
        }
    }

}
