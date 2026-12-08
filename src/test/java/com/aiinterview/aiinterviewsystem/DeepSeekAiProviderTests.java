package com.aiinterview.aiinterviewsystem;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.ai.provider.AiRequestOptions;
import com.aiinterview.aiinterviewsystem.ai.provider.DeepSeekAiProvider;
import com.aiinterview.aiinterviewsystem.support.FakeChatModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.deepseek.DeepSeekChatOptions;
import org.springframework.ai.deepseek.api.DeepSeekApi;
import org.springframework.ai.deepseek.api.ResponseFormat;
import org.springframework.ai.model.deepseek.autoconfigure.DeepSeekConnectionProperties;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.web.client.ResourceAccessException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.SocketTimeoutException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DeepSeekAiProvider 纯单元测试：不启动 Spring 上下文，
 * 覆盖 API Key 缺失、调用异常、超时、空响应、非法 JSON、fence 剥离等场景，
 * 以及各失败路径的结构化分类（errorType / attempted / provider）。
 */
class DeepSeekAiProviderTests {

    private FakeChatModel fakeChatModel;

    private DeepSeekAiProvider provider;

    private DeepSeekConnectionProperties connectionProperties;

    @BeforeEach
    void setUp() {
        fakeChatModel = new FakeChatModel();
        connectionProperties = new DeepSeekConnectionProperties();
        connectionProperties.setApiKey("test-key");
        provider = new DeepSeekAiProvider(fakeChatModel, new JsonMapper(), connectionProperties,
                disabledBudgetService());
    }

    @Test
    void missingApiKey_throwsConfigError() {
        connectionProperties.setApiKey("  ");
        AiServiceException e = assertThrows(AiServiceException.class,
                () -> provider.callForJson("system", "user"));
        assertTrue(e.getMessage().contains("DEEPSEEK_API_KEY"));
        assertEquals(AiErrorType.PROVIDER_CONFIG, e.getErrorType());
        assertTrue(e.isAttempted(), "配置校验失败发生在调用尝试内，应可记录");
        assertEquals("deepseek", e.getProvider());
    }

    @Test
    void missingChatModel_throwsConfigError() {
        provider = new DeepSeekAiProvider(null, new JsonMapper(), connectionProperties,
                disabledBudgetService());
        AiServiceException e = assertThrows(AiServiceException.class,
                () -> provider.callForJson("system", "user"));
        assertTrue(e.getMessage().contains("未启用DeepSeek模型"));
        assertEquals(AiErrorType.PROVIDER_CONFIG, e.getErrorType());
        assertTrue(e.isAttempted());
    }

    @Test
    void missingPropertiesBean_throwsConfigError() {
        provider = new DeepSeekAiProvider(fakeChatModel, new JsonMapper(), null,
                disabledBudgetService());
        AiServiceException e = assertThrows(AiServiceException.class,
                () -> provider.callForJson("system", "user"));
        assertTrue(e.getMessage().contains("DEEPSEEK_API_KEY"));
        assertEquals(AiErrorType.PROVIDER_CONFIG, e.getErrorType());
        assertTrue(e.isAttempted());
    }

    @Test
    void validJson_returnsNode() {
        fakeChatModel.respondWith("{\"position\":\"Java工程师\",\"skills\":[]}");
        JsonNode node = provider.callForJson("system", "user").getContent();
        assertEquals("Java工程师", node.get("position").asString());
    }

    @Test
    void jsonWrappedInMarkdownFence_isExtracted() {
        fakeChatModel.respondWith("```json\n{\"position\":\"Java工程师\"}\n```");
        JsonNode node = provider.callForJson("system", "user").getContent();
        assertEquals("Java工程师", node.get("position").asString());
    }

    @Test
    void jsonWithSurroundingText_isExtracted() {
        fakeChatModel.respondWith("好的，解析结果如下：{\"position\":\"Java工程师\"} 希望有帮助。");
        JsonNode node = provider.callForJson("system", "user").getContent();
        assertEquals("Java工程师", node.get("position").asString());
    }

    @Test
    void emptyResponse_throwsEmptyResult() {
        fakeChatModel.respondWith("   ");
        AiServiceException e = assertThrows(AiServiceException.class,
                () -> provider.callForJson("system", "user"));
        assertTrue(e.getMessage().contains("空结果"));
        assertEquals(AiErrorType.EMPTY_RESPONSE, e.getErrorType());
        assertTrue(e.isAttempted());
        assertEquals("deepseek", e.getProvider());
    }

    @Test
    void plainTextResponse_throwsUnparseable() {
        fakeChatModel.respondWith("这不是JSON，只是一段自然语言。");
        AiServiceException e = assertThrows(AiServiceException.class,
                () -> provider.callForJson("system", "user"));
        assertTrue(e.getMessage().contains("JSON"));
        assertEquals(AiErrorType.JSON_PARSE, e.getErrorType());
        assertTrue(e.isAttempted());
        assertEquals("deepseek", e.getProvider());
    }

    @Test
    void unexpectedRuntimeException_classifiedUnexpected_notApiError() {
        // 普通 RuntimeException 无法可靠识别为 API 层失败：归 UNEXPECTED，不冒充 API_ERROR
        fakeChatModel.failWith(new RuntimeException("401 Unauthorized"));
        AiServiceException e = assertThrows(AiServiceException.class,
                () -> provider.callForJson("system", "user"));
        assertTrue(e.getMessage().contains("AI调用失败"));
        assertTrue(e.getMessage().contains("401"));
        assertEquals(AiErrorType.UNEXPECTED, e.getErrorType());
        assertTrue(e.isAttempted());
        assertEquals("deepseek", e.getProvider());
        assertNull(e.getModel(), "失败路径无模型元数据时为 null");
    }

    @Test
    void nonTransientAiException_classifiedApiError() {
        // Spring AI 默认错误处理器对 HTTP 4xx 抛出的可靠 API 层异常
        fakeChatModel.failWith(new NonTransientAiException("401 - Unauthorized"));
        AiServiceException e = assertThrows(AiServiceException.class,
                () -> provider.callForJson("system", "user"));
        assertTrue(e.getMessage().contains("AI调用失败"));
        assertTrue(e.getMessage().contains("401"));
        assertEquals(AiErrorType.API_ERROR, e.getErrorType());
        assertTrue(e.isAttempted());
        assertEquals("deepseek", e.getProvider());
    }

    @Test
    void timeout_isWrappedAsTimeoutMessage() {
        fakeChatModel.failWith(new ResourceAccessException("timeout",
                new SocketTimeoutException("read timed out")));
        AiServiceException e = assertThrows(AiServiceException.class,
                () -> provider.callForJson("system", "user"));
        assertTrue(e.getMessage().contains("超时"));
        assertEquals(AiErrorType.TIMEOUT_NETWORK, e.getErrorType());
        assertTrue(e.isAttempted());
        assertEquals("deepseek", e.getProvider());
    }

    // ==================== 请求级 maxTokens（EVALUATION 独立输出预算） ====================

    @Test
    void twoArgCall_keepsPromptOptionsWithoutMaxTokens() {
        // 旧两参数调用不得引入任何输出预算：其他六类场景保持原有请求参数
        RecordingChatModel recording = new RecordingChatModel("{\"position\":\"Java工程师\"}");
        DeepSeekAiProvider recordingProvider = provider(recording);

        recordingProvider.callForJson("system", "user");

        DeepSeekChatOptions options = assertInstanceOf(DeepSeekChatOptions.class,
                recording.lastPrompt.getOptions());
        assertNull(options.getMaxTokens(), "两参数调用不得设置 maxTokens");
        assertEquals("deepseek-flash", options.getModel(), "模型名已迁移");
        assertEquals(0.2d, options.getTemperature(), "temperature 保持不变");
        assertEquals(ResponseFormat.Type.JSON_OBJECT, options.getResponseFormat().getType(),
                "responseFormat=JSON_OBJECT 保持不变");
        assertEquals(DeepSeekApi.ChatCompletionRequest.Thinking.DISABLED, options.getThinking(),
                "thinking 必须显式关闭");
    }

    @Test
    void threeArgCall_setsRequestLevelMaxTokens() {
        RecordingChatModel recording = new RecordingChatModel("{\"position\":\"Java工程师\"}");
        DeepSeekAiProvider recordingProvider = provider(recording);

        recordingProvider.callForJson("system", "user", new AiRequestOptions(32768));

        DeepSeekChatOptions options = assertInstanceOf(DeepSeekChatOptions.class,
                recording.lastPrompt.getOptions());
        assertEquals(32768, options.getMaxTokens().intValue(), "请求级 maxTokens 必须生效");
        assertEquals("deepseek-flash", options.getModel(), "maxTokens 不得覆盖模型名");
        assertEquals(0.2d, options.getTemperature(), "maxTokens 不得覆盖 temperature");
        assertEquals(ResponseFormat.Type.JSON_OBJECT, options.getResponseFormat().getType(),
                "maxTokens 不得覆盖 responseFormat");
        assertEquals(DeepSeekApi.ChatCompletionRequest.Thinking.DISABLED, options.getThinking(),
                "maxTokens 派生后 thinking 仍须关闭");
    }

    @Test
    void threeArgCall_nullOptions_equalsTwoArgCall() {
        RecordingChatModel recording = new RecordingChatModel("{\"position\":\"Java工程师\"}");
        DeepSeekAiProvider recordingProvider = provider(recording);

        recordingProvider.callForJson("system", "user", null);

        DeepSeekChatOptions options = assertInstanceOf(DeepSeekChatOptions.class,
                recording.lastPrompt.getOptions());
        assertNull(options.getMaxTokens(), "null 选项等价于未指定输出预算");
    }

    @Test
    void twoArgAndExplicitDefaults_produceIdenticalOptions() {
        // 两参数方法委托三参数(defaults)：两条路径的 Prompt 选项必须完全一致
        RecordingChatModel recording = new RecordingChatModel("{\"position\":\"Java工程师\"}");
        DeepSeekAiProvider recordingProvider = provider(recording);

        recordingProvider.callForJson("system", "user");
        DeepSeekChatOptions twoArgOptions = (DeepSeekChatOptions) recording.lastPrompt.getOptions();
        recordingProvider.callForJson("system", "user", AiRequestOptions.defaults());
        DeepSeekChatOptions explicitDefaults = (DeepSeekChatOptions) recording.lastPrompt.getOptions();

        assertNull(twoArgOptions.getMaxTokens());
        assertNull(explicitDefaults.getMaxTokens());
        assertEquals(twoArgOptions.getModel(), explicitDefaults.getModel());
        assertEquals(twoArgOptions.getTemperature(), explicitDefaults.getTemperature());
        assertEquals(twoArgOptions.getResponseFormat().getType(), explicitDefaults.getResponseFormat().getType());
    }

    @Test
    void threeArgCall_keepsExceptionMapping() {
        RecordingChatModel recording = new RecordingChatModel("{}", new NonTransientAiException("401 - Unauthorized"));
        DeepSeekAiProvider recordingProvider = provider(recording);

        AiServiceException e = assertThrows(AiServiceException.class,
                () -> recordingProvider.callForJson("system", "user", new AiRequestOptions(32768)));

        assertEquals(AiErrorType.API_ERROR, e.getErrorType(), "异常映射不得因新增参数变化");
        assertTrue(e.isAttempted());
        assertEquals("deepseek", e.getProvider());
    }

    @Test
    void jsonParseFailureDiagnostics_stillRecordRequestModel() {
        // P0 诊断回归：请求级 options 生效时，解析失败日志仍保留 requestModel
        Logger parserLogger = (Logger) LoggerFactory.getLogger(
                "com.aiinterview.aiinterviewsystem.ai.provider.AiResponseParser");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        parserLogger.addAppender(appender);
        try {
            RecordingChatModel recording = new RecordingChatModel("这不是JSON，只是一段自然语言。");
            DeepSeekAiProvider recordingProvider = provider(recording);

            assertThrows(AiServiceException.class,
                    () -> recordingProvider.callForJson("system", "user", new AiRequestOptions(32768)));

            String message = appender.list.stream()
                    .map(ILoggingEvent::getFormattedMessage)
                    .reduce("", (left, right) -> left + "\n" + right);
            assertTrue(message.contains("requestModel=deepseek-flash"), "诊断日志必须保留 requestModel");
            assertTrue(message.contains("provider=deepseek"));
            assertTrue(message.contains("stage="));
        } finally {
            parserLogger.detachAppender(appender);
            appender.stop();
        }
    }

    private DeepSeekAiProvider provider(ChatModel chatModel) {
        return new DeepSeekAiProvider(chatModel, new JsonMapper(), connectionProperties,
                disabledBudgetService());
    }

    private com.aiinterview.aiinterviewsystem.ai.budget.AiCallBudgetService disabledBudgetService() {
        return new com.aiinterview.aiinterviewsystem.ai.budget.AiCallBudgetService(
                new com.aiinterview.aiinterviewsystem.ai.budget.AiBudgetProperties());
    }

    /**
     * 记录最近一次 Prompt 的 ChatModel 替身：FakeChatModel 不保存 Prompt.getOptions()，
     * 无法用于断言请求级 maxTokens（这里必须使用能记录 options 的替身）。
     */
    private static class RecordingChatModel implements ChatModel {

        private final String response;

        private final RuntimeException failure;

        private Prompt lastPrompt;

        RecordingChatModel(String response) {
            this(response, null);
        }

        RecordingChatModel(String response, RuntimeException failure) {
            this.response = response;
            this.failure = failure;
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            this.lastPrompt = prompt;
            if (failure != null) {
                throw failure;
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage(response))));
        }

    }

}
