package com.aiinterview.aiinterviewsystem.ai.provider;

import com.aiinterview.aiinterviewsystem.ai.AiScene;
import com.aiinterview.aiinterviewsystem.ai.budget.AiCallBudgetService;
import com.aiinterview.aiinterviewsystem.ai.budget.AiRunContext;
import com.aiinterview.aiinterviewsystem.ai.client.AiOptions;
import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.deepseek.autoconfigure.DeepSeekConnectionProperties;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.lang.Nullable;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.json.JsonMapper;

/**
 * DeepSeek 模型 Provider：{@link AiProvider} 的 DeepSeek 实现。
 * 负责 API Key 检查、Prompt 组装、调用、异常分类包装、JSON 提取与元数据映射。
 * 返回统一调用结果 {@link AiCallResult}（模型/Token 从 ChatResponseMetadata 提取，缺失为 null），
 * 不负责业务字段校验（由上层 AI Service 完成）。
 *
 * Bean 注册：由 {@code AiProviderConfig} 按 ai.provider=deepseek 条件装配（缺省回退值）。
 * ChatModel / DeepSeekConnectionProperties 使用 @Nullable 注入：
 * 未启用 AI 模型时这些 Bean 不存在，应用仍可正常启动，
 * 调用 AI 接口时给出明确的配置错误，而不是启动失败。
 */
public class DeepSeekAiProvider implements AiProvider {

    /** Provider 标识（写入调用日志 provider 字段的值） */
    private static final String PROVIDER_NAME = "deepseek";

    @Nullable
    private final ChatModel chatModel;

    private final JsonMapper jsonMapper;

    @Nullable
    private final DeepSeekConnectionProperties deepSeekProperties;

    private final AiCallBudgetService budgetService;

    public DeepSeekAiProvider(@Nullable ChatModel chatModel,
                              JsonMapper jsonMapper,
                              @Nullable DeepSeekConnectionProperties deepSeekProperties,
                              AiCallBudgetService budgetService) {
        this.chatModel = chatModel;
        this.jsonMapper = jsonMapper;
        this.deepSeekProperties = deepSeekProperties;
        this.budgetService = budgetService;
    }

    /**
     * 调用模型并要求返回 JSON 对象。
     *
     * @return 统一调用结果（content 为解析后的 JSON 根节点，可能是对象或数组）
     * @throws AiServiceException 配置缺失 / 调用失败 / 超时 / 空响应 / 非 JSON 时抛出
     */
    @Override
    public AiCallResult callForJson(String systemPrompt, String userContent) {
        return callForJson(systemPrompt, userContent, AiRequestOptions.defaults());
    }

    /**
     * 调用模型并要求返回 JSON，可指定本次请求的输出预算（请求级选项）。
     *
     * <p>选项只作用于本次 Prompt：从 {@link AiOptions#jsonObjectOptions()} 派生，
     * 保留 model / temperature / responseFormat，只在 maxTokens 非 null 时覆盖该字段。
     * 未指定时与两参数调用完全等价。
     *
     * @return 统一调用结果（content 为解析后的 JSON 根节点，可能是对象或数组）
     * @throws AiServiceException 配置缺失 / 调用失败 / 超时 / 空响应 / 非 JSON 时抛出
     */
    @Override
    public AiCallResult callForJson(String systemPrompt, String userContent, AiRequestOptions options) {
        checkApiKey();

        AiRequestOptions requestOptions = options == null ? AiRequestOptions.defaults() : options;
        ChatOptions promptOptions = AiOptions.jsonObjectOptions(requestOptions.maxTokens());
        Prompt prompt = new Prompt(
                java.util.List.of(new SystemMessage(systemPrompt), new UserMessage(userContent)),
                promptOptions);

        // T2-C：真实模型调用边界计数（口径 B）——紧邻 chatModel.call 之前，API Key 校验之后。
        // 预算拒绝不计入 attempted；没有 runId 的系统任务不计数、不伪造归属。
        acquireBudgetOrThrow(requestOptions.scene());

        ChatResponse response;
        try {
            response = chatModel.call(prompt);
        } catch (AiServiceException e) {
            throw e;
        } catch (ResourceAccessException e) {
            // RestClient 层面的连接/读超时或网络异常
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

        return AiResponseParser.toResult(jsonMapper, response, PROVIDER_NAME, promptOptions.getModel());
    }

    @Override
    public String providerName() {
        return PROVIDER_NAME;
    }

    /**
     * T2-C 预算门禁：功能关闭时不生效；开启时必须在模型调用前确认场景并放行。
     * 拒绝时抛 attempted=false 的异常，不写入调用日志。
     */
    private void acquireBudgetOrThrow(AiScene scene) {
        if (!budgetService.isEnabled()) {
            return;
        }
        if (scene == null) {
            throw AiServiceException.notAttempted(AiErrorType.PROVIDER_CONFIG,
                    "AI调用场景未标注，已拒绝本次真实模型调用");
        }
        if (!budgetService.tryAcquire(AiRunContext.getRunId(), scene)) {
            throw AiServiceException.notAttempted(AiErrorType.BUDGET_EXCEEDED,
                    "验收AI调用预算已耗尽，已拒绝本次真实模型调用");
        }
    }

    private void checkApiKey() {
        if (chatModel == null) {
            throw new AiServiceException(AiErrorType.PROVIDER_CONFIG,
                    "AI服务未配置：未启用DeepSeek模型（spring.ai.model.chat=deepseek）")
                    .withMetadata(PROVIDER_NAME, null, null, null, null);
        }
        String apiKey = deepSeekProperties == null ? null : deepSeekProperties.getApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            throw new AiServiceException(AiErrorType.PROVIDER_CONFIG,
                    "AI服务未配置：缺少 DEEPSEEK_API_KEY（请设置环境变量或本地配置）")
                    .withMetadata(PROVIDER_NAME, null, null, null, null);
        }
    }

}
