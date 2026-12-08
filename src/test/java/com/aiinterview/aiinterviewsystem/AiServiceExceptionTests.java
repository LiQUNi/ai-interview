package com.aiinterview.aiinterviewsystem;

import com.aiinterview.aiinterviewsystem.ai.exception.AiErrorType;
import com.aiinterview.aiinterviewsystem.ai.exception.AiServiceException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AiServiceException 纯单元测试：
 * 新旧构造器兼容、结构化错误类型、attempted 语义与元数据附加（不覆盖已设值）。
 */
class AiServiceExceptionTests {

    @Test
    void typedConstructor_setsErrorTypeAndAttempted() {
        AiServiceException e = new AiServiceException(AiErrorType.API_ERROR, "AI调用失败");
        assertEquals(AiErrorType.API_ERROR, e.getErrorType());
        assertTrue(e.isAttempted(), "类型化构造器对应调用尝试内的失败");
        assertEquals("AI调用失败", e.getMessage());
    }

    @Test
    void typedConstructorWithCause_keepsCause() {
        RuntimeException cause = new RuntimeException("401 Unauthorized");
        AiServiceException e = new AiServiceException(AiErrorType.API_ERROR, "AI调用失败：401", cause);
        assertSame(cause, e.getCause());
        assertTrue(e.isAttempted());
    }

    @Test
    void legacyConstructors_remainCompatible_errorTypeNullAttemptedFalse() {
        AiServiceException messageOnly = new AiServiceException("AI返回空结果");
        assertNull(messageOnly.getErrorType(), "旧构造器无结构化类型");
        assertFalse(messageOnly.isAttempted(), "旧构造器视为调用未发起（不记录日志）");
        assertEquals("AI返回空结果", messageOnly.getMessage());

        RuntimeException cause = new RuntimeException("boom");
        AiServiceException withCause = new AiServiceException("序列化失败", cause);
        assertNull(withCause.getErrorType());
        assertFalse(withCause.isAttempted());
        assertSame(cause, withCause.getCause());
    }

    @Test
    void withMetadata_attachesFields() {
        AiServiceException e = new AiServiceException(AiErrorType.JSON_PARSE, "AI返回内容无法解析为JSON")
                .withMetadata("deepseek", "deepseek-chat", 100, 200, 300);
        assertEquals("deepseek", e.getProvider());
        assertEquals("deepseek-chat", e.getModel());
        assertEquals(100, e.getPromptTokens());
        assertEquals(200, e.getCompletionTokens());
        assertEquals(300, e.getTotalTokens());
    }

    @Test
    void withMetadata_doesNotOverwriteExistingValues() {
        AiServiceException e = new AiServiceException(AiErrorType.STRUCTURE_INVALID, "缺少必要字段")
                .withMetadata("deepseek", "deepseek-chat", 100, null, 300)
                .withMetadata("ollama", "other-model", 999, 200, 999);
        assertEquals("deepseek", e.getProvider(), "已设置的 provider 不被覆盖");
        assertEquals("deepseek-chat", e.getModel(), "已设置的 model 不被覆盖");
        assertEquals(100, e.getPromptTokens());
        assertEquals(200, e.getCompletionTokens(), "未设置的字段可被后续补充");
        assertEquals(300, e.getTotalTokens());
    }

    @Test
    void withMetadata_partialMetadata_unknownStaysNull() {
        AiServiceException e = new AiServiceException(AiErrorType.API_ERROR, "AI调用失败")
                .withMetadata("deepseek", null, null, null, null);
        assertEquals("deepseek", e.getProvider());
        assertNull(e.getModel(), "未知模型保持 null，不伪造");
        assertNull(e.getPromptTokens(), "未知 Token 保持 null，不以 0 冒充");
        assertNull(e.getCompletionTokens());
        assertNull(e.getTotalTokens());
    }

}
