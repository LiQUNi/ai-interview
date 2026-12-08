package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import com.aiinterview.aiinterviewsystem.ai.provider.AiCallResult;
import com.aiinterview.aiinterviewsystem.ai.provider.DeepSeekAiProvider;
import com.aiinterview.aiinterviewsystem.ai.provider.OllamaAiProvider;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.deepseek.autoconfigure.DeepSeekConnectionProperties;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Provider 元数据提取单元测试（不启动 Spring 上下文、不调用任何外部 AI 服务）：
 * 使用可配置元数据的 ChatModel 测试替身（现有 FakeChatModel 不提供元数据能力），
 * 验证 DeepSeek / Ollama Provider 从 ChatResponseMetadata 提取模型与 Token 的映射及空值语义：
 * - 元数据存在时 model / prompt / completion / total 正确映射；
 * - 元数据缺失或为 EmptyUsage（Spring AI 对"无用量信息"的占位实现）时 Token 保持 null，不转 0；
 * - 模型名为空串（Spring AI DeepSeek 实现的缺失占位）时视为未知（null）；
 * - 元数据齐全但内容非法 JSON 时仍照常抛异常，不构造虚假成功结果。
 */
class AiProviderMetadataTests {

    // ==================== DeepSeek ====================

    @Test
    void deepseek_metadataPresent_mapsModelAndTokens() {
        DeepSeekAiProvider provider = deepseekProvider(metadataResponse(
                "{\"position\":\"Java工程师\"}", "deepseek-chat", new DefaultUsage(100, 200, 300)));

        AiCallResult result = provider.callForJson("system", "user");

        assertEquals("deepseek", result.getProvider());
        assertEquals("deepseek-chat", result.getModel());
        assertEquals(100, result.getPromptTokens());
        assertEquals(200, result.getCompletionTokens());
        assertEquals(300, result.getTotalTokens());
        assertEquals("Java工程师", result.getContent().path("position").asText());
    }

    @Test
    void deepseek_upstreamTotalMissing_totalComputedFromParts() {
        // 与真实链路一致：DeepSeekChatModel 以 DefaultUsage(prompt, completion, total=null) 组装，
        // Spring AI 在总 Token 缺失时按输入+输出求和，Provider 透传该值（符合统一取值规则）
        DeepSeekAiProvider provider = deepseekProvider(metadataResponse(
                "{\"position\":\"Java工程师\"}", "deepseek-chat", new DefaultUsage(100, 200, null)));

        AiCallResult result = provider.callForJson("system", "user");

        assertEquals(100, result.getPromptTokens());
        assertEquals(200, result.getCompletionTokens());
        assertEquals(300, result.getTotalTokens());
    }

    @Test
    void deepseek_emptyUsage_tokensRemainNull_notZero() {
        // DeepSeekChatModel 在 API 未返回用量时填充 EmptyUsage（各取值恒为 0）：
        // Provider 必须识别该占位并还原为 null，未知不以 0 冒充
        DeepSeekAiProvider provider = deepseekProvider(metadataResponse(
                "{\"position\":\"Java工程师\"}", "deepseek-chat", new EmptyUsage()));

        AiCallResult result = provider.callForJson("system", "user");

        assertEquals("deepseek-chat", result.getModel(), "模型名独立于用量，应照常映射");
        assertNull(result.getPromptTokens(), "EmptyUsage 时输入 Token 应为 null");
        assertNull(result.getCompletionTokens(), "EmptyUsage 时输出 Token 应为 null");
        assertNull(result.getTotalTokens(), "EmptyUsage 时总 Token 应为 null");
    }

    @Test
    void deepseek_metadataAbsent_fieldsRemainNull() {
        // ChatResponse 无元数据（如 FakeChatModel 的返回形态）：model / Token 全为 null
        DeepSeekAiProvider provider = deepseekProvider(noMetadataResponse("{\"position\":\"Java工程师\"}"));

        AiCallResult result = provider.callForJson("system", "user");

        assertEquals("deepseek", result.getProvider());
        assertNull(result.getModel());
        assertNull(result.getPromptTokens());
        assertNull(result.getCompletionTokens());
        assertNull(result.getTotalTokens());
        assertEquals("Java工程师", result.getContent().path("position").asText());
    }

    @Test
    void deepseek_blankModel_treatedAsNull() {
        // Spring AI 的 DeepSeek 实现：模型名缺失时填充空串，统一视为未知
        DeepSeekAiProvider provider = deepseekProvider(metadataResponse(
                "{\"position\":\"Java工程师\"}", "", new DefaultUsage(100, 200, 300)));

        AiCallResult result = provider.callForJson("system", "user");

        assertNull(result.getModel(), "空白模型名应视为未知（null），不硬编码模型名代替");
        assertEquals(100, result.getPromptTokens(), "Token 独立于模型名，应照常映射");
    }

    @Test
    void deepseek_metadataPresent_butInvalidJson_stillThrows() {
        // 元数据齐全但内容非法 JSON：仍照常抛 AiServiceException，不构造虚假的成功结果
        DeepSeekAiProvider provider = deepseekProvider(metadataResponse(
                "这不是JSON，只是一段自然语言。", "deepseek-chat", new DefaultUsage(100, 200, 300)));

        AiServiceException e = assertThrows(AiServiceException.class,
                () -> provider.callForJson("system", "user"));
        assertTrue(e.getMessage().contains("JSON"));
    }

    // ==================== Ollama ====================

    @Test
    void ollama_metadataPresent_mapsModelAndTokens() {
        // 与真实链路一致：OllamaChatModel 以 DefaultUsage(prompt, completion) 二参构造组装，
        // 总 Token 由 Spring AI 按输入+输出求和
        OllamaAiProvider provider = ollamaProvider(metadataResponse(
                "{\"position\":\"Java工程师\"}", "qwen2.5:7b", new DefaultUsage(30, 45)));

        AiCallResult result = provider.callForJson("system", "user");

        assertEquals("ollama", result.getProvider());
        assertEquals("qwen2.5:7b", result.getModel());
        assertEquals(30, result.getPromptTokens());
        assertEquals(45, result.getCompletionTokens());
        assertEquals(75, result.getTotalTokens());
        assertEquals("Java工程师", result.getContent().path("position").asText());
    }

    @Test
    void ollama_metadataAbsent_fieldsRemainNull() {
        // usage 与 model 均缺失：Token 保持 null，不转 0
        OllamaAiProvider provider = ollamaProvider(noMetadataResponse("{\"position\":\"Java工程师\"}"));

        AiCallResult result = provider.callForJson("system", "user");

        assertEquals("ollama", result.getProvider());
        assertNull(result.getModel());
        assertNull(result.getPromptTokens());
        assertNull(result.getCompletionTokens());
        assertNull(result.getTotalTokens());
    }

    // ==================== 测试替身 ====================

    /**
     * 返回固定 ChatResponse 的 ChatModel 替身（含可配置元数据）。
     */
    private static class MetadataChatModel implements ChatModel {

        private final ChatResponse response;

        MetadataChatModel(ChatResponse response) {
            this.response = response;
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            return response;
        }

    }

    private static DeepSeekAiProvider deepseekProvider(ChatResponse response) {
        DeepSeekConnectionProperties properties = new DeepSeekConnectionProperties();
        properties.setApiKey("test-key");
        return new DeepSeekAiProvider(new MetadataChatModel(response), new JsonMapper(), properties,
                new com.aiinterview.aiinterviewsystem.ai.budget.AiCallBudgetService(
                        new com.aiinterview.aiinterviewsystem.ai.budget.AiBudgetProperties()));
    }

    private static OllamaAiProvider ollamaProvider(ChatResponse response) {
        return new OllamaAiProvider(new MetadataChatModel(response), new JsonMapper(), null);
    }

    private static ChatResponse metadataResponse(String content, String model, Usage usage) {
        return new ChatResponse(
                List.of(new Generation(new AssistantMessage(content))),
                ChatResponseMetadata.builder().model(model).usage(usage).build());
    }

    private static ChatResponse noMetadataResponse(String content) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(content))));
    }

}
