package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.ai.provider.AiRequestOptions;
import com.aiinterview.aiinterviewsystem.ai.provider.OllamaAiProvider;
import com.aiinterview.aiinterviewsystem.support.FakeChatModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.web.client.ResourceAccessException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OllamaAiProvider 纯单元测试（不启动 Spring 上下文，不依赖本机 Ollama 服务）：
 * 使用可编程 FakeChatModel 模拟 ChatModel 调用，验证 Bean 可实例化、JSON 提取能力
 * （普通 JSON / markdown 围栏 / 首尾噪声 / 数组根节点）、AiServiceException 异常体系
 * （空响应 / 非 JSON / 调用失败 / 连接异常 / 未配置）及各失败路径的结构化分类
 * （errorType / attempted / provider），以及 Prompt 组装不携带
 * 任何模型专属选项（Ollama 不存在 DeepSeek 的 ResponseFormat.JSON_OBJECT）。
 *
 * 注意：本类为代码级验证。真实本地 Ollama 模型调用需要本机安装并启动 Ollama
 * 服务（spring.ai.model.chat=ollama），不属于本测试范围。
 */
class OllamaAiProviderTests {

    private FakeChatModel fakeChatModel;

    private OllamaAiProvider provider;

    @BeforeEach
    void setUp() {
        fakeChatModel = new FakeChatModel();
        provider = new OllamaAiProvider(fakeChatModel, new JsonMapper(), null);
    }

    // ==================== JSON 处理 ====================

    @Test
    void plainJsonObject_parsedToJsonNode() {
        fakeChatModel.respondWith("{\"position\":\"Java后端开发工程师\"}");
        JsonNode node = provider.callForJson("系统提示词", "用户内容").getContent();
        assertEquals("Java后端开发工程师", node.get("position").asText());
    }

    @Test
    void markdownFencedJson_strippedAndParsed() {
        fakeChatModel.respondWith("```json\n{\"position\":\"Java后端开发工程师\"}\n```");
        JsonNode node = provider.callForJson("系统提示词", "用户内容").getContent();
        assertEquals("Java后端开发工程师", node.get("position").asText());
    }

    @Test
    void jsonWithSurroundingText_extracted() {
        fakeChatModel.respondWith(
                "好的，以下是解析结果：\n{\"position\":\"Java后端开发工程师\"}\n希望以上信息对你有帮助。");
        JsonNode node = provider.callForJson("系统提示词", "用户内容").getContent();
        assertEquals("Java后端开发工程师", node.get("position").asText());
    }

    @Test
    void arrayRoot_parsedAsJsonArray() {
        fakeChatModel.respondWith("[{\"name\":\"Java\"},{\"name\":\"MySQL\"}]");
        JsonNode node = provider.callForJson("系统提示词", "用户内容").getContent();
        assertTrue(node.isArray());
        assertEquals(2, node.size());
    }

    // ==================== 异常处理 ====================

    @Test
    void emptyResponse_throwsAiServiceException() {
        // FakeChatModel 未编程响应时返回空字符串
        AiServiceException e = assertThrows(AiServiceException.class,
                () -> provider.callForJson("系统提示词", "用户内容"));
        assertTrue(e.getMessage().contains("空结果"));
        assertEquals(AiErrorType.EMPTY_RESPONSE, e.getErrorType());
        assertTrue(e.isAttempted());
        assertEquals("ollama", e.getProvider());
    }

    @Test
    void nonJsonResponse_throwsAiServiceException() {
        fakeChatModel.respondWith("这是纯文本，不含任何JSON结构");
        AiServiceException e = assertThrows(AiServiceException.class,
                () -> provider.callForJson("系统提示词", "用户内容"));
        assertTrue(e.getMessage().contains("无法解析为JSON"));
        assertEquals(AiErrorType.JSON_PARSE, e.getErrorType());
        assertTrue(e.isAttempted());
        assertEquals("ollama", e.getProvider());
    }

    @Test
    void unexpectedRuntimeException_classifiedUnexpected_notApiError() {
        // 普通 IllegalStateException 无法可靠识别为 API 层失败：归 UNEXPECTED，不冒充 API_ERROR
        fakeChatModel.failWith(new IllegalStateException("Ollama服务内部错误"));
        AiServiceException e = assertThrows(AiServiceException.class,
                () -> provider.callForJson("系统提示词", "用户内容"));
        assertTrue(e.getMessage().contains("AI调用失败"));
        assertTrue(e.getMessage().contains("Ollama服务内部错误"));
        assertEquals(AiErrorType.UNEXPECTED, e.getErrorType());
        assertTrue(e.isAttempted());
        assertEquals("ollama", e.getProvider());
    }

    @Test
    void nonTransientAiException_classifiedApiError() {
        // Spring AI 默认错误处理器对 HTTP 4xx 抛出的可靠 API 层异常
        fakeChatModel.failWith(new NonTransientAiException("404 - model not found"));
        AiServiceException e = assertThrows(AiServiceException.class,
                () -> provider.callForJson("系统提示词", "用户内容"));
        assertTrue(e.getMessage().contains("AI调用失败"));
        assertTrue(e.getMessage().contains("404"));
        assertEquals(AiErrorType.API_ERROR, e.getErrorType());
        assertTrue(e.isAttempted());
        assertEquals("ollama", e.getProvider());
    }

    @Test
    void connectionFailure_wrappedAsTimeoutOrNetwork() {
        // 模拟 Ollama 服务未启动、端口不通等连接层异常
        fakeChatModel.failWith(new ResourceAccessException("Connection refused"));
        AiServiceException e = assertThrows(AiServiceException.class,
                () -> provider.callForJson("系统提示词", "用户内容"));
        assertTrue(e.getMessage().contains("超时或网络异常"));
        assertEquals(AiErrorType.TIMEOUT_NETWORK, e.getErrorType());
        assertTrue(e.isAttempted());
        assertEquals("ollama", e.getProvider());
    }

    @Test
    void nullChatModel_throwsConfigurationError() {
        OllamaAiProvider unconfigured = new OllamaAiProvider(null, new JsonMapper(), null);
        AiServiceException e = assertThrows(AiServiceException.class,
                () -> unconfigured.callForJson("系统提示词", "用户内容"));
        assertTrue(e.getMessage().contains("未启用Ollama模型"));
        assertEquals(AiErrorType.PROVIDER_CONFIG, e.getErrorType());
        assertTrue(e.isAttempted());
        assertEquals("ollama", e.getProvider());
    }

    // ==================== Prompt 组装 ====================

    @Test
    void promptCarriesSystemAndUserMessages_withoutModelSpecificOptions() {
        RecordingChatModel recording = new RecordingChatModel("{\"ok\":true}");
        OllamaAiProvider recordingProvider = new OllamaAiProvider(recording, new JsonMapper(), null);
        recordingProvider.callForJson("系统提示词内容", "用户内容");

        assertEquals(2, recording.lastPrompt.getInstructions().size());
        assertInstanceOf(SystemMessage.class, recording.lastPrompt.getInstructions().get(0));
        assertEquals("系统提示词内容", recording.lastPrompt.getInstructions().get(0).getText());
        assertInstanceOf(UserMessage.class, recording.lastPrompt.getInstructions().get(1));
        assertEquals("用户内容", recording.lastPrompt.getInstructions().get(1).getText());
        // Ollama 无 DeepSeek ResponseFormat.JSON_OBJECT：不得强制任何模型专属选项（getOptions 为 null）
        assertNull(recording.lastPrompt.getOptions());
    }

    @Test
    void threeArgCall_delegatesToTwoArg_andKeepsPromptWithoutOptions() {
        // Ollama 不支持请求级 maxTokens：default 三参数方法必须委托两参数实现，
        // Prompt 仍然不携带任何 ChatOptions（生成参数继续走 spring.ai.ollama.chat.* 配置）
        RecordingChatModel recording = new RecordingChatModel("{\"ok\":true}");
        OllamaAiProvider recordingProvider = new OllamaAiProvider(recording, new JsonMapper(), null);

        recordingProvider.callForJson("系统提示词内容", "用户内容", new AiRequestOptions(32768));

        assertEquals(2, recording.lastPrompt.getInstructions().size());
        assertEquals("系统提示词内容", recording.lastPrompt.getInstructions().get(0).getText());
        assertEquals("用户内容", recording.lastPrompt.getInstructions().get(1).getText());
        assertNull(recording.lastPrompt.getOptions(), "Ollama 请求不得因 maxTokens 携带 ChatOptions");
    }

    /**
     * 记录最近一次 Prompt 的 ChatModel 替身，用于断言消息组装与选项设置。
     */
    private static class RecordingChatModel implements ChatModel {

        private Prompt lastPrompt;

        private final String response;

        RecordingChatModel(String response) {
            this.response = response;
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            this.lastPrompt = prompt;
            return new ChatResponse(List.of(new Generation(new AssistantMessage(response))));
        }

    }

}
