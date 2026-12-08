package com.aiinterview.aiinterviewsystem.ai.provider;

import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.ollama.autoconfigure.OllamaChatProperties;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.lang.Nullable;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Ollama 模型 Provider：{@link AiProvider} 的本地模型实现。
 * 负责配置检查、Prompt 组装、调用、异常分类包装；JSON 提取与元数据映射复用 {@link AiResponseParser}。
 *
 * Ollama 与 DeepSeek 的实现差异：
 * 1. 无需 API Key：检查的是模型服务是否启用（ChatModel Bean 是否存在）；
 * 2. 不设置 Prompt 级 JSON 输出参数：Ollama 不存在 DeepSeek 的 ResponseFormat.JSON_OBJECT，
 *    JSON 约束由各场景提示词要求 + {@link AiResponseParser} 的容错提取共同保证；
 * 3. 不指定模型名称：模型与温度等生成参数由 spring.ai.ollama.chat.* 配置统一控制。
 *
 * Bean 注册：由 {@code AiProviderConfig} 按 ai.provider=ollama 条件装配，
 * 与 spring.ai.model.chat=ollama 搭配使用（此时容器中的 ChatModel 即 OllamaChatModel）。
 * 未选择 ollama 时不注册本 Bean，不影响应用启动，也不会与其它 Provider 产生注入歧义。
 */
public class OllamaAiProvider implements AiProvider {

    /** Provider 标识（写入调用日志 provider 字段的值） */
    private static final String PROVIDER_NAME = "ollama";

    @Nullable
    private final ChatModel chatModel;

    private final JsonMapper jsonMapper;

    @Nullable
    private final OllamaChatProperties ollamaChatProperties;

    public OllamaAiProvider(@Nullable ChatModel chatModel, JsonMapper jsonMapper,
                            @Nullable OllamaChatProperties ollamaChatProperties) {
        this.chatModel = chatModel;
        this.jsonMapper = jsonMapper;
        this.ollamaChatProperties = ollamaChatProperties;
    }

    /**
     * 调用本地 Ollama 模型并要求返回 JSON。
     *
     * @return 统一调用结果（content 为解析后的 JSON 根节点，可能是对象或数组）
     * @throws AiServiceException 配置缺失 / 调用失败 / 超时 / 空响应 / 非 JSON 时抛出
     */
    @Override
    public AiCallResult callForJson(String systemPrompt, String userContent) {
        checkConfigured();

        // 不设置 Prompt 级选项：Ollama 无 DeepSeek JSON 输出参数，生成参数走 spring.ai.ollama.chat.* 配置
        Prompt prompt = new Prompt(
                java.util.List.of(new SystemMessage(systemPrompt), new UserMessage(userContent)));

        ChatResponse response;
        try {
            response = chatModel.call(prompt);
        } catch (AiServiceException e) {
            throw e;
        } catch (ResourceAccessException e) {
            // Ollama 服务未启动、端口不通等连接层异常
            throw new AiServiceException(AiErrorType.TIMEOUT_NETWORK, "AI调用超时或网络异常，请稍后重试", e)
                    .withMetadata(PROVIDER_NAME, null, null, null, null);
        } catch (RestClientResponseException e) {
            // HTTP 错误响应（默认错误处理器未安装时可能出现）：真实 API 层失败
            throw new AiServiceException(AiErrorType.API_ERROR, "AI调用失败：" + AiResponseParser.rootMessage(e), e)
                    .withMetadata(PROVIDER_NAME, null, null, null, null);
        } catch (NonTransientAiException | TransientAiException e) {
            // Spring AI 默认错误处理器对 HTTP 4xx（NonTransient）/ 5xx（Transient）抛出的 API 层异常
            throw new AiServiceException(AiErrorType.API_ERROR, "AI调用失败：" + AiResponseParser.rootMessage(e), e)
                    .withMetadata(PROVIDER_NAME, null, null, null, null);
        } catch (Exception e) {
            // 无法可靠分类的未预期异常：不冒充 API 错误
            throw new AiServiceException(AiErrorType.UNEXPECTED, "AI调用失败：" + AiResponseParser.rootMessage(e), e)
                    .withMetadata(PROVIDER_NAME, null, null, null, null);
        }

        return AiResponseParser.toResult(jsonMapper, response, PROVIDER_NAME, requestModelName());
    }

    @Override
    public String providerName() {
        return PROVIDER_NAME;
    }

    /**
     * 实际请求模型名取 spring.ai.ollama.chat.model 配置；未配置时为 null（不伪造）。
     */
    private String requestModelName() {
        return ollamaChatProperties == null ? null : ollamaChatProperties.getModel();
    }

    private void checkConfigured() {
        if (chatModel == null) {
            throw new AiServiceException(AiErrorType.PROVIDER_CONFIG,
                    "AI服务未配置：未启用Ollama模型（spring.ai.model.chat=ollama）")
                    .withMetadata(PROVIDER_NAME, null, null, null, null);
        }
    }

}
