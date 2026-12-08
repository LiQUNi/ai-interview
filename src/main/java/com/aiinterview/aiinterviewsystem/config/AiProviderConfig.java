package com.aiinterview.aiinterviewsystem.config;

import com.aiinterview.aiinterviewsystem.ai.budget.AiCallBudgetService;
import com.aiinterview.aiinterviewsystem.ai.provider.AiProvider;
import com.aiinterview.aiinterviewsystem.ai.provider.DeepSeekAiProvider;
import com.aiinterview.aiinterviewsystem.ai.provider.MockAiProvider;
import com.aiinterview.aiinterviewsystem.ai.provider.OllamaAiProvider;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.deepseek.autoconfigure.DeepSeekConnectionProperties;
import org.springframework.ai.model.ollama.autoconfigure.OllamaChatProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.lang.Nullable;
import tools.jackson.databind.json.JsonMapper;

/**
 * AiProvider 统一装配：通过 ai.provider 配置选择唯一生效的 Provider Bean。
 *
 * <p>取值与配套要求（与 spring.ai.model.chat 成对配置）：
 * <ul>
 * <li>deepseek —— spring.ai.model.chat=deepseek + DEEPSEEK_API_KEY（正式展示）</li>
 * <li>ollama —— spring.ai.model.chat=ollama + 本地 Ollama 服务（本地开发）</li>
 * <li>mock —— spring.ai.model.chat=none，无需任何外部服务（测试/演示）</li>
 * </ul>
 *
 * <p>缺省（未声明 ai.provider）回退为 deepseek（matchIfMissing）：
 * 与 spring.ai.model.chat=none 搭配时应用正常启动，调用 AI 时报明确配置错误，
 * 保持与配置切换机制落地前一致的行为，不产生随机 Provider。
 *
 * <p>三个条件互斥，同一时间容器中最多存在一个 AiProvider Bean，
 * 业务层按接口注入无歧义；取值不在上述三者内时无任何 Provider Bean，
 * 应用启动失败（依赖 AiProvider 的业务 Bean 无法装配），即配置错误在启动期暴露。
 */
@Configuration
public class AiProviderConfig {

    @Bean
    @ConditionalOnProperty(prefix = "ai", name = "provider", havingValue = "deepseek", matchIfMissing = true)
    public AiProvider deepSeekAiProvider(@Nullable ChatModel chatModel,
                                         JsonMapper jsonMapper,
                                         @Nullable DeepSeekConnectionProperties deepSeekConnectionProperties,
                                         AiCallBudgetService budgetService) {
        return new DeepSeekAiProvider(chatModel, jsonMapper, deepSeekConnectionProperties, budgetService);
    }

    @Bean
    @ConditionalOnProperty(prefix = "ai", name = "provider", havingValue = "ollama")
    public AiProvider ollamaAiProvider(@Nullable ChatModel chatModel, JsonMapper jsonMapper,
                                       @Nullable OllamaChatProperties ollamaChatProperties) {
        return new OllamaAiProvider(chatModel, jsonMapper, ollamaChatProperties);
    }

    @Bean
    @ConditionalOnProperty(prefix = "ai", name = "provider", havingValue = "mock")
    public AiProvider mockAiProvider(JsonMapper jsonMapper) {
        return new MockAiProvider(jsonMapper);
    }

}
