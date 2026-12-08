package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.provider.AiCallResult;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * AiCallResult 纯单元测试：字段传递、空值语义（null 表示未知）与总 Token 统一取值规则。
 */
class AiCallResultTests {

    private final JsonMapper jsonMapper = new JsonMapper();

    @Test
    void of_withoutMetadata_setsMetadataFieldsNull() {
        JsonNode content = jsonMapper.createObjectNode().put("position", "Java工程师");
        AiCallResult result = AiCallResult.of(content, "mock");

        assertSame(content, result.getContent(), "content 应原样传递");
        assertEquals("mock", result.getProvider());
        assertNull(result.getModel(), "无元数据时 model 为 null");
        assertNull(result.getPromptTokens(), "无元数据时输入 Token 为 null（未知）");
        assertNull(result.getCompletionTokens(), "无元数据时输出 Token 为 null（未知）");
        assertNull(result.getTotalTokens(), "无元数据时总 Token 为 null（未知）");
    }

    @Test
    void of_withFullMetadata_passesAllFields() {
        JsonNode content = jsonMapper.createObjectNode().put("position", "Java工程师");
        AiCallResult result = AiCallResult.of(content, "deepseek", "deepseek-chat", 100, 200, 300);

        assertEquals("deepseek", result.getProvider());
        assertEquals("deepseek-chat", result.getModel());
        assertEquals(100, result.getPromptTokens());
        assertEquals(200, result.getCompletionTokens());
        assertEquals(300, result.getTotalTokens());
    }

    // ==================== 总 Token 统一取值规则 ====================

    @Test
    void resolveTotalTokens_upstreamTotalWins_overPromptPlusCompletion() {
        // 上游明确提供总 Token 时保留上游值，即使与输入+输出之和不一致也不重算
        assertEquals(300, AiCallResult.resolveTotalTokens(300, 100, 200));
        assertEquals(250, AiCallResult.resolveTotalTokens(250, 100, 200));
    }

    @Test
    void resolveTotalTokens_upstreamExplicitZero_isKeptAsZero() {
        // 0 仅用于上游明确报告为零的情况：上游总 Token 为 0 时保留 0，不重算
        assertEquals(0, AiCallResult.resolveTotalTokens(0, null, null));
    }

    @Test
    void resolveTotalTokens_withoutUpstreamTotal_sumsKnownPromptAndCompletion() {
        // 上游未提供总 Token，且输入、输出均已知 → 相加计算
        assertEquals(300, AiCallResult.resolveTotalTokens(null, 100, 200));
    }

    @Test
    void resolveTotalTokens_withoutUpstreamTotal_andUnknownPart_isNull() {
        // 输入或输出任一未知 → 不估算，保持 null
        assertNull(AiCallResult.resolveTotalTokens(null, null, 200));
        assertNull(AiCallResult.resolveTotalTokens(null, 100, null));
        assertNull(AiCallResult.resolveTotalTokens(null, null, null));
    }

}
