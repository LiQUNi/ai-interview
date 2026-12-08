package com.aiinterview.aiinterviewsystem.ai.provider;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * AiRequestOptions 纯单元测试：验证 null 语义、合法取值与非法取值拒绝规则。
 */
class AiRequestOptionsTests {

    @Test
    @DisplayName("maxTokens 为 null 合法：表示调用方不指定额外输出预算")
    void nullMaxTokensIsAllowed() {
        AiRequestOptions options = new AiRequestOptions(null);

        assertNull(options.maxTokens());
    }

    @Test
    @DisplayName("正整数 maxTokens 合法")
    void positiveMaxTokensIsAllowed() {
        AiRequestOptions options = new AiRequestOptions(32768);

        assertEquals(32768, options.maxTokens().intValue());
    }

    @Test
    @DisplayName("maxTokens = 0 被拒绝")
    void zeroMaxTokensRejected() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new AiRequestOptions(0));

        assertEquals("maxTokens must be greater than 0", e.getMessage());
    }

    @Test
    @DisplayName("maxTokens 为负数被拒绝")
    void negativeMaxTokensRejected() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new AiRequestOptions(-1));

        assertEquals("maxTokens must be greater than 0", e.getMessage());
    }

    @Test
    @DisplayName("defaults() 不指定任何请求级选项")
    void defaultsHasNullMaxTokens() {
        assertNull(AiRequestOptions.defaults().maxTokens());
    }

}
