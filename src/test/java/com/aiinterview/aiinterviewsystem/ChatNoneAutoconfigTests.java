package com.aiinterview.aiinterviewsystem;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * spring.ai.model.chat=none（application.yaml 默认 + 测试配置）时 ChatModel 装配验证：
 * 未启用任何模型时容器中不应存在 ChatModel Bean。
 * 测试环境中的 ChatModel 由 AiTestConfig 的 FakeChatModel 显式提供，
 * 与 Spring AI 模型自动配置互不干扰。
 */
@SpringBootTest
class ChatNoneAutoconfigTests {

    @Autowired
    private ApplicationContext applicationContext;

    @Test
    void noChatModelBeanCreated() {
        assertTrue(applicationContext.getBeansOfType(ChatModel.class).isEmpty(),
                "spring.ai.model.chat=none 时不应存在任何 ChatModel Bean"
                        + "（测试中的 ChatModel 由 AiTestConfig 的 FakeChatModel 显式提供）");
    }

}
